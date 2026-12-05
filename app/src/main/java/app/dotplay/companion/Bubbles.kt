package app.dotplay.companion

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Icons from Material Design Icons: the same subset font as the Dotplay app (app/assets/fonts/mdi-subset.ttf).
 * Codepoints are MDI's own.
 */
object Icons {
    const val SYNC = 0xF04E6
    const val PROFILE = 0xF0B55
    const val CLOCK = 0xF0150
    const val GAMEPAD = 0xF0297
    const val PLUS = 0xF0415
    const val IMPORT = 0xF0B8F
    const val REPLAY = 0xF0459
    const val UNLINK = 0xF033A
    const val ANDROID = 0xF0032
    const val CHECK = 0xF012C

    /** Same choice as platformIcon() in the Dotplay app. */
    fun platform(type: String, platform: String): Int {
        val p = platform.lowercase()
        return when {
            type == "steam" || "steam" in p -> 0xF04D3
            "switch" in p -> 0xF07E1
            "wii u" in p -> 0xF072D
            "wii" in p -> 0xF05AB
            Regex("""(^|\s)(gb|gbc|gba|game boy)""").containsMatchIn(p) -> 0xF1393
            Regex("""(^|\s)(3ds|ds|nds)\b""").containsMatchIn(p) -> 0xF1393
            Regex("""ps ?vita|psp|ps[1-5]|playstation""").containsMatchIn(p) -> 0xF0414
            "xbox" in p -> 0xF05B9
            Regex("""n64|snes|nes|gamecube|famicom""").containsMatchIn(p) -> 0xF0B82
            Regex("""genesis|mega drive|saturn|dreamcast|sega""").containsMatchIn(p) -> 0xF0EB5
            type == "mobile" || "android" in p -> ANDROID
            type == "pc" || "pc" in p || "recomp" in p -> 0xF07C0
            else -> GAMEPAD
        }
    }

    fun glyph(code: Int) = String(Character.toChars(code))
}

/**
 * Game covers for the bubbles. The server sends a cover per game after a sync; they're fetched once (https only),
 * kept small in the app's cache folder and in memory.
 */
object Covers {
    private val mem = LruCache<String, Bitmap>(24)
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun load(ctx: Context, url: String, done: (Bitmap) -> Unit) {
        mem.get(url)?.let { done(it); return }
        if (!url.startsWith("https://")) return
        val file = File(File(ctx.cacheDir, "covers").apply { mkdirs() }, sha1(url))
        io.execute {
            val bmp = runCatching {
                if (!file.exists()) {
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.connectTimeout = 10000; c.readTimeout = 15000
                    c.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
                    c.disconnect()
                }
                // decode at most ~300px: a bubble is never bigger than that
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                var sample = 1
                while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 300) sample *= 2
                BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            }.getOrNull()
            if (bmp == null) { file.delete(); return@execute }
            mem.put(url, bmp)
            main.post { done(bmp) }
        }
    }

    private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}

/**
 * A game as a round bubble, like the Dotplay app's GameBubble: a dark ring, the cover (or a coloured bubble with the
 * first letter) and a platform badge in the corner, mint when it's emulated. Big bubbles breathe a little.
 */
