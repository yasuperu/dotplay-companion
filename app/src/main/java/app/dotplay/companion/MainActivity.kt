package app.dotplay.companion

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.Display
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * First run: a short setup (link your account by code → usage access → Cocoon folder → extras → done).
 * After that: a home screen with status, sync and settings.
 * On dual-screen handhelds (AYN Thor) the second screen shows a "this week" dashboard.
 */
class MainActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val PICK_FILE = 42
    private val PICK_COCOON_DIR = 43

    private enum class Screen { WELCOME, LINK, USAGE, COCOON, EXTRAS, DONE, HOME }
    private val SETUP_STEPS = 5

    private lateinit var prefs: Prefs
    private lateinit var ui: Ui
    private lateinit var root: LinearLayout
    private lateinit var scroll: ScrollView
    private var screen = Screen.WELCOME
    private var message: TextView? = null
    private var pendingCocoon: List<PlayItem> = emptyList()
    private var dashboard: DashboardPresentation? = null

    // pairing state
    private var pair: Api.PairStart? = null
    private var pairStartedAt = 0L
    private val poll = object : Runnable {
        override fun run() { checkPairing() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        ui = Ui(this)
        // dark like the Dotplay identity: light status and navigation icons on the night background
        window.statusBarColor = Ui.BG_TOP
        window.navigationBarColor = Ui.BG_BOTTOM
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(this).apply { background = ui.wallpaper(); addView(root); clipToPadding = false }
        setContentView(scroll)
        // Android 15 draws apps behind the status and navigation bars: keep the content clear of them,
        // and keep it a readable width on wide screens (the Thor's top screen in landscape).
        // Not every device hands out insets (the Thor doesn't when the app isn't drawn behind the bars), so the
        // side margin is also set from the view's own width, and again whenever that width changes.
        scroll.setOnApplyWindowInsetsListener { _, insets ->
            bars = if (Build.VERSION.SDK_INT >= 30) {
                val b = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                intArrayOf(b.left, b.top, b.right, b.bottom)
            } else @Suppress("DEPRECATION") intArrayOf(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            applyPadding()
            insets
        }
        scroll.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or_, _ ->
            if (r - l != or_ - ol) scroll.post {
                applyPadding()
                // turned, or another screen: one column <-> two
                if (screen == Screen.HOME && wide() != wasWide) show(Screen.HOME)
            }
        }
        applyPadding()
        show(if (prefs.setupDone && prefs.configured) Screen.HOME else if (prefs.configured) Screen.USAGE else Screen.WELCOME)
        SyncWorker.schedule(this)
        handleShare(intent)
        // not when Android rebuilds the screen or it is reopened from recent apps: that replays the intent it was
        // first opened with, and would start an update nobody asked for
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) handleSwitch(intent)
    }

    private var bars = intArrayOf(0, 0, 0, 0)   // left, top, right, bottom system bars

    /** Width for content, without the system bars. */
    private fun contentWidth(): Int {
        val (left, _, right, _) = bars.toList()
        return (if (scroll.width > 0) scroll.width else resources.displayMetrics.widthPixels) - left - right
    }

    /**
     * Wide and short, like the Thor's top screen in landscape: the home screen goes in two columns side by side, so you
     * see it all with little scrolling. Phones and smaller handhelds keep one column.
     */
    private fun wide() = contentWidth() >= ui.dp(720)
    private var wasWide = false

    /** Comfortable side margins, and a readable column on wide screens (two of them for home). */
    private fun applyPadding() {
        val (left, top, right, bottom) = bars.toList()
        val max = if (screen == Screen.HOME && wide()) 1280 else 680
        val side = maxOf(ui.dp(24), (contentWidth() - ui.dp(max)) / 2)
        root.setPadding(left + side, top + ui.dp(20), right + side, bottom + ui.dp(40))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShare(intent)
        handleSwitch(intent)
    }

    override fun onResume() {
        super.onResume()
        show(screen)   // re-check ✓ marks after returning from Android settings or the folder picker
        pendingSay?.let { say(it); pendingSay = null }
        showDashboard()
        if (prefs.configured && prefs.setupDone && System.currentTimeMillis() - prefs.lastSyncAt > 15 * 60_000L) SyncWorker.runNow(this)
    }

    override fun onPause() {
        super.onPause()
        dashboard?.dismiss()
        dashboard = null
    }

    override fun onDestroy() {
        main.removeCallbacks(poll)
        super.onDestroy()
    }

    // ---------- screens ----------

    private fun show(s: Screen) {
        if (s != Screen.LINK) main.removeCallbacks(poll)
        screen = s
        refreshDashboard()
        root.removeAllViews()
        applyPadding()
        val msg = ui.text("", 14f, Ui.DIM).apply { visibility = android.view.View.GONE }   // shown by say()
        message = msg
        // home has its own compact header; the setup screens keep the logo on its own line
        if (s != Screen.HOME) { root.addView(ui.logo(30)); ui.space(root, 18) }
        when (s) {
            Screen.WELCOME -> welcome()
            Screen.LINK -> link()
            Screen.USAGE -> usage()
            Screen.COCOON -> cocoon()
            Screen.EXTRAS -> extras()
            Screen.DONE -> done()
            Screen.HOME -> home()
        }
        if (msg.parent == null) root.addView(msg)
    }

    private fun welcome() {
        root.addView(ui.title("Companion"))
        root.addView(ui.text("Dot down what you play on this device. Dotplay Companion sends your playtime from Cocoon, " +
            "emulators and Android games to your Dotplay profile, by itself.", 16f, Ui.DIM))
        ui.space(root, 10)
        val c = ui.card(root)
        c.addView(ui.text("Setting up takes about a minute:", 15f, bold = true))
        listOf("Link your Dotplay account", "Allow usage access", "Choose the Cocoon folder", "Pick extra games (optional)", "First sync")
            .forEachIndexed { i, s -> c.addView(ui.text("${i + 1}.  $s", 15f)) }
        root.addView(ui.button("Link my account", accent = true) { show(Screen.LINK) })
        root.addView(ui.link("I don't have an account yet") { open(prefs.serverUrl.removeSuffix("/api") + "/login?mode=register") })
        root.addView(ui.link("Use a different server") { askServer() })
    }

    private fun link() {
        root.addView(ui.steps(1, SETUP_STEPS))
        root.addView(ui.title("Link your account"))
        val c = ui.card(root)
        val p = pair
        if (p == null || System.currentTimeMillis() - pairStartedAt > p.expiresIn * 1000L) {
            c.addView(ui.text("Getting a code…", 15f, Ui.DIM))
            startPairing()
            return
        }
        c.addView(ui.label("Your code"))
        c.addView(ui.code(p.code))
        c.addView(ui.text("1. Tap the button below and sign in on the Dotplay website.\n2. Check that the code matches and press Link.\n" +
            "This screen continues by itself.", 15f))
        c.addView(ui.button("Open the website", accent = true) { open(p.linkUrl) })
        c.addView(ui.text("Using another device? Go to ${p.linkUrl.substringBefore("?").removePrefix("https://")} and enter the code.", 13f, Ui.DIM))
        c.addView(ui.text("● Waiting for you to press Link…", 14f, Ui.ACCENT))
        root.addView(ui.link("Get a new code") { pair = null; show(Screen.LINK) })
        root.addView(ui.link("Back") { show(Screen.WELCOME) })
        main.removeCallbacks(poll)
        main.postDelayed(poll, 2000)
    }

    private fun usage() {
        val ok = UsageTracker.hasPermission(this)
        root.addView(ui.steps(2, SETUP_STEPS))
        prefs.linkedUser?.let { root.addView(ui.check(true, "Linked to @$it")) }
        root.addView(ui.title("Allow usage access"))
        val c = ui.card(root)
        c.addView(ui.text("Android only tells Dotplay how long an app was on screen when you allow \"usage access\". " +
            "That is how playtime from Cocoon, emulators and Android games is measured. Nothing else is read.", 15f))
        c.addView(ui.check(ok, if (ok) "Usage access is on" else "Usage access is off"))
        if (!ok) {
            c.addView(ui.text("In the list that opens, tap Dotplay Companion and switch it on, then come back.", 14f, Ui.DIM))
            c.addView(ui.button("Open settings", accent = true) { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) })
        }
        root.addView(ui.button(if (ok) "Next" else "Skip for now", accent = ok, ghost = !ok) { show(Screen.COCOON) })
    }

    private fun cocoon() {
        val ok = prefs.cocoonTree != null
        root.addView(ui.steps(3, SETUP_STEPS))
        root.addView(ui.title("Cocoon"))
        val c = ui.card(root)
        c.addView(ui.text("Do you launch games with the Cocoon launcher? Then choose its folder once. Dotplay reads which game " +
            "Cocoon started and counts the time the emulator was on screen.", 15f))
        c.addView(ui.check(ok, if (ok) "Cocoon folder connected" else "No folder chosen yet"))
        c.addView(ui.button(if (ok) "Choose another folder" else "Choose the Cocoon folder", accent = !ok, ghost = ok) { pickCocoonFolder() })
        c.addView(ui.text("Pick the folder named \"Cocoon\" on internal storage and tap \"Use this folder\".", 13f, Ui.DIM))
        root.addView(ui.button(if (ok) "Next" else "I don't use Cocoon", accent = ok, ghost = !ok) { show(Screen.EXTRAS) })
    }

    private fun extras() {
        root.addView(ui.steps(4, SETUP_STEPS))
        root.addView(ui.title("Extra games"))
        root.addView(ui.text("Optional. You can always change this later.", 15f, Ui.DIM))
        val a = ui.card(root)
        a.addView(ui.label("Android games"))
        a.addView(ui.text("Games you play as a normal Android app (not through an emulator).", 14f, Ui.DIM))
        a.addView(ui.check(prefs.trackedApps.isNotEmpty(), "${prefs.trackedApps.size} tracked"))
        a.addView(ui.button("Choose Android games", ghost = true) { chooseApps() })
        val b = ui.card(root)
        b.addView(ui.label("Apps that are a game"))
        b.addView(ui.text("For apps Cocoon can't identify, like a Switch 2 emulator running one game or a PC recomp " +
            "(Ship of Harkinian). Their time counts as the game you choose.", 14f, Ui.DIM))
        val n = GameMappings.all(this).size
        b.addView(ui.check(n > 0, "$n set up"))
        b.addView(ui.button("Add an app as a game", ghost = true) { pickAppForMapping() })
        root.addView(ui.button("Next", accent = true) { show(Screen.DONE) })
    }

    private fun done() {
        root.addView(ui.steps(5, SETUP_STEPS))
        root.addView(ui.title("All set"))
        val c = ui.card(root)
        c.addView(ui.check(prefs.configured, "Linked to @${prefs.linkedUser ?: "your account"}"))
        c.addView(ui.check(UsageTracker.hasPermission(this), "Usage access"))
        c.addView(ui.check(prefs.cocoonTree != null, "Cocoon folder"))
        c.addView(ui.check(prefs.trackedApps.isNotEmpty() || GameMappings.all(this).isNotEmpty(), "Extra games"))
        c.addView(ui.text("Syncs ${SyncWorker.intervalLabel(prefs.syncEveryMinutes).lowercase()} in the background (light on battery: " +
            "only with network, not when the battery is low, and nothing is sent when nothing changed), and whenever you open this app.", 14f, Ui.DIM))
        root.addView(ui.button("Sync now and finish", accent = true) {
            prefs.setupDone = true
            show(Screen.HOME)
            syncNow()
        })
    }

    /**
     * One page that reads as a whole: a compact header, this week across the full width (your games as bubbles, the
     * round buttons beside them), and under it the device and the games side by side at the same height. On a phone
     * or a small handheld the same panels stack.
     */
    private fun home() {
        wasWide = wide()

        // header: the logo with "Companion" beside it, on one line
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        header.addView(ui.logo(26))
        header.addView(ui.text("Companion", 20f, Ui.DIM).apply { setPadding(ui.dp(12), ui.dp(4), 0, 0) })
        root.addView(header, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(16) })

        // this week: bubbles, and the round buttons beside them (under them on a phone)
        val week = ui.card(root)
        week.addView(ui.label("This week"))
        val body = LinearLayout(this).apply {
            orientation = if (wasWide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        week.addView(body)
        val bubbles = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(12), 0, ui.dp(4)) }
        body.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(bubbles) },
            if (wasWide) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-1, -2))
        bubbles.addView(ui.text("Looking…", 14f, Ui.DIM))
        io.execute {
            val items = runCatching { SyncWorker.collectAll(this, prefs) }.getOrDefault(emptyList()).thisWeek()
                .sortedByDescending { it.days.values.sum() }
            val covers = prefs.covers
            runOnUiThread {
                bubbles.removeAllViews()
                if (items.isEmpty()) bubbles.addView(ui.text("Nothing played yet this week. Start something in Cocoon!", 14f, Ui.DIM))
                items.take(12).forEach { bubbles.addView(ui.gameTile(this, it, covers), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = ui.dp(8) }) }
            }
        }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_HORIZONTAL or android.view.Gravity.TOP }
        fun act(v: android.view.View) = actions.addView(v,
            if (wasWide) LinearLayout.LayoutParams(ui.dp(104), -2) else LinearLayout.LayoutParams(0, -2, 1f))
        // Sync now is the big mint bubble; its arrows turn while it syncs
        lateinit var sync: LinearLayout
        sync = ui.roundButton(this, "Sync now", Icons.SYNC, go = true, size = 78) { sync.spinIcon(); syncNow() }
        act(sync)
        act(ui.roundButton(this, SyncWorker.intervalShort(prefs.syncEveryMinutes), Icons.CLOCK) { chooseInterval() })
        act(ui.roundButton(this, "My profile", Icons.PROFILE) {
            open(prefs.serverUrl.removeSuffix("/api") + (prefs.linkedUser?.let { "/u/$it" } ?: ""))
        })
        if (wasWide) {
            // a hairline between the games and the buttons
            body.addView(android.view.View(this).apply { setBackgroundColor(Ui.LINE) },
                LinearLayout.LayoutParams(ui.dp(1), ui.dp(120)).apply { marginStart = ui.dp(12); marginEnd = ui.dp(12) })
            body.addView(actions)
        } else {
            body.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(14) })
        }
        message?.let { week.addView(it) }

        // under it: this device and the games, side by side at the same height (stacked on a phone)
        val row = LinearLayout(this).apply { orientation = if (wasWide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        root.addView(row, LinearLayout.LayoutParams(-1, -2))
        val device = panel(row, wasWide, first = true)
        val games = panel(row, wasWide, first = false)

        device.addView(ui.label("This device"))
        device.addView(ui.check(prefs.configured, if (prefs.configured) "Linked to @${prefs.linkedUser ?: "your account"}" else "Not linked"))
        device.addView(ui.check(UsageTracker.hasPermission(this), "Usage access"))
        device.addView(ui.check(prefs.cocoonTree != null, "Cocoon folder"))
        device.addView(ui.text("Last sync: ${prefs.lastSync}", 13f, Ui.DIM))
        device.addView(ui.button(if (prefs.cocoonTree != null) "Change Cocoon folder" else "Choose Cocoon folder", ghost = true) { pickCocoonFolder() })
        device.addView(ui.button("Import a play-history file", ghost = true) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }, PICK_FILE)
        })
        val links = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(6), 0, 0) }
        links.addView(ui.link("Run setup again") { prefs.setupDone = false; show(if (prefs.configured) Screen.USAGE else Screen.WELCOME) },
            LinearLayout.LayoutParams(0, -2, 1f))
        links.addView(ui.link("Unlink this device") {
            AlertDialog.Builder(this, R.style.Dotplay_Dialog)
                .setTitle("Unlink this device?")
                .setMessage("Playtime already sent stays on your profile. You can link again anytime.")
                .setPositiveButton("Unlink") { _, _ -> prefs.unlink(); pair = null; show(Screen.WELCOME) }
                .setNegativeButton("Cancel", null)
                .show()
        })
        device.addView(links)

        games.addView(ui.label("Games"))
        games.addView(ui.button("Choose Android games (${prefs.trackedApps.size})", ghost = true) { chooseApps() })
        games.addView(ui.label("Apps that are a game").apply { setPadding(0, ui.dp(14), 0, ui.dp(2)) })
        mappingList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        games.addView(mappingList)
        refreshMappings()
        games.addView(ui.button("Add an app as a game", ghost = true) { pickAppForMapping() })
        if (NintendoReader.available(this) && (NintendoReader.installed(this) || NintendoReader.switchedOn(this))) nintendo(games)
    }

    /** Switch playtime from the Nintendo Store app: turn the reader on, update in one tap, and see what was read. */
    private fun nintendo(c: LinearLayout) {
        c.addView(ui.label("Nintendo Switch").apply { setPadding(0, ui.dp(14), 0, ui.dp(2)) })
        if (!NintendoReader.enabled(this) && NintendoReader.switchedOn(this)) {
            // on in Settings, but Android didn't start it again (happens after an update)
            c.addView(ui.text("Switch reading is on, but Android stopped it, which can happen after an update. Turn \"Dotplay: Switch playtime\" off and on again.", 14f, Ui.DIM))
            c.addView(ui.button("Open accessibility settings", ghost = true) {
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            })
            return
        }
        if (!NintendoReader.enabled(this)) {
            c.addView(ui.text("Reads your Switch playtime from the Nintendo Store app: per day for the past week, and each game's total for older play.", 14f, Ui.DIM))
            c.addView(ui.button("Turn on Switch reading", ghost = true) {
                AlertDialog.Builder(this, R.style.Dotplay_Dialog)
                    .setTitle("Read Switch playtime?")
                    .setMessage("Android's accessibility settings open next. Choose \"Dotplay: Switch playtime\" and turn it on.\n\n" +
                        "It only works in the Nintendo Store app. It reads Play activity, and taps through it only after you tap Update here. " +
                        "It never types and reads nothing in other apps. Android's warning about full control is the standard text for this kind of setting.\n\n" +
                        "Says the setting is restricted? Open App info for Dotplay Companion, ⋮ (top right) → Allow restricted settings, and try again.")
                    .setPositiveButton("Open settings") { _, _ ->
                        runCatching { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    }
                    .setNegativeButton("Not now", null)
                    .show()
            })
            return
        }
        val read = NintendoWeek.lastRead(this)
        val totals = NintendoWeek.totalsCount(this)
        c.addView(ui.check(true, "Switch reading on"))
        c.addView(ui.text(
            (if (read == 0L) "Nothing read yet." else "Last read ${android.text.format.DateUtils.getRelativeTimeSpanString(read)}.") +
                " Update opens the Nintendo app and goes through Play activity by itself, then comes back here.", 14f, Ui.DIM))
        // the first time: everything (every game's total, for older play); after that the past week is enough
        val first = totals == 0
        c.addView(ui.button(if (first) "Update everything (first time)" else "Update past week", accent = true) { updateSwitch(everything = first) })
        c.addView(ui.link(if (first) "Only the past week" else "Update everything again (all game totals)") { updateSwitch(everything = !first) })
        c.addView(ui.button(if (NintendoWeek.demos(this)) "Demos: counted" else "Demos: skipped", ghost = true) {
            val on = !NintendoWeek.demos(this)
            NintendoWeek.setDemos(this, on)
            SyncWorker.runNow(this)
            show(Screen.HOME)
            say(if (on) "Demos count too from now on." else "Demos are skipped: not read, and not sent to Dotplay.")
        })
        c.addView(ui.button(if (NintendoReminder.on(this)) "Weekly reminder: on" else "Remind me every week", ghost = true) {
            val on = !NintendoReminder.on(this)
            if (on && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 8)
            }
            NintendoReminder.set(this, on)
            show(Screen.HOME)
            say(if (on) "You'll get a reminder when the past week wasn't read for 6 days." else "Weekly reminder off.")
        })
        // what was read, to check against the Nintendo app: past 7 days · lifetime
        NintendoWeek.overview(this).take(12).forEach { (title, week, total) ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(6), 0, 0) }
            r.addView(ui.text(title, 14f), LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(ui.text(listOfNotNull(
                week.takeIf { it > 0 }?.let { "${NintendoWeek.hm(it)} this week" },
                total?.let { "${NintendoWeek.hm(it)}+ total" }).joinToString(" · ").ifEmpty { "not this week" }, 13f, Ui.DIM))
            c.addView(r)
        }
        c.addView(ui.button("Open the Nintendo app", ghost = true) {
            packageManager.getLaunchIntentForPackage(NintendoReader.NINTENDO_PKG)?.let { startActivity(it) }
        })
    }

    /** A panel in the row under this week: equal height side by side, or one under the other. */
    private fun panel(row: LinearLayout, side: Boolean, first: Boolean): LinearLayout {
        val c = ui.card(row)
        c.layoutParams = if (side) LinearLayout.LayoutParams(0, -1, 1f).apply {
            if (first) marginEnd = ui.dp(8) else marginStart = ui.dp(8)
        } else LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(14) }
        return c
    }

    // ---------- pairing ----------

    private fun startPairing() {
        io.execute {
            try {
                val p = Api.pairStart(prefs.serverUrl, deviceName())
                runOnUiThread { pair = p; pairStartedAt = System.currentTimeMillis(); if (screen == Screen.LINK) show(Screen.LINK) }
            } catch (e: Exception) {
                runOnUiThread { say("Can't reach Dotplay (${e.message}). Check the internet connection and try again.") }
            }
        }
    }

    private fun checkPairing() {
        val p = pair ?: return
        io.execute {
            val r = runCatching { Api.pairStatus(prefs.serverUrl, p.pairId) }.getOrNull()
            runOnUiThread {
                if (screen != Screen.LINK) return@runOnUiThread
                when (r?.status) {
                    "approved" -> {
                        prefs.deviceKey = r.key ?: ""
                        r.serverUrl?.let { prefs.serverUrl = it }
                        prefs.linkedUser = r.username
                        pair = null
                        show(Screen.USAGE)
                    }
                    "expired" -> { pair = null; show(Screen.LINK) }
                    else -> main.postDelayed(poll, 2000)   // pending, or a network hiccup: keep waiting
                }
            }
        }
    }

    private fun askServer() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0) }
        val url = ui.input(prefs.serverUrl, DEFAULT_SERVER)
        box.addView(url)
        AlertDialog.Builder(this, R.style.Dotplay_Dialog)
            .setTitle("Server")
            .setView(box)
            .setPositiveButton("Save") { _, _ -> prefs.serverUrl = url.text.toString(); pair = null }
            .setNeutralButton("Default") { _, _ -> prefs.serverUrl = "" ; pair = null }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun open(url: String) = runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }

    // ---------- second screen ----------

    private fun showDashboard() {
        val dm = getSystemService(DISPLAY_SERVICE) as DisplayManager
        val second: Display = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).firstOrNull() ?: return
        if (dashboard?.display?.displayId != second.displayId) {
            dashboard?.dismiss()
            dashboard = runCatching { DashboardPresentation(this, second).also { it.show() } }.getOrNull()
        }
        refreshDashboard()
    }

    private fun refreshDashboard() {
        if (dashboard == null) return
        // during setup the second screen keeps you company with the steps, instead of staying on another app
        if (!prefs.setupDone) { dashboard?.renderSetup(screen.ordinal); return }
        io.execute {
            val items = runCatching { SyncWorker.collectAll(this, prefs) }.getOrDefault(emptyList()).thisWeek()
            runOnUiThread { dashboard?.render(items, prefs.lastSync, prefs.covers) }
        }
    }

    // ---------- app -> game mappings ----------

    private var mappingList: LinearLayout? = null

    private fun refreshMappings() {
        val list = mappingList ?: return
        list.removeAllViews()
        val all = GameMappings.all(this)
        if (all.isEmpty()) { list.addView(ui.text("None yet.", 14f, Ui.DIM)); return }
        all.forEach { m ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, ui.dp(6), 0, ui.dp(6))
                setOnClickListener { editMapping(m.pkg, m.appLabel, m) }
            }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(ui.text(m.title, 15f, if (m.enabled) Ui.TEXT else Ui.DIM, bold = true))
            texts.addView(ui.text("${m.appLabel} → ${m.platform.ifBlank { m.platformType }}", 13f, Ui.DIM))
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(android.widget.Switch(this).apply {
                isChecked = m.enabled
                setOnCheckedChangeListener { _, on -> GameMappings.put(this@MainActivity, m.copy(enabled = on)); refreshMappings() }
            })
            list.addView(row)
        }
    }

    private fun pickAppForMapping() {
        io.execute {
            val apps = UsageTracker.launchableApps(this)
            runOnUiThread {
                AlertDialog.Builder(this, R.style.Dotplay_Dialog)
                    .setTitle("Which app is really a game?")
                    .setItems(apps.map { it.label }.toTypedArray()) { _, i -> editMapping(apps[i].pkg, apps[i].label, null) }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    private val TYPES = listOf("emulated" to "Emulated", "pc" to "PC / recomp", "console" to "Console", "mobile" to "Android", "steam" to "Steam")

    private fun editMapping(pkg: String, appLabel: String, existing: GameMapping?) {
        val guess = existing?.let { Triple(it.title, it.platformType, it.platform) } ?: GameMappings.suggest(appLabel)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0) }
        box.addView(ui.label("Game (official name)"))
        val title = ui.input(guess?.first ?: "", "e.g. Pokémon Pokopia")
        box.addView(title)
        box.addView(ui.label("Platform type"))
        val type = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, TYPES.map { it.second })
            setSelection(TYPES.indexOfFirst { it.first == (guess?.second ?: "emulated") }.coerceAtLeast(0))
        }
        box.addView(type)
        box.addView(ui.label("System"))
        val platform = ui.input(guess?.third ?: "", "e.g. Switch 2, N64, PC")
        box.addView(platform)
        val dlg = AlertDialog.Builder(this, R.style.Dotplay_Dialog)
            .setTitle(appLabel)
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val t = title.text.toString().trim()
                if (t.isEmpty()) { say("A game name is needed"); return@setPositiveButton }
                GameMappings.put(this, GameMapping(pkg, appLabel, t, TYPES[type.selectedItemPosition].first,
                    platform.text.toString().trim(), existing?.enabled ?: true))
                show(screen)
                say("$appLabel now counts as $t")
            }
            .setNegativeButton("Cancel", null)
        if (existing != null) dlg.setNeutralButton("Delete") { _, _ -> GameMappings.remove(this, pkg); show(screen) }
        dlg.show()
    }

    private fun chooseApps() {
        io.execute {
            val apps = UsageTracker.launchableApps(this)
            runOnUiThread {
                val selected = prefs.trackedApps.toMutableSet()
                val labels = apps.map { (if (it.isGame) "🎮 " else "") + it.label }.toTypedArray()
                val checked = apps.map { it.pkg in selected }.toBooleanArray()
                AlertDialog.Builder(this, R.style.Dotplay_Dialog)
                    .setTitle("Android games to track")
                    .setMultiChoiceItems(labels, checked) { _, i, on ->
                        if (on) selected += apps[i].pkg else selected -= apps[i].pkg
                    }
                    .setPositiveButton("Save") { _, _ -> prefs.trackedApps = selected; show(screen) }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    // ---------- sync & Cocoon ----------

    private fun chooseInterval() {
        val opts = SyncWorker.INTERVALS
        AlertDialog.Builder(this, R.style.Dotplay_Dialog)
            .setTitle("Background sync")
            .setSingleChoiceItems(opts.map { it.second }.toTypedArray(), opts.indexOfFirst { it.first == prefs.syncEveryMinutes }) { d, i ->
                prefs.syncEveryMinutes = opts[i].first
                SyncWorker.schedule(this)
                d.dismiss()
                show(screen)
                say(if (opts[i].first == 0) "Background sync is off. The app syncs when you open it." else "Background sync: ${opts[i].second}")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun syncNow() {
        say("Syncing…")
        io.execute {
            try {
                val msg = SyncWorker.sendIfChanged(this, prefs, force = true)
                runOnUiThread {
                    if (screen == Screen.HOME) show(Screen.HOME)
                    say(msg)
                    refreshDashboard()
                }
            } catch (e: Exception) {
                runOnUiThread { say("Sync failed: ${e.message}") }
            }
        }
    }

    private fun pickCocoonFolder() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                Uri.parse("content://com.android.externalstorage.documents/document/primary%3ACocoon"))
        }, PICK_COCOON_DIR)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            PICK_FILE -> importCocoon(uri)
            PICK_COCOON_DIR -> {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                prefs.cocoonTree = uri.toString()
                show(screen)
                io.execute {
                    val text = runCatching { CocoonLog.readLog(this, uri) }.getOrNull()
                    val n = text?.let { CocoonLog.parse(it).size } ?: -1
                    runOnUiThread {
                        say(if (n < 0) "No Cocoon log in that folder. Pick the folder named Cocoon." else "Cocoon connected · $n game launches found")
                        refreshDashboard()
                    }
                }
            }
        }
    }

    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val uri: Uri? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
        uri?.let { importCocoon(it) }
    }

    private fun importCocoon(uri: Uri) {
        say("Reading file…")
        io.execute {
            val r = try { CocoonImport.read(this, uri) } catch (e: Exception) { CocoonImport.Result(emptyList(), "Error: ${e.message}") }
            runOnUiThread {
                pendingCocoon = r.items
                if (r.items.isEmpty()) {
                    say("No playtime recognised. ${r.note}")
                    return@runOnUiThread
                }
                val preview = r.items.take(30).joinToString("\n") { "· ${it.title} [${it.platform}] ${(it.totalMinutes ?: 0) / 60}h" }
                AlertDialog.Builder(this, R.style.Dotplay_Dialog)
                    .setTitle("Found ${r.items.size} games")
                    .setMessage(preview + if (r.items.size > 30) "\n…" else "")
                    .setPositiveButton("Upload") { _, _ -> uploadCocoon() }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    private fun uploadCocoon() {
        say("Uploading ${pendingCocoon.size} games…")
        io.execute {
            try {
                val msg = pendingCocoon.chunked(200).joinToString { Api.sync(prefs, deviceName(), it) }
                runOnUiThread { say("Import done. $msg") }
            } catch (e: Exception) {
                runOnUiThread { say("Upload failed: ${e.message}") }
            }
        }
    }

    private fun updateSwitch(everything: Boolean) {
        if (!NintendoReader.enabled(this)) {
            say(if (NintendoReader.switchedOn(this)) "Android stopped Switch reading: turn it off and on again (Nintendo Switch, below)."
                else "Turn on Switch reading first (Nintendo Switch, below).")
            return
        }
        if (!Autopilot.start(this, everything)) say("The Nintendo Store app isn't installed.")
    }

    private var pendingSay: String? = null

    /** The reminder was tapped, or the reader came back with what it read. */
    private fun handleSwitch(intent: Intent?) {
        // the reminder: only the past week ("all" is for testing everything from adb)
        // testing from adb, debug builds only: the last read 8 days ago, reminder on, and its daily check run now
        if (intent?.getBooleanExtra("remindTest", false) == true && applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            intent.removeExtra("remindTest")
            getSharedPreferences("nintendo", MODE_PRIVATE).edit().putLong("lastRead", System.currentTimeMillis() - 8 * 86400_000L).commit()
            NintendoReminder.set(this, true)
            androidx.work.WorkManager.getInstance(this).enqueue(androidx.work.OneTimeWorkRequestBuilder<NintendoReminder>().build())
            return
        }
        if (intent?.action == ACTION_UPDATE_SWITCH && NintendoReader.available(this)) {
            intent.action = null
            // testing from adb, debug builds only: start from nothing read
            if (intent.getBooleanExtra("reset", false) && applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                getSharedPreferences("nintendo", MODE_PRIVATE).edit().clear().commit()
            }
            updateSwitch(everything = intent.getBooleanExtra("all", false))
        }
        // shown by onResume, after the screen is rebuilt
        intent?.getStringExtra(EXTRA_SAY)?.let { msg -> intent.removeExtra(EXTRA_SAY); screen = Screen.HOME; pendingSay = msg }
    }

    companion object {
        const val ACTION_UPDATE_SWITCH = "app.dotplay.companion.UPDATE_SWITCH"
        const val EXTRA_SAY = "say"
    }

    private fun say(s: String) {
        message?.text = s
        message?.visibility = if (s.isBlank()) android.view.View.GONE else android.view.View.VISIBLE
        // on home the message sits in the week panel at the top; on the setup screens it's at the bottom
        if (s.isNotBlank()) scroll.post { scroll.smoothScrollTo(0, if (screen == Screen.HOME) 0 else root.bottom) }
    }
}
