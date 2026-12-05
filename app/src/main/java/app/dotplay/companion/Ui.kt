package app.dotplay.companion

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * View kit after the Dotplay identity ("one dot is one session · Y2K gamer, calm"): a dark night with a soft glow of
 * green, lilac and peach and a faint dot grid behind calm, solid panels; Space Grotesk for titles, Inter for everything
 * you read, Doto dot-matrix digits for big numbers, mint green for what you can do.
 */
class Ui(private val ctx: Context) {
    companion object {
        val ACCENT = Color.parseColor("#7CCB7F")
        val ON_ACCENT = Color.parseColor("#0F2A12")
        val ACCENT_SOFT = Color.parseColor("#297CCB7F")
        val TEXT = Color.parseColor("#F2F1F5")
        val DIM = Color.parseColor("#9A97A6")
        val FAINT = Color.parseColor("#2E2C38")          // an empty dot
        val LINE = Color.parseColor("#14FFFFFF")         // separators, 8 % white
        val CARD = Color.parseColor("#E61B1924")         // panel: rgba(27,25,36,.9)
        val CARD_BORDER = Color.parseColor("#12FFFFFF")  // 7 % white
        val BUTTON = Color.parseColor("#24222E")         // round/pill button, input field
        val DANGER = Color.parseColor("#E5646A")
        val BG = Color.parseColor("#131218")
        val BG_TOP = Color.parseColor("#17201A")
        val BG_MID = Color.parseColor("#1A1626")
        val BG_BOTTOM = Color.parseColor("#221A1C")
        val GREEN_BLOB = Color.parseColor("#8C4E8A4A")
        val LILAC_BLOB = Color.parseColor("#8C5E4C9E")
        val PEACH_BLOB = Color.parseColor("#8C8A5236")
        val GRID_DOT = Color.parseColor("#12FFFFFF")
    }

    private val regular: Typeface = ctx.resources.getFont(R.font.inter_regular)
    private val semibold: Typeface = ctx.resources.getFont(R.font.inter_semibold)
    private val heading: Typeface = ctx.resources.getFont(R.font.spacegrotesk_bold)
    private val dots: Typeface = ctx.resources.getFont(R.font.doto_black)

    fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
    private fun dpf(v: Float) = v * ctx.resources.displayMetrics.density

