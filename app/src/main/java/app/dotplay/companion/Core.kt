package app.dotplay.companion

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Settings stored on the device. */
class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("dotplay", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = (p.getString("server", "") ?: "").ifBlank { DEFAULT_SERVER }
        set(v) = p.edit().putString("server", v.trim().trimEnd('/')).apply()

    var deviceKey: String
        get() = p.getString("key", "") ?: ""
        set(v) = p.edit().putString("key", v.trim()).apply()

    /** package name -> platform label (e.g. "Android") */
    var trackedApps: Set<String>
        get() = p.getStringSet("apps", emptySet()) ?: emptySet()
        set(v) = p.edit().putStringSet("apps", v).apply()

    /** Game title (as sent) -> cover URL, from the server's answer to a sync; shown in the bubbles. */
    var covers: Map<String, String>
        get() = runCatching {
            val o = JSONObject(p.getString("covers", "{}") ?: "{}")
            o.keys().asSequence().associateWith { o.getString(it) }
        }.getOrDefault(emptyMap())
        set(v) = p.edit().putString("covers", JSONObject(v).toString()).apply()

    var lastSync: String
        get() = p.getString("lastSync", "never") ?: "never"
        set(v) = p.edit().putString("lastSync", v).putLong("lastSyncAt", System.currentTimeMillis()).apply()

    /** epoch millis of the last successful sync (0 = never) */
    val lastSyncAt: Long get() = p.getLong("lastSyncAt", 0L)

    /** Storage Access Framework tree URI of the Cocoon folder, for launch_debug.log */
    var cocoonTree: String?
        get() = p.getString("cocoonTree", null)
        set(v) = p.edit().putString("cocoonTree", v).apply()

    /** @username this device is linked to (shown in the app) */
    var linkedUser: String?
        get() = p.getString("linkedUser", null)
        set(v) = p.edit().putString("linkedUser", v).apply()

    /** background sync interval in minutes; 0 = only when the app is opened. Default every 3 hours. */
    var syncEveryMinutes: Int
        get() = p.getInt("syncEvery", 180)
        set(v) = p.edit().putInt("syncEvery", v).apply()

    /** fingerprint of the last data sent, so an unchanged sync costs no network traffic */
    var lastSentHash: String
        get() = p.getString("lastSentHash", "") ?: ""
        set(v) = p.edit().putString("lastSentHash", v).apply()

    /** setup wizard finished (or skipped) */
    var setupDone: Boolean
        get() = p.getBoolean("setupDone", false)
        set(v) = p.edit().putBoolean("setupDone", v).apply()

    fun unlink() = p.edit().remove("key").remove("linkedUser").putBoolean("setupDone", false).apply()

    val configured get() = serverUrl.isNotBlank() && deviceKey.isNotBlank()
}

const val DEFAULT_SERVER = "https://dotplayapp.com/api"

/** One game with playtime ready to send to the server. */
data class PlayItem(
    val title: String,
    val platformType: String,       // "mobile" | "emulated" | ...
    val platform: String,           // "Android", "PS2", ...
    val source: String,             // "android" | "cocoon"
    val days: Map<String, Int> = emptyMap(),   // yyyy-MM-dd -> minutes
    val totalMinutes: Int? = null,
    val lastPlayed: Long? = null,   // epoch millis
    /** stretches cut at [UsageTracker.MAX_STRETCH_MS] (shown in the companion, not sent): "4 Dec: 10h 45m on screen" */
    val capped: List<String> = emptyList(),
    /** [totalMinutes] is "at least", without dates (Nintendo's "80 hours or more") */
    val totalIsFloor: Boolean = false,
    /** with [totalIsFloor]: first day played (yyyy-MM-dd) and how many days, so Dotplay can spread the estimate */
    val firstPlayed: String? = null,
    val daysPlayed: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("title", title)
        put("platformType", platformType)
        put("platform", platform)
        put("source", source)
        if (days.isNotEmpty()) put("days", JSONArray().apply {
            days.forEach { (d, m) -> put(JSONObject().put("day", d).put("minutes", m)) }
        })
        totalMinutes?.let { put("totalMinutes", it) }
        if (totalIsFloor) put("totalIsFloor", true)
        firstPlayed?.let { put("firstPlayed", it) }
        if (daysPlayed > 0) put("daysPlayed", daysPlayed)
        lastPlayed?.let { put("lastPlayed", isoUtc(it)) }
    }
}

