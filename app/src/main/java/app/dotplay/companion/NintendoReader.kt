package app.dotplay.companion

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.graphics.Rect
import org.json.JSONObject
import java.util.Calendar

/**
 * Reads Switch playtime from the Nintendo Store app (com.nintendo.znej).
 *
 * Its screen Play activity → Past week lists, per day, every game played that day with the minutes
 * ("Za 12 · Pikmin 3 Deluxe · 2 u 0 min."); a game's own screen under All has its lifetime ("80 hours or more").
 * Android doesn't let one app read another's data, so this accessibility service reads those screens' text, only in
 * the Nintendo app (see res/xml/nintendo_reader.xml). What it finds is kept per game and day and sent with the next
 * sync as the "nintendo" source. Each day is a full-day total, so reading it again never adds time twice.
 *
 * Reading happens whenever you look at those screens. Tapping happens only after you asked for it in the companion
 * (Update Switch playtime, or the weekly reminder): then it walks to Play activity itself ([Autopilot]), reads, and
 * comes back. It never types, and stops by itself after a few minutes.
 */
class NintendoReader : AccessibilityService() {
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var lastRead = 0L
    private val stepper = Runnable { step() }

    // the walk in progress
    private enum class Phase { WEEK, TOTALS, DONE }
    private var phase = Phase.WEEK
    private var walking = 0L   // the update this walk belongs to (Autopilot.started), 0 = none
    private val daysSeen = HashSet<String>()
    private val opened = HashSet<String>()
    private var lastScreen = ""
    private var sameScreen = 0
    private val totalsRead = HashSet<String>()   // games whose total this walk read (changed or not)

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName != NINTENDO_PKG) return
        if (Autopilot.active(this)) {
            // let the screen settle after each change, then take the next step
            main.removeCallbacks(stepper)
            main.postDelayed(stepper, 700)
            return
        }
        walking = 0L
        // the list fires many events while it scrolls; reading twice a second is plenty
        val now = System.currentTimeMillis()
        if (now - lastRead < 500) return
        lastRead = now
        val root = rootInActiveWindow ?: return
        read(texts(root))?.let { toast(it) }
    }

    /** Read what's on screen. Returns what was new ("✓ Dotplay read …"), or null. Sends it with the next sync. */
    private fun read(texts: List<String>): String? {
        val week = NintendoWeek.parse(texts, Calendar.getInstance())
        if (week != null) daysSeen += week.keys
        val total = if (week == null) NintendoWeek.parseTotal(texts) else null
        total?.let { totalsRead += it.title }
        val note = week?.takeIf { NintendoWeek.store(this, it) }?.let { NintendoWeek.describe(it) }
            ?: total?.takeIf { NintendoWeek.storeTotal(this, it) }?.let { NintendoWeek.describe(it) }
            ?: return null
        SyncWorker.runNow(this)
        return note
    }

    private fun toast(s: String) = android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show()

    /** One step of the walk: read this screen, then go one screen further. */
    private fun step() {
        if (!Autopilot.active(this)) { if (walking != 0L) finish(timedOut = true); return }
        // a new update (also after one that broke off, when the phone locked): start clean
        if (walking != Autopilot.started(this)) {
            walking = Autopilot.started(this)
            phase = Phase.WEEK; daysSeen.clear(); opened.clear(); lastScreen = ""; sameScreen = 0; totalsRead.clear()
        }
        main.removeCallbacks(stepper)
        main.postDelayed(stepper, 2500)   // no event after a step (nothing moved): look again
        val root = rootInActiveWindow ?: return
        if (root.packageName != NINTENDO_PKG) return    // still opening
        val nodes = ArrayList<AccessibilityNodeInfo>().also { flatten(root, it) }
        val texts = nodes.mapNotNull { it.text?.toString()?.takeIf(String::isNotBlank) }
        read(texts)
        val screen = texts.joinToString("|") + nodes.mapNotNull { it.contentDescription }.joinToString("|")
        sameScreen = if (screen == lastScreen) sameScreen + 1 else 0
        lastScreen = screen
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            android.util.Log.d("DotplayWalk", "$phase days=${daysSeen.size} totals=${totalsRead.size} same=$sameScreen first=${texts.take(3)}")
        }
        fun byText(r: (String) -> Boolean) = nodes.firstOrNull { n -> n.text?.toString()?.trim()?.let(r) == true }

        when {
            // a game's own screen: its total is read, back to the list
            texts.any { NintendoWeek.isPlayTime(it) } -> performGlobalAction(GLOBAL_ACTION_BACK)

            // your user page (its title is the page name): open Play activity
            texts.any { NintendoWeek.isUserTab(it) } && byText { NintendoWeek.isPlayActivity(it) } != null ->
                tap(byText { NintendoWeek.isPlayActivity(it) }!!)

            // Play activity (its title), with the tabs All and Past week at the top of its list
            texts.any { NintendoWeek.isPlayActivity(it) } -> {
                val onWeek = NintendoWeek.parse(texts, Calendar.getInstance()) != null
                val list = nodes.firstOrNull { it.isScrollable }
                // a tab, or scroll up to where the tabs are
                fun toTab(isTab: (String) -> Boolean) {
                    byText(isTab)?.let { tap(it) } ?: list?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                }
                if (phase == Phase.WEEK) {
                    when {
                        !onWeek -> toTab(NintendoWeek::isWeekTab)
                        // all 7 days read, or the end of the list
                        daysSeen.size >= 7 || sameScreen >= 2 -> {
                            phase = if (Autopilot.everything(this)) Phase.TOTALS else Phase.DONE
                            sameScreen = 0
                            if (phase == Phase.TOTALS) toTab(NintendoWeek::isAllTab)
                        }
                        else -> list?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    }
                } else if (phase == Phase.TOTALS) {
                    if (onWeek) { toTab(NintendoWeek::isAllTab); return }
                    val area = Rect().also { list?.getBoundsInScreen(it) }
                    val next = nodes.firstOrNull { n ->
                        val title = n.contentDescription?.toString() ?: return@firstOrNull false
                        val r = Rect().also { n.getBoundsInScreen(it) }
                        n.className?.endsWith("Button") == true && (list == null || (r.top >= area.top && r.bottom <= area.bottom)) &&
                            NintendoWeek.norm(title) !in opened && (NintendoWeek.demos(this) || !NintendoWeek.isDemo(title))
                    }
                    when {
                        next != null -> { opened += NintendoWeek.norm(next.contentDescription.toString()); tap(next) }
                        sameScreen >= 2 || list == null -> phase = Phase.DONE
                        else -> list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    }
                }
                if (phase == Phase.DONE) finish(timedOut = false)
            }

            // anywhere else: to your user page (the last tab), or back when that doesn't work.
            // A screen without text is still loading (the splash when the app starts cold): Back would close the
            // app, so wait for it; the same for a screen that only just appeared.
            else -> nodes.firstOrNull { it.contentDescription?.toString()?.let(NintendoWeek::isUserTab) == true }
                ?.let { tap(it) }
                ?: if (texts.isNotEmpty() && sameScreen >= 1) performGlobalAction(GLOBAL_ACTION_BACK) else Unit
        }
    }

    /** Done: back to the companion, with what was read. */
    private fun finish(timedOut: Boolean) {
        main.removeCallbacks(stepper)
        walking = 0L
        Autopilot.stop(this)
        val msg = (if (timedOut) "Stopped: the Nintendo app took too long. " else "") +
            "Switch playtime read: the past week (${daysSeen.size} ${if (daysSeen.size == 1) "day" else "days"})" +
            (if (totalsRead.isNotEmpty()) " and ${totalsRead.size} game ${if (totalsRead.size == 1) "total" else "totals"}" else "") +
            ". It goes to Dotplay with the next sync."
        startActivity(android.content.Intent(this, MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_SAY, msg))
    }

    /** Tap a node: its own click, or the nearest parent that can be clicked, or a tap on its middle. */
    private fun tap(n: AccessibilityNodeInfo) {
        var p: AccessibilityNodeInfo? = n
        while (p != null) {
            if (p.isClickable && p.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            p = p.parent
        }
        val r = Rect().also { n.getBoundsInScreen(it) }
        val path = android.graphics.Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        dispatchGesture(android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 50)).build(), null, null)
    }

    private fun flatten(n: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (n == null) return
        out += n
        for (i in 0 until n.childCount) flatten(n.getChild(i), out)
    }

    private fun texts(root: AccessibilityNodeInfo) =
        ArrayList<AccessibilityNodeInfo>().also { flatten(root, it) }.mapNotNull { it.text?.toString()?.takeIf(String::isNotBlank) }

    override fun onInterrupt() {}

    override fun onDestroy() { main.removeCallbacks(stepper); super.onDestroy() }

    companion object {
        const val NINTENDO_PKG = "com.nintendo.znej"

        /** On and running. Switched on in Settings isn't enough: after an update Android sometimes doesn't start it
         *  again until it is switched off and on, and then an update would open the Nintendo app and do nothing. */
        fun enabled(ctx: Context): Boolean {
            val me = ComponentName(ctx, NintendoReader::class.java)
            val am = ctx.getSystemService(android.view.accessibility.AccessibilityManager::class.java) ?: return false
            return am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { it.resolveInfo?.serviceInfo?.let { s -> ComponentName(s.packageName, s.name) } == me }
        }

        /** Switched on in Settings (it may still not be running, see [enabled]) */
        fun switchedOn(ctx: Context): Boolean {
            val me = ComponentName(ctx, NintendoReader::class.java).flattenToString()
            val on = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            return on.split(':').any { it.equals(me, ignoreCase = true) }
        }

        /** The reader is in this build (debug builds only for now, see src/debug/AndroidManifest.xml) */
        fun available(ctx: Context) = runCatching {
            ctx.packageManager.getServiceInfo(ComponentName(ctx, NintendoReader::class.java), 0)
        }.isSuccess

        fun installed(ctx: Context) = runCatching { ctx.packageManager.getPackageInfo(NINTENDO_PKG, 0) }.isSuccess
    }
}