    /** The night background: a soft glow of green, lilac and peach with a faint dot grid on top. */
    fun wallpaper(): LayerDrawable {
        val base = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(BG_TOP, BG_MID, BG_BOTTOM))
        fun blob(color: Int, cx: Float, cy: Float, r: Int) = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            colors = intArrayOf(color, Color.TRANSPARENT)
            setGradientCenter(cx, cy)
            gradientRadius = dp(r).toFloat()
        }
        return LayerDrawable(arrayOf(base,
            blob(GREEN_BLOB, 0.85f, 0.08f, 300), blob(LILAC_BLOB, 0.08f, 0.34f, 300), blob(PEACH_BLOB, 0.62f, 0.46f, 220),
            blob(GREEN_BLOB, 0.3f, 0.98f, 320), blob(LILAC_BLOB, 0.96f, 0.82f, 260), DotGrid(dpf(18f), dpf(1.2f))))
    }

    /** Faint dots every 18dp, like the identity's background grid. */
    private class DotGrid(private val pitch: Float, private val r: Float) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GRID_DOT }
        override fun draw(c: Canvas) {
            val b = bounds
            var y = b.top + pitch / 2
            while (y < b.bottom) {
                var x = b.left + pitch / 2
                while (x < b.right) { c.drawCircle(x, y, r, paint); x += pitch }
                y += pitch
            }
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    fun space(parent: LinearLayout, h: Int) = parent.addView(View(ctx), LinearLayout.LayoutParams(1, dp(h)))

    fun text(s: String, size: Float = 15f, color: Int = TEXT, bold: Boolean = false) = TextView(ctx).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        typeface = if (bold) semibold else regular
        setLineSpacing(0f, 1.3f)
        setPadding(0, dp(2), 0, dp(2))
    }

    fun title(s: String, size: Float = 30f) = text(s, size, TEXT).apply { typeface = heading; letterSpacing = -0.01f; setLineSpacing(0f, 1.1f) }

    /** Small uppercase label above a panel ("CONNECTED") */
    fun label(s: String, color: Int = DIM) = text(s.uppercase(), 13f, color).apply { typeface = semibold; letterSpacing = 0.09f }

    /** Big code like K7Q-4ZP, easy to read from across the room. */
    fun code(s: String) = text(s, 44f, TEXT).apply { typeface = heading; letterSpacing = 0.12f; gravity = Gravity.CENTER }

    fun card(parent: LinearLayout): LinearLayout {
        val c = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            // calm and flat: a solid panel with a hairline, no shadow
            background = GradientDrawable().apply { setColor(CARD); cornerRadius = dpf(24f); setStroke(dp(1), CARD_BORDER) }
        }
        parent.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        return c
    }

    fun input(value: String, hint: String, password: Boolean = false) = EditText(ctx).apply {
        setText(value); this.hint = hint; setTextColor(TEXT); setHintTextColor(DIM)
        highlightColor = ACCENT_SOFT
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = regular
        inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_URI
        isSingleLine = true
        background = GradientDrawable().apply { setColor(BUTTON); cornerRadius = dpf(16f); setStroke(dp(1), CARD_BORDER) }
        setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(8) }
    }

    /** Pill button: accent (mint, dark text), primary (dark panel) or ghost (outline). At least 52dp tall. */
    fun button(s: String, accent: Boolean = false, ghost: Boolean = false, danger: Boolean = false, onClick: () -> Unit) = Button(ctx).apply {
        text = s; isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = semibold
        setTextColor(when { ghost -> if (danger) DANGER else TEXT; accent -> ON_ACCENT; danger -> Color.WHITE; else -> TEXT })
        background = GradientDrawable().apply {
            cornerRadius = dpf(999f)
            setColor(when { ghost -> Color.TRANSPARENT; accent -> ACCENT; danger -> DANGER; else -> BUTTON })
            if (ghost) setStroke(dp(1), if (danger) DANGER else Color.parseColor("#33FFFFFF"))
        }
        elevation = 0f
        stateListAnimator = null
        gravity = Gravity.CENTER
        minHeight = dp(52)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(10) }
    }

    /** Small text link in the accent colour. */
    fun link(s: String, onClick: () -> Unit) = text(s, 15f, ACCENT).apply {
        typeface = semibold
        setPadding(0, dp(10), 0, dp(10))
        setOnClickListener { onClick() }
    }

    /** "Step 2 of 5" with five dots, the current one green. */
    fun steps(current: Int, total: Int): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        for (i in 1..total) {
            addView(View(ctx).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (i <= current) ACCENT else FAINT) }
            }, LinearLayout.LayoutParams(dp(if (i == current) 12 else 9), dp(if (i == current) 12 else 9)).apply { marginEnd = dp(6) })
        }
        addView(label("  Step $current of $total"))
    }

    /** ✓ / • row used in the setup and on the home screen. */
    fun check(done: Boolean, s: String) = text((if (done) "✓  " else "•  ") + s, 15f, if (done) ACCENT else DIM).apply {
        typeface = if (done) semibold else regular
    }

    /** Row of dots filled up to [fraction], like the website's DotLine. */
    fun dotLine(fraction: Float, dots: Int = 24): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        val on = if (fraction > 0) maxOf(1, Math.round(fraction * dots)) else 0
        for (i in 0 until dots) {
            addView(View(ctx).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (i < on) ACCENT else FAINT) }
            }, LinearLayout.LayoutParams(dp(6), dp(6)).apply { marginEnd = dp(4) })
        }
    }

    /** Big numbers in dot-matrix digits: the dots of Dotplay, and a nod to old handheld screens. */
    fun number(s: String, size: Float, color: Int = TEXT) = text(s, size, color).apply {
        typeface = dots; fontFeatureSettings = "tnum"; setLineSpacing(0f, 1f); includeFontPadding = false
    }

    /** The Dotplay mark: a play triangle of dots with a green tip, plus the word "Dotplay". */
    fun logo(size: Int = 30): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(LogoMark(ctx), LinearLayout.LayoutParams(dp(size * 2 / 3), dp(size)))
        addView(text("dotplay", size * 0.8f, TEXT).apply { typeface = heading; letterSpacing = -0.01f; setPadding(dp(10), 0, 0, 0) })
    }

    private class LogoMark(ctx: Context) : View(ctx) {
        private val glyph = listOf("#...", "##..", "###.", "###G", "###.", "##..", "#...")
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val pitch = height / 7f
            glyph.forEachIndexed { y, row ->
                row.forEachIndexed { x, ch ->
                    if (ch == '.') return@forEachIndexed
                    paint.color = if (ch == 'G') ACCENT else TEXT
                    c.drawCircle(x * pitch + pitch / 2, y * pitch + pitch / 2, pitch * 0.4f, paint)
                }
            }
        }
    }
}