/** Only the last 7 days (today included), and only if something was played in them: for "This week". */
fun List<PlayItem>.thisWeek(): List<PlayItem> {
    val from = dayKey(System.currentTimeMillis() - 6L * 86400_000)
    return mapNotNull { i -> i.copy(days = i.days.filterKeys { it >= from }).takeIf { it.days.values.sum() > 0 } }
}

fun dayKey(millis: Long): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(millis))

fun isoUtc(millis: Long): String =
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(millis))

object Api {
    private fun request(method: String, url: String, body: String? = null, key: String? = null): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.setRequestProperty("Accept", "application/json")
        if (key != null) conn.setRequestProperty("Authorization", "Bearer $key")
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText() ?: ""
        conn.disconnect()
        return code to text
    }

    private fun json(code: Int, text: String): JSONObject {
        val o = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
        if (code !in 200..299) throw RuntimeException(o.optString("error").ifBlank { "HTTP $code" })
        return o
    }

    data class PairStart(val pairId: String, val code: String, val linkUrl: String, val expiresIn: Int)
    data class PairResult(val status: String, val key: String?, val username: String?, val serverUrl: String?)

    /** Ask the server for a link code (no account needed). */
    fun pairStart(server: String, device: String): PairStart {
        val (c, t) = request("POST", "$server/pair/start", JSONObject().put("device", device).toString())
        val o = json(c, t)
        return PairStart(o.getString("pairId"), o.getString("code"), o.getString("linkUrl"), o.optInt("expiresIn", 600))
    }

    /** pending | approved (with key) | expired */
    fun pairStatus(server: String, pairId: String): PairResult {
        val (c, t) = request("GET", "$server/pair/status?pairId=$pairId")
        val o = json(c, t)
        return PairResult(o.optString("status"), o.optString("key").ifBlank { null }, o.optString("username").ifBlank { null },
            o.optString("serverUrl").ifBlank { null })
    }

    /** POST items to /companion/sync. Returns a short status message. Throws on failure. */
    fun sync(prefs: Prefs, device: String, items: List<PlayItem>): String {
        if (!prefs.configured) throw IllegalStateException("Set the server URL and device key first")
        val body = JSONObject()
            .put("device", device)
            .put("items", JSONArray().apply { items.forEach { put(it.toJson()) } })
            .toString()
        val conn = URL(prefs.serverUrl + "/companion/sync").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Authorization", "Bearer ${prefs.deviceKey}")
        conn.outputStream.use { it.write(body.toByteArray()) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText() ?: ""
        conn.disconnect()
        if (code !in 200..299) {
            val msg = runCatching { JSONObject(text).getString("error") }.getOrDefault("HTTP $code")
            throw RuntimeException(msg)
        }
        // covers for the bubbles (older servers don't send them)
        runCatching { JSONObject(text).optJSONObject("covers") }.getOrNull()?.let { o ->
            prefs.covers = prefs.covers + o.keys().asSequence().associateWith { o.getString(it) }
        }
        return "Synced ${items.size} games"
    }
}

/** Reads foreground time of chosen apps from Android's usage stats. */
object UsageTracker {
    fun hasPermission(ctx: Context): Boolean {
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29)
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        else @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    data class AppEntry(val pkg: String, val label: String, val isGame: Boolean)

