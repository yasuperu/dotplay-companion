package app.dotplay.companion

import android.app.Presentation
import android.content.Context
import android.os.Bundle
import android.view.Display
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * Second-screen view for dual-screen handhelds (AYN Thor bottom screen):
 * hours this week, a dot bar per day and the games you played, all computed on the device.
 */
class DashboardPresentation(ctx: Context, display: Display) : Presentation(ctx, display) {
    private lateinit var ui: Ui
    private lateinit var root: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(context)
        root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(22), ui.dp(22), ui.dp(22), ui.dp(22))
        }
        setContentView(ScrollView(context).apply { background = ui.wallpaper(); addView(root) })
        render(emptyList(), "never")
    }

    /** While setting up: the logo and where you are in the steps (they happen on the top screen). */
    fun renderSetup(step: Int) {
        if (!::root.isInitialized) return
        root.removeAllViews()
        root.gravity = android.view.Gravity.CENTER_HORIZONTAL
        ui.space(root, 8)
        root.addView(ui.logo(44))
        root.addView(ui.text("Companion", 18f, Ui.DIM).apply { gravity = android.view.Gravity.CENTER })
        ui.space(root, 14)
        val card = ui.card(root)
        card.addView(ui.title("Setting up on the top screen", 20f))
        ui.space(card, 8)
        val steps = listOf("Link your Dotplay account", "Allow usage access", "Choose the Cocoon folder", "Pick extra games", "First sync")
        steps.forEachIndexed { i, s ->
            val done = i + 1 < step
            val now = i + 1 == step
            card.addView(ui.text("${if (done) "✓" else "${i + 1}."}  $s", 16f, if (now) Ui.ACCENT else if (done) Ui.TEXT else Ui.DIM, bold = now))
            ui.space(card, 6)
        }
        ui.space(root, 14)
        root.addView(ui.text("When you're done, this screen shows your week.", 14f, Ui.DIM).apply { gravity = android.view.Gravity.CENTER })
    }

    fun render(items: List<PlayItem>, lastSync: String, covers: Map<String, String> = emptyMap()) {
        if (!::root.isInitialized) return
        root.removeAllViews()
        root.gravity = android.view.Gravity.START
        val total = items.sumOf { it.days.values.sum() }
        root.addView(ui.label("● This week on this device", Ui.ACCENT))

        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(ui.number(fmt(total), 54f, Ui.ACCENT))
        // sits on the big number's baseline
        head.addView(ui.text("  ${items.size} ${if (items.size == 1) "game" else "games"}", 16f, Ui.DIM))
        root.addView(head)

        // your games float: the bigger the bubble, the more you played it this week
        val top = items.sortedByDescending { it.days.values.sum() }
        if (top.isNotEmpty()) {
            val best = maxOf(1, top.first().days.values.sum())
            val float = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER
                setPadding(0, ui.dp(10), 0, ui.dp(10))
            }
            val lift = intArrayOf(0, 34, 10, 40)
            top.take(4).forEachIndexed { i, g ->
                val size = (64 + 76 * Math.sqrt(g.days.values.sum().toDouble() / best)).toInt()
                float.addView(GameBubble(context, g.title, g.platformType, g.platform, covers[g.title], size),
                    LinearLayout.LayoutParams(-2, -2).apply {
                        topMargin = ui.dp(lift[i]); marginStart = ui.dp(if (i == 0) 0 else 10)
                        gravity = android.view.Gravity.TOP
                    })
            }
            root.addView(float, LinearLayout.LayoutParams(-1, -2))
        }

        // one dot per day: bigger means longer, a small empty dot is a day you didn't play
        val days = (6 downTo 0).map { dayKey(System.currentTimeMillis() - it * 86_400_000L) }
        val perDay = days.map { d -> items.sumOf { it.days[d] ?: 0 } }
        val max = maxOf(1, perDay.maxOrNull() ?: 1)
        val card = ui.card(root)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val fmtDay = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        val weekday = java.text.SimpleDateFormat("EEEEE", java.util.Locale.ENGLISH)
        perDay.forEachIndexed { i, m ->
            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL }
            val box = android.widget.FrameLayout(context)
            val d = if (m > 0) (14 + 22 * Math.sqrt(m.toDouble() / max)).toInt() else 7
            box.addView(android.view.View(context).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    if (m > 0) setColor(Ui.ACCENT)
                    else if (i == 6) { setColor(android.graphics.Color.TRANSPARENT); setStroke(ui.dp(2), Ui.ACCENT) }   // today, still to come
                    else setColor(Ui.FAINT)
                }
                contentDescription = if (m > 0) "${days[i]}: ${fmt(m)}" else "${days[i]}: not played"
            }, android.widget.FrameLayout.LayoutParams(ui.dp(if (m == 0 && i == 6) 16 else d), ui.dp(if (m == 0 && i == 6) 16 else d), android.view.Gravity.CENTER))
            col.addView(box, LinearLayout.LayoutParams(ui.dp(38), ui.dp(38)))
            val label = runCatching { weekday.format(fmtDay.parse(days[i])!!) }.getOrDefault(days[i].takeLast(2))
            col.addView(ui.text(label, 12f, if (i == 6) Ui.TEXT else Ui.DIM, bold = true).apply { gravity = android.view.Gravity.CENTER })
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        }
        card.addView(row)

        // games: a small bubble, the title and how far it filled up this week
        val games = ui.card(root)
        if (items.isEmpty()) games.addView(ui.text("No playtime yet this week. Start something in Cocoon!", 15f, Ui.DIM))
        val list = top.take(8)
        val most = list.firstOrNull()?.days?.values?.sum() ?: 1
        list.forEachIndexed { i, g ->
            val m = g.days.values.sum()
            val line = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, ui.dp(if (i == 0) 0 else 12), 0, 0)
            }
            line.addView(GameBubble(context, g.title, g.platformType, g.platform, covers[g.title], 52))
            val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(14), 0, ui.dp(10), 0) }
            texts.addView(ui.text(g.title, 16f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            texts.addView(ui.text(g.platform, 13f, Ui.DIM))
            texts.addView(ui.dotLine(m.toFloat() / most))
            line.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(ui.number(fmt(m), 20f, Ui.ACCENT))
            games.addView(line)
        }
        root.addView(ui.text("Last sync: $lastSync", 12f, Ui.DIM))
    }

    private fun fmt(min: Int): String = if (min < 60) "${min}m" else String.format(java.util.Locale.US, "%.1fh", min / 60f).replace(".0h", "h")
}
