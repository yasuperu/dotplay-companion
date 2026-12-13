package app.dotplay.companion

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Uploads playtime (Cocoon games + tracked Android games).
 * Runs in the background at the interval you choose (default every 3 hours, only with network and when the battery
 * isn't low), once when the companion is opened, and from the Sync now button. Android batches these runs with other
 * apps' background work. When nothing changed since the last send, no network request is made at all.
 * Sending is idempotent (absolute minutes per day), so extra syncs never double count.
 */
class SyncWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val prefs = Prefs(applicationContext)
        if (!prefs.configured) return Result.success()
        return try {
            sendIfChanged(applicationContext, prefs, force = false)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        /** Cocoon games (emulator time credited to the launched game) + tracked Android games + Switch games from the Nintendo app. */
        fun collectAll(ctx: Context, prefs: Prefs): List<PlayItem> {
            val mappings = GameMappings.active(ctx)
            val cocoon = runCatching { CocoonLog.collect(ctx, prefs, skipPackages = mappings.keys) }.getOrDefault(emptyList())
            // On a Cocoon device, mapped apps use the "cocoon" source so they merge with imported Cocoon history
            val source = if (prefs.cocoonTree != null) "cocoon" else "android"
            val android = UsageTracker.collect(ctx, prefs.trackedApps, mappings = mappings, mappedSource = source)
            // Switch playtime read from the Nintendo Store app
            val nintendo = runCatching { NintendoWeek.items(ctx) }.getOrDefault(emptyList())
            // debug builds only: what a sync would send, to test it against a local server
            if (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                runCatching { java.io.File(ctx.cacheDir, "last-sync.json").writeText(org.json.JSONArray((cocoon + android + nintendo).map { it.toJson() }).toString()) }
            }
            return cocoon + android + nintendo
        }

        /**
         * Collect and send. Skips the network entirely when the data equals what was sent last time
         * (unless [force], e.g. the Sync now button). Returns a short status line.
         */
        fun sendIfChanged(ctx: Context, prefs: Prefs, force: Boolean): String {
            val items = collectAll(ctx, prefs)
            val hash = items.joinToString("|") { it.toJson().toString() }.hashCode().toString()
            val msg = when {
                items.isEmpty() -> "Nothing new to send"
                !force && hash == prefs.lastSentHash -> "Nothing changed since the last sync"
                else -> Api.sync(prefs, deviceName(), items).also { prefs.lastSentHash = hash }
            }
            prefs.lastSync = DateFormat.getDateTimeInstance().format(Date())
            return msg + items.joinToString("") { item ->
                "\n· ${item.title} [${item.platform}]: ${item.days.values.sum()} min" +
                    item.capped.joinToString("") { "\n    ⚠ $it. Too much? Correct the day in Dotplay." }
            }
        }

        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        private val background = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        /** Background sync at the chosen interval; "only when opened" cancels it. */
        fun schedule(ctx: Context) {
            val every = Prefs(ctx).syncEveryMinutes
            val wm = WorkManager.getInstance(ctx)
            if (every <= 0) { wm.cancelUniqueWork("dotplay-sync"); return }
            val req = PeriodicWorkRequestBuilder<SyncWorker>(every.toLong(), TimeUnit.MINUTES).setConstraints(background).build()
            wm.enqueueUniquePeriodicWork("dotplay-sync", ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        val INTERVALS = listOf(60 to "Every hour", 180 to "Every 3 hours (recommended)", 720 to "Twice a day", 0 to "Only when I open the app")
        /** Fits under a round button: "Every 3h", "When opened" */
        fun intervalShort(minutes: Int) = when (minutes) {
            0 -> "When opened"; 60 -> "Every hour"; 180 -> "Every 3h"; 720 -> "Twice a day"; else -> "Every ${minutes}m"
        }
        fun intervalLabel(minutes: Int) = INTERVALS.firstOrNull { it.first == minutes }?.second?.substringBefore(" (") ?: "Every $minutes min"

        /** One sync as soon as there is network, e.g. when the companion opens. */
        fun runNow(ctx: Context) {
            val req = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(online).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("dotplay-sync-now", ExistingWorkPolicy.REPLACE, req)
        }
    }
}

fun deviceName(): String = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

/**
 * Once a week: "Update your Switch playtime". Skipped when Past week was read in the last 6 days anyway.
 * Tapping it opens the companion, which starts the update (only the past week).
 */
class NintendoReminder(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val ctx = applicationContext
        if (!NintendoReader.switchedOn(ctx) || System.currentTimeMillis() - NintendoWeek.lastRead(ctx) < 6 * 86400_000L) return Result.success()
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(
            android.app.NotificationChannel(CHANNEL, "Switch playtime reminder", android.app.NotificationManager.IMPORTANCE_DEFAULT))
        val open = android.app.PendingIntent.getActivity(ctx, 7,
            android.content.Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_UPDATE_SWITCH)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val n = android.app.Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle("Update your Switch playtime")
            .setContentText("Tap and Dotplay reads your past week in the Nintendo app. Nintendo only keeps 7 days.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(7, n) }
        return Result.success()
    }

    companion object {
        const val CHANNEL = "switch-reminder"

        fun set(ctx: Context, on: Boolean) {
            ctx.getSharedPreferences("nintendo", Context.MODE_PRIVATE).edit().putBoolean("remind", on).apply()
            val wm = WorkManager.getInstance(ctx)
            if (!on) { wm.cancelUniqueWork("switch-reminder"); return }
            val req = PeriodicWorkRequestBuilder<NintendoReminder>(1, TimeUnit.DAYS).build()   // checks daily, reminds after 6 days
            wm.enqueueUniquePeriodicWork("switch-reminder", ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        fun on(ctx: Context) = ctx.getSharedPreferences("nintendo", Context.MODE_PRIVATE).getBoolean("remind", false)
    }
}