class GameBubble(
    ctx: Context,
    private val title: String,
    private val platformType: String,
    platform: String,
    cover: String?,
    private val sizeDp: Int,
) : View(ctx) {
    private val density = ctx.resources.displayMetrics.density
    private val emu = platformType == "emulated"
    private val icon = Icons.glyph(Icons.platform(platformType, platform))
    private val hash = title.hashCode().let { if (it < 0) -it else it }
    private var bitmap: Bitmap? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val letterFont: Typeface = ctx.resources.getFont(R.font.spacegrotesk_bold)
    private val iconFont: Typeface = ctx.resources.getFont(R.font.mdi)
    private var breathing: ValueAnimator? = null

    init {
        contentDescription = "$title, ${if (emu) "emulated" else "original"}"
        if (cover != null) Covers.load(ctx, cover) { bitmap = it; invalidate() }
    }

    override fun onMeasure(w: Int, h: Int) {
        val px = (sizeDp * density).toInt()
        setMeasuredDimension(px, px)
    }

    override fun onDraw(c: Canvas) {
        val s = width.toFloat()
        val r = s / 2
        val ring = (if (sizeDp < 70) 4 else 6) * density
        // ring, with a hairline around it
        paint.shader = null; paint.style = Paint.Style.FILL
        paint.color = RING_LINE; c.drawCircle(r, r, r, paint)
        paint.color = RING; c.drawCircle(r, r, r - density, paint)
        val inner = r - ring
        val bmp = bitmap
        if (bmp != null) {
            // centre crop, anchored at the top like the app (covers have the title up there)
            val scale = maxOf(inner * 2 / bmp.width, inner * 2 / bmp.height)
            val m = Matrix().apply { setScale(scale, scale); postTranslate(r - bmp.width * scale / 2, ring) }
            paint.shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(m) }
            c.drawCircle(r, r, inner, paint)
            paint.shader = null
        } else {
            val (a, b) = GRADIENTS[hash % GRADIENTS.size]
            paint.shader = LinearGradient(r - inner, r - inner, r + inner, r + inner, a, b, Shader.TileMode.CLAMP)
            c.drawCircle(r, r, inner, paint)
            paint.shader = null
            paint.color = Color.argb(205, 255, 255, 255)
            paint.typeface = letterFont; paint.textSize = s * 0.36f; paint.textAlign = Paint.Align.CENTER
            val letter = title.trim().take(1).uppercase().ifEmpty { "?" }
            c.drawText(letter, r, r - (paint.descent() + paint.ascent()) / 2, paint)
        }
        // platform badge in the corner
        val badge = (if (sizeDp < 70) maxOf(18f, sizeDp * 0.36f) else maxOf(22f, sizeDp * 0.3f)) * density
        val br = badge / 2
        val cx = s - br; val cy = s - br
        paint.color = RING; c.drawCircle(cx, cy, br, paint)
        paint.color = if (emu) Ui.ACCENT else Ui.BUTTON; c.drawCircle(cx, cy, br - 2 * density, paint)
        paint.color = if (emu) Ui.ON_ACCENT else Ui.TEXT
        paint.typeface = iconFont; paint.textSize = badge * 0.56f; paint.textAlign = Paint.Align.CENTER
        c.drawText(icon, cx, cy - (paint.descent() + paint.ascent()) / 2, paint)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (sizeDp < 60) return
        // breathe like the app: 1 -> 1.03, each bubble at its own pace so they never move in step
        breathing = ValueAnimator.ofFloat(1f, 1.03f).apply {
            duration = (2000 + (hash % 5) * 225).toLong()
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { val v = it.animatedValue as Float; scaleX = v; scaleY = v }
            start()
            currentPlayTime = ((hash % 7) * 350).toLong()
        }
    }

    override fun onDetachedFromWindow() {
        breathing?.cancel(); breathing = null
        super.onDetachedFromWindow()
    }

    companion object {
        val RING = Color.parseColor("#2A2736")
        val RING_LINE = Color.parseColor("#3A3748")
        /** for games without a cover, like the identity's letter bubbles */
        val GRADIENTS = listOf(
            Color.parseColor("#F2B6CF") to Color.parseColor("#7A3556"),
            Color.parseColor("#D8344A") to Color.parseColor("#5A1220"),
            Color.parseColor("#F08A4B") to Color.parseColor("#6A1E14"),
            Color.parseColor("#7CCB7F") to Color.parseColor("#2F6A3A"),
            Color.parseColor("#9C8CF2") to Color.parseColor("#3B2F66"),
            Color.parseColor("#6FB7E8") to Color.parseColor("#263B5E"),
        )
    }
}

/** Round icon button (a bubble) with its label under it, like the identity's round buttons. [go] makes it mint. */
fun Ui.roundButton(ctx: Context, label: String, icon: Int, go: Boolean = false, size: Int = 58, slot: Int = 78, onClick: () -> Unit): LinearLayout =
    LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        isClickable = true; isFocusable = true
        contentDescription = label
        setOnClickListener { onClick() }
        // every bubble sits in a slot of the same height, so a big one and small ones line up with their labels
        val box = android.widget.FrameLayout(ctx)
        addView(box, LinearLayout.LayoutParams(dp(maxOf(size, slot)), dp(maxOf(size, slot))))
        box.addView(TextView(ctx).apply {
            text = Icons.glyph(icon)
            typeface = ctx.resources.getFont(R.font.mdi)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, size * 0.45f)
            setTextColor(if (go) Ui.ON_ACCENT else Ui.TEXT)
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(if (go) Ui.ACCENT else Ui.BUTTON)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, android.widget.FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER))
        addView(text(label, 13f, Ui.TEXT, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) })
    }

/** "54m", "1.5h" */
fun fmtMinutes(min: Int): String = if (min < 60) "${min}m" else String.format(java.util.Locale.US, "%.1fh", min / 60f).replace(".0h", "h")

/** A bubble with its title and minutes under it, like the Dotplay app's Bubble, for a row of games. */
fun Ui.gameTile(ctx: Context, item: PlayItem, covers: Map<String, String>, size: Int = 76): LinearLayout =
    LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(GameBubble(ctx, item.title, item.platformType, item.platform, covers[item.title], size))
        addView(text(item.title, 12f, Ui.TEXT).apply {
            gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(6), 0, 0)
        }, LinearLayout.LayoutParams(dp(size + 16), -2))
        addView(number(fmtMinutes(item.days.values.sum()), 14f, Ui.ACCENT).apply { gravity = Gravity.CENTER })
    }

/** Spin a round button's icon (while syncing); stops by itself when the screen is rebuilt. */
fun LinearLayout.spinIcon() {
    val icon = (getChildAt(0) as? android.view.ViewGroup)?.getChildAt(0) ?: return
    android.animation.ObjectAnimator.ofFloat(icon, View.ROTATION, 0f, 360f).apply {
        duration = 900; repeatCount = android.animation.ValueAnimator.INFINITE
        interpolator = android.view.animation.LinearInterpolator()
        start()
    }
}