    fun launchableApps(ctx: Context): List<AppEntry> {
        val pm = ctx.packageManager
        val intent = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != ctx.packageName }
            .map {
                val game = Build.VERSION.SDK_INT >= 26 && it.category == ApplicationInfo.CATEGORY_GAME ||
                    (it.flags and ApplicationInfo.FLAG_IS_GAME) != 0
                AppEntry(it.packageName, pm.getApplicationLabel(it).toString(), game)
            }
            .sortedWith(compareBy({ !it.isGame }, { it.label.lowercase() }))
    }

    fun label(ctx: Context, pkg: String): String = try {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA)).toString()
    } catch (e: Exception) { pkg }

    /** [onScreen]: how long it really was on screen when the span was cut at [MAX_STRETCH_MS], else null */
    data class Span(val start: Long, val end: Long, val onScreen: Long? = null)

    /**
     * Longest stretch counted in one go. Emulators keep the screen on, so a game left running looks like hours of
     * play with no screen-off in between (4 Dec: 10h 45m of Super Mario RPG that was 54 minutes). Longer stretches
     * count up to this and are listed, so you can correct the day in Dotplay.
     */
    const val MAX_STRETCH_MS = 3L * 3600_000

    /** "4 Dec: 10h 45m on screen without a break, counted 3h" for the cut spans */
    fun cappedNotes(spans: List<Span>): List<String> = spans.mapNotNull { s ->
        s.onScreen?.let { "${SimpleDateFormat("d MMM", Locale.ENGLISH).format(Date(s.start))}: ${hm(it)} on screen without a break, counted ${hm(s.end - s.start)}" }
    }

    private fun hm(ms: Long): String {
        val m = ms / 60000
        return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"
    }

    /**
     * Foreground spans of the given packages over the last [days] days.
     * Android keeps detailed events for roughly a week, so we sync at least daily.
     */
    fun spans(ctx: Context, packages: Set<String>, days: Int = 7): Map<String, List<Span>> {
        if (packages.isEmpty() || !hasPermission(ctx)) return emptyMap()
        val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val start = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, -days)
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
        }.timeInMillis
        val end = System.currentTimeMillis()
        val events = usm.queryEvents(start, end)
        val ev = UsageEvents.Event()
        val openSince = HashMap<String, Long>()
        // Which activities of each app are on screen. An app is "open" while any of them is. Apps that start through a
        // trampoline (PokeDaisy: LaunchActivity -> PokeDaisyActivity) report the trampoline's STOPPED *after* the game
        // activity resumed, so closing the app on any pause/stop would cut the whole session to zero.
        val resumed = HashMap<String, MutableSet<String>>()
        val out = HashMap<String, MutableList<Span>>()

        fun close(pkg: String, at: Long) {
            resumed.remove(pkg)
            val s = openSince.remove(pkg) ?: return
            if (at > s) out.getOrPut(pkg) { mutableListOf() } +=
                if (at - s > MAX_STRETCH_MS) Span(s, s + MAX_STRETCH_MS, onScreen = at - s) else Span(s, at)
        }

        while (events.hasNextEvent()) {
            events.getNextEvent(ev)
            val pkg = ev.packageName
            if (pkg !in packages && ev.eventType != UsageEvents.Event.SCREEN_NON_INTERACTIVE &&
                ev.eventType != UsageEvents.Event.DEVICE_SHUTDOWN) continue
            val activity = ev.className ?: ""
            when (ev.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    resumed.getOrPut(pkg) { HashSet() } += activity
                    if (pkg !in openSince) openSince[pkg] = ev.timeStamp
                }
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> {
                    val set = resumed[pkg]
                    set?.remove(activity)
                    if (set.isNullOrEmpty()) close(pkg, ev.timeStamp)
                }
                UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.DEVICE_SHUTDOWN ->
                    openSince.keys.toList().forEach { close(it, ev.timeStamp) }
            }
        }
        openSince.keys.toList().forEach { close(it, end) }   // still playing right now
        return out
    }

    /**
     * Minutes per day for each tracked Android app. Apps with an active [GameMapping] are reported as that game
     * (with [mappedSource], so it lines up with Cocoon history for the same game); other apps as themselves.
     */
    fun collect(
        ctx: Context,
        packages: Set<String>,
        days: Int = 7,
        mappings: Map<String, GameMapping> = emptyMap(),
        mappedSource: String = "android",
    ): List<PlayItem> =
        spans(ctx, packages + mappings.keys, days).mapNotNull { (pkg, list) ->
            val byDay = HashMap<String, Long>()
            list.forEach { addSpan(byDay, it.start, it.end) }
            val minutes = byDay.mapValues { (it.value / 60000).toInt() }.filterValues { it > 0 }
            if (minutes.isEmpty()) null
            else mappings[pkg]?.let { m ->
                PlayItem(m.title, m.platformType, m.platform, mappedSource, minutes, lastPlayed = list.maxOf { it.end }, capped = cappedNotes(list))
            } ?: PlayItem(label(ctx, pkg), "mobile", "Android", "android", minutes, lastPlayed = list.maxOf { it.end }, capped = cappedNotes(list))
        }

    /** Split a session across midnight boundaries. */
    fun addSpan(byDay: HashMap<String, Long>, from: Long, to: Long) {
        var s = from
        while (s < to) {
            val midnight = Calendar.getInstance().apply {
                timeInMillis = s
                add(Calendar.DAY_OF_YEAR, 1)
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val e = minOf(to, midnight)
            val k = dayKey(s)
            byDay[k] = (byDay[k] ?: 0L) + (e - s)
            s = e
        }
    }
}