/**
 * You asked the companion to update: for the next few minutes the reader may tap in the Nintendo app to get to
 * Play activity. Without this, it only reads.
 */
object Autopilot {
    private const val MAX_MS = 4 * 60_000L
    private fun p(ctx: Context) = ctx.getSharedPreferences("nintendo", Context.MODE_PRIVATE)

    fun active(ctx: Context) = p(ctx).getLong("autoUntil", 0L) > System.currentTimeMillis()
    /** when this update started: tells one update from the next */
    fun started(ctx: Context) = p(ctx).getLong("autoStarted", 0L)
    /** the past week and every game's total, or only the past week */
    fun everything(ctx: Context) = p(ctx).getBoolean("autoAll", false)

    /** Start: opens the Nintendo app. False when it isn't installed. */
    fun start(ctx: Context, everything: Boolean): Boolean {
        val open = ctx.packageManager.getLaunchIntentForPackage(NintendoReader.NINTENDO_PKG) ?: return false
        val now = System.currentTimeMillis()
        p(ctx).edit().putLong("autoStarted", now).putLong("autoUntil", now + MAX_MS).putBoolean("autoAll", everything).apply()
        ctx.startActivity(open.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    fun stop(ctx: Context) = p(ctx).edit().remove("autoUntil").apply()
}

/**
 * The Past week screen, as text, turned into minutes per game per day; a game's own screen into its lifetime total
 * ("80 hours or more"); and where both are kept.
 */
object NintendoWeek {
    /** "Afgelopen week" / "Past week" / "Letzte Woche"…: the tab that must be on screen */
    private val WEEK_TAB = Regex("^(afgelopen week|past week|last week|letzte woche|7 derniers jours|semaine dernière|ultima settimana|última semana)$", RegexOption.IGNORE_CASE)
    private val DAY_NUMBER = Regex("^\\d{1,2}$")
    /** "2 u 0 min.", "1 hr. 5 min.", "45 min.", "3 Std. 2 Min." */
    private val DURATION = Regex("^(?:(\\d+)\\s*(?:u|uur|h|hr|hrs|hour|hours|std|stunde|stunden|heure|heures|ora|ore|hora|horas)\\.?)?\\s*(?:(\\d+)\\s*(?:min|mins|minute|minutes|minuten|minuto|minuti|minutos)\\.?)?$", RegexOption.IGNORE_CASE)
    /** "Minder dan 1 min.", "Less than 1 min." */
    private val UNDER_A_MINUTE = Regex("^(minder dan|less than|weniger als|moins d|meno di|menos de)", RegexOption.IGNORE_CASE)

    fun isWeekTab(s: String) = WEEK_TAB.matches(s.trim())
    fun isAllTab(s: String) = Regex("^(alle|all|alles|tout|tutti|todo|todos)$", RegexOption.IGNORE_CASE).matches(s.trim())
    fun isPlayTime(s: String) = PLAY_TIME.matches(s.trim())
    fun isPlayActivity(s: String) = Regex("^(speelactiviteit|play activity|spielaktivität|activité de jeu|attività di gioco|actividad de juego)$", RegexOption.IGNORE_CASE).matches(s.trim())
    fun isUserTab(s: String) = Regex("^(gebruikerspagina|user page|benutzerseite|page utilisateur|pagina utente|página de usuario)$", RegexOption.IGNORE_CASE).matches(s.trim())
    fun norm(title: String) = clean(title).lowercase()

    /** "Tools Up! Demo", "Gamestudio (demoversie)", "DEMOVERSION", "Monster Hunter Rise Demo Version 2" */
    private val DEMO = Regex("\\b(demo|demoversie|demoversion|demo version|trial|probeversie|testversion|version d'essai)\\b", RegexOption.IGNORE_CASE)
    fun isDemo(title: String) = DEMO.containsMatchIn(title)

    /** Count demos too? Off by default: a demo is rarely a game you want on your shelf. */
    fun demos(ctx: Context) = prefs(ctx).getBoolean("demos", false)
    fun setDemos(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("demos", on).apply()
    private fun keep(ctx: Context, title: String) = demos(ctx) || !isDemo(title)

    fun minutes(s: String): Int? {
        val t = s.trim()
        if (UNDER_A_MINUTE.containsMatchIn(t) && t.any { it.isDigit() }) return 0
        val m = DURATION.matchEntire(t) ?: return null
        val (h, min) = m.groupValues[1] to m.groupValues[2]
        if (h.isEmpty() && min.isEmpty()) return null
        return (h.toIntOrNull() ?: 0) * 60 + (min.toIntOrNull() ?: 0)
    }

    private fun clean(title: String) = title.replace(Regex("[™®©]"), "").replace(Regex("\\s+"), " ").trim()

    /**
     * The texts on screen, top to bottom, are: …, "Past week", then per day its number, its weekday, and either
     * "Not played" or one title followed by its playtime per game. Only the days that are on screen come through,
     * so scrolling the list reads the rest. Returns day (yyyy-MM-dd) -> title -> minutes, or null when this isn't
     * the Past week screen. The day numbers are matched to the last 8 days, which never repeat a number.
     */
    fun parse(texts: List<String>, today: Calendar): Map<String, Map<String, Int>>? {
        if (texts.none { WEEK_TAB.matches(it.trim()) }) return null
        val recent = (0..7).associate { back ->
            val c = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -back) }
            c.get(Calendar.DAY_OF_MONTH) to dayKey(c.timeInMillis)
        }
        val out = LinkedHashMap<String, MutableMap<String, Int>>()
        var day: String? = null
        var i = 0
        while (i < texts.size) {
            val t = texts[i].trim()
            // a day starts with its number, then a short weekday ("Za", "Sat")
            if (DAY_NUMBER.matches(t) && i + 1 < texts.size && texts[i + 1].trim().let { it.length in 1..4 && it.none(Char::isDigit) }) {
                day = recent[t.toInt()]
                if (day != null) out.getOrPut(day) { LinkedHashMap() }
                i += 2
                continue
            }
            val d = day
            if (d != null && i + 1 < texts.size) {
                val mins = minutes(texts[i + 1])
                if (mins != null && minutes(t) == null && !DAY_NUMBER.matches(t)) {
                    val title = clean(t)
                    if (title.isNotEmpty()) out[d]!![title] = mins
                    i += 2
                    continue
                }
            }
            i++
        }
        // on the tab but without a single day read yet (the list is still loading)
        return out.takeIf { it.isNotEmpty() }
    }

    /** "Speeltijd" / "Play time": the label above a game's lifetime total */
    private val PLAY_TIME = Regex("^(speeltijd|play time|playtime|spielzeit|temps de jeu|tempo di gioco|tiempo de juego)$", RegexOption.IGNORE_CASE)
    private val LAST_PLAYED = Regex("^(voor het laatst gespeeld|last played|zuletzt gespielt|dernière session|ultima sessione|última vez)", RegexOption.IGNORE_CASE)
    /** "80" + "u of meer" -> 80 hours; "15" + "min. of meer" -> 15 minutes */
    private val TOTAL = Regex("^(\\d+)\\s*(u|uur|h|hr|hrs|hour|hours|std|stunde|stunden|heure|heures|ora|ore|hora|horas|min|mins|minute|minutes|minuten|minuto|minuti|minutos)\\b", RegexOption.IGNORE_CASE)

    private val FIRST_PLAYED = Regex("^(voor het eerst gespeeld|first played|zum ersten mal gespielt|erstmals gespielt|première session|prima sessione|primera vez)", RegexOption.IGNORE_CASE)
    private val DAYS_PLAYED = Regex("^(dagen gespeeld|days played|gespielte tage|tage gespielt|jours de jeu|giorni di gioco|días jugados)", RegexOption.IGNORE_CASE)

    /** "Korte tijd": less than an hour */
    private val SHORT_TIME = Regex("^(korte tijd|a short time|short time|a little|less than (an|1) hour|kurze zeit|peu de temps|poco tempo|poco tiempo)", RegexOption.IGNORE_CASE)

    data class Total(val title: String, val minutes: Int, val lastPlayed: String?, val firstPlayed: String? = null, val daysPlayed: Int = 0)

    /**
     * A game's own screen: title, "Play time", "80", "hours or more", …, "Last played", "28-11-2025". Nintendo only
     * gives whole hours there ("or more"), so this is a floor: Dotplay counts at least that much, without dates.
     */
    fun parseTotal(texts: List<String>): Total? {
        val t = texts.map { it.replace("\u200B", "").trim() }
        val at = t.indexOfFirst { PLAY_TIME.matches(it) }
        if (at < 1 || at + 1 >= t.size) return null
        val title = clean(t[at - 1])
        val m = TOTAL.find(t[at + 1] + " " + t.getOrElse(at + 2) { "" })
        val minutes = when {
            m != null -> m.groupValues[1].toInt().let { n -> if (m.groupValues[2].lowercase().startsWith("m")) n else n * 60 }
            // under an hour Nintendo only says "a short time": counted as half an hour, the middle of 0–60
            SHORT_TIME.containsMatchIn(t[at + 1]) -> 30
            else -> return null
        }
        fun after(r: Regex) = t.indexOfFirst { r.containsMatchIn(it) }.takeIf { it >= 0 }?.let { t.getOrNull(it + 1) }
        val last = date(after(LAST_PLAYED))
        val first = date(after(FIRST_PLAYED))
        val days = after(DAYS_PLAYED)?.let { Regex("\\d+").find(it)?.value?.toIntOrNull() } ?: 0
        return if (title.isEmpty()) null else Total(title, minutes, last, first, days)
    }

    /** "28-11-2025" (or 11/28/2025 in the US) -> 2025-11-28 */
    private fun date(s: String?): String? {
        val p = Regex("(\\d{1,4})\\D+(\\d{1,2})\\D+(\\d{1,4})").find(s ?: return null)?.groupValues ?: return null
        val (a, b, c) = Triple(p[1].toInt(), p[2].toInt(), p[3].toInt())
        val (y, mo, d) = when {
            a > 31 -> Triple(a, b, c)                                                   // 2025-11-28
            java.util.Locale.getDefault().country == "US" -> Triple(c, a, b)           // 11/28/2025
            else -> Triple(c, b, a)                                                     // 28-11-2025
        }
        return if (mo in 1..12 && d in 1..31 && y in 2000..2100) "%04d-%02d-%02d".format(y, mo, d) else null
    }

    /** title -> what its own screen said */
    private fun totals(ctx: Context): Map<String, Total> = runCatching {
        val o = JSONObject(prefs(ctx).getString("totals", "{}") ?: "{}")
        o.keys().asSequence().associateWith { k ->
            o.getJSONObject(k).let { Total(k, it.getInt("m"), it.optString("last").ifBlank { null }, it.optString("first").ifBlank { null }, it.optInt("days")) }
        }
    }.getOrDefault(emptyMap())

    fun totalsCount(ctx: Context) = totals(ctx).size

    fun storeTotal(ctx: Context, t: Total): Boolean {
        val all = totals(ctx).toMutableMap()
        if (all[t.title] == t) return false
        all[t.title] = t
        val json = JSONObject().apply {
            all.forEach { (k, v) -> put(k, JSONObject().put("m", v.minutes).put("last", v.lastPlayed ?: "").put("first", v.firstPlayed ?: "").put("days", v.daysPlayed)) }
        }
        prefs(ctx).edit().putString("totals", json.toString()).apply()
        return true
    }

    fun hm(m: Int) = if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"

    /** "Dotplay read your past week: Pikmin 3 Deluxe 2h 0m" */
    fun describe(week: Map<String, Map<String, Int>>): String {
        val perGame = LinkedHashMap<String, Int>()
        week.values.forEach { g -> g.forEach { (t, m) -> perGame[t] = (perGame[t] ?: 0) + m } }
        return if (perGame.isEmpty()) "✓ Dotplay read your past week: nothing played on these days"
        else "✓ Dotplay read your past week: " + perGame.entries.joinToString(", ") { "${it.key} ${hm(it.value)}" }
    }

    /** "Dotplay read Mario Kart 8 Deluxe: 80h or more, 79 days" */
    fun describe(t: Total) = "✓ Dotplay read ${t.title}: ${hm(t.minutes)} or more" + (if (t.daysPlayed > 0) ", ${t.daysPlayed} days" else "")

    /** For the list in the companion: title, minutes in the past 7 days, lifetime total (or null) */
    fun overview(ctx: Context): List<Triple<String, Int, Int?>> {
        val week = dayKey(System.currentTimeMillis() - 6L * 86400_000)
        val days = stored(ctx)
        val totals = totals(ctx)
        return (days.keys + totals.keys).filter { keep(ctx, it) }.map { t -> Triple(t, days[t].orEmpty().filterKeys { it >= week }.values.sum(), totals[t]?.minutes) }
            .sortedWith(compareByDescending<Triple<String, Int, Int?>> { it.second }.thenByDescending { it.third ?: 0 })
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("nintendo", Context.MODE_PRIVATE)

    /** title -> day -> minutes, kept for 60 days */
    fun stored(ctx: Context): Map<String, Map<String, Int>> = runCatching {
        val o = JSONObject(prefs(ctx).getString("days", "{}") ?: "{}")
        o.keys().asSequence().associateWith { title ->
            val g = o.getJSONObject(title)
            g.keys().asSequence().associateWith { g.getInt(it) }
        }
    }.getOrDefault(emptyMap())

    /** epoch millis of the last time the Past week screen was read (0 = never) */
    fun lastRead(ctx: Context) = prefs(ctx).getLong("lastRead", 0L)

    /** Merge what was read. Returns true when anything changed. */
    fun store(ctx: Context, read: Map<String, Map<String, Int>>): Boolean {
        val all = stored(ctx).mapValues { it.value.toMutableMap() }.toMutableMap()
        val before = all.toString()
        // a day's games are only added or updated, never dropped: the last day on screen may be cut off at the bottom
        read.forEach { (d, games) -> games.forEach { (title, m) -> all.getOrPut(title) { mutableMapOf() }[d] = m } }
        val cutoff = dayKey(System.currentTimeMillis() - 60L * 86400_000)
        all.values.forEach { days -> days.keys.removeAll { it < cutoff } }
        all.entries.removeAll { it.value.isEmpty() }
        val changed = all.toString() != before
        val json = JSONObject().apply { all.forEach { (t, days) -> put(t, JSONObject(days as Map<*, *>)) } }
        prefs(ctx).edit().putString("days", json.toString()).putLong("lastRead", System.currentTimeMillis()).apply()
        return changed
    }

    /**
     * What to send: one item per game, on the Switch, with the days read from Past week (0-minute days left out) and
     * the lifetime total from the game's own screen as a floor.
     */
    fun items(ctx: Context): List<PlayItem> {
        val days = stored(ctx)
        val totals = totals(ctx)
        val noon = { d: String -> minOf(System.currentTimeMillis(), java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(d)!!.time + 12 * 3600_000L) }
        return (days.keys + totals.keys).filter { keep(ctx, it) }.mapNotNull { title ->
            val played = days[title].orEmpty().filterValues { it > 0 }
            val total = totals[title]
            if (played.isEmpty() && (total == null || total.minutes <= 0)) return@mapNotNull null
            val last = listOfNotNull(played.keys.maxOrNull(), total?.lastPlayed).maxOrNull()
            PlayItem(title, "console", "Switch", "nintendo", played, totalMinutes = total?.minutes, lastPlayed = last?.let(noon),
                totalIsFloor = total != null, firstPlayed = total?.firstPlayed, daysPlayed = total?.daysPlayed ?: 0)
        }
    }
}
