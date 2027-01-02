package com.toonvank.crate

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import fm1.core.FirmwareUpdate
import fm1.core.InstallJournal
import fm1.core.LibraryStore
import fm1.core.MultiCatalogRepository
import fm1.core.PackageStore
import fm1.core.STOCK_SHA
import fm1.core.UpdateReason
import fm1.core.applyQueueUpdates
import fm1.core.referencedShas
import fm1.core.updates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

object Notifications {
    const val INSTALL = "install"; const val UPDATES = "updates"; const val PACK = "pack"; const val ASSIST = "assist"
    fun channels(c: Context) = c.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
        NotificationChannel(INSTALL, "fm1-assistant: installing firmware", NotificationManager.IMPORTANCE_LOW),
        NotificationChannel(PACK, "fm1-assistant: sample pack generation", NotificationManager.IMPORTANCE_LOW),
        NotificationChannel(ASSIST, "fm1-assistant: live-assist session", NotificationManager.IMPORTANCE_LOW),
        NotificationChannel(UPDATES, "fm1-assistant: new versions", NotificationManager.IMPORTANCE_DEFAULT)))
    private fun open(c: Context) = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
    fun build(c: Context, channel: String, title: String, text: String) = Notification.Builder(c, channel).setSmallIcon(R.drawable.ic_stat)
        .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open(c)).setAutoCancel(true)!!
    fun show(c: Context, id: Int, n: Notification) { runCatching { c.getSystemService(NotificationManager::class.java).notify(id, n) } }
}

/** Keeps the process alive while a firmware is written, also with the screen off or another app in front. */
class InstallService : Service() {
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = progress(this, "Keep the FM-1 connected", null)
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(ID, n)
        return START_NOT_STICKY
    }
    companion object {
        private const val ID = 7
        private fun progress(c: Context, text: String, frac: Float?) = Notifications.build(c, Notifications.INSTALL, "fm1-assistant · installing firmware", text).setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(1000, ((frac ?: 0f) * 1000).toInt(), frac == null).build()
        fun start(c: Context) { runCatching { c.startForegroundService(Intent(c, InstallService::class.java)) } }
        fun stop(c: Context) { runCatching { c.stopService(Intent(c, InstallService::class.java)) } }
        fun update(c: Context, text: String, frac: Float?) = Notifications.show(c, ID, progress(c, text, frac))
    }
}

/** Keeps the process alive and shows progress while a sample pack is generated (stage 3). */
class PackService : Service() {
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val total = intent?.getIntExtra(EXTRA_TOTAL, 0) ?: 0
        val n = notification(this, 0, total, "Генерация пака: 0 из $total…")
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(ID, n)
        return START_NOT_STICKY
    }
    companion object {
        private const val ID = 8
        private const val EXTRA_TOTAL = "total"
        private fun notification(c: Context, done: Int, total: Int, text: String) =
            Notifications.build(c, Notifications.PACK, "fm1-assistant · генерация пака", text)
                .setOngoing(true).setOnlyAlertOnce(true)
                .setProgress(total.coerceAtLeast(1), done.coerceIn(0, total.coerceAtLeast(1)), total <= 0).build()
        fun start(c: Context, total: Int) { runCatching { c.startForegroundService(Intent(c, PackService::class.java).putExtra(EXTRA_TOTAL, total)) } }
        fun stop(c: Context) { runCatching { c.stopService(Intent(c, PackService::class.java)) } }
        fun update(c: Context, done: Int, total: Int, text: String) = Notifications.show(c, ID, notification(c, done, total, text))
        fun finish(c: Context, text: String) {
            runCatching { c.stopService(Intent(c, PackService::class.java)) }
            Notifications.show(c, ID, Notifications.build(c, Notifications.PACK, "fm1-assistant · генерация пака", text).setAutoCancel(true).build())
        }
    }
}

/**
 * Stage 8 (beta.15, experimental): foreground service for an active live-assist session.
 * Notification: «Live-assist: T2 · такт 17 · буфер 2» with STOP (soft STOP + all-notes-off) and
 * ПАНИКА (all-notes-off + soft STOP + the last valid phrase stays on the FM-1).
 * START_NOT_STICKY: after a process kill nothing is restarted; the FM-1 keeps its last phrase.
 */
class AssistService : Service() {
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Live-assist включён"
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: ""
        lastKey = title to text
        val n = notification(this, title, text)
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(ID, n)
        return START_NOT_STICKY
    }
    companion object {
        const val ID = 9
        const val ACTION_STOP = "com.toonvank.crate.action.ASSIST_STOP"
        const val ACTION_PANIC = "com.toonvank.crate.action.ASSIST_PANIC"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_TEXT = "text"
        @Volatile private var running = false
        @Volatile private var lastKey: Pair<String, String>? = null

        private fun action(c: Context, title: String, req: Int, action: String) =
            Notification.Action.Builder(null, title, PendingIntent.getBroadcast(
                c, req, Intent(c, AssistActionReceiver::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )).build()

        private fun notification(c: Context, title: String, text: String) =
            Notifications.build(c, Notifications.ASSIST, title, text)
                .setOngoing(true).setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(action(c, "STOP", 1, ACTION_STOP))
                .addAction(action(c, "ПАНИКА", 2, ACTION_PANIC))
                .build()

        /** Starts the FGS for an active assist session (never called when the assist is off). */
        fun show(c: Context, title: String, text: String) {
            val key = title to text
            if (running && lastKey == key) return
            lastKey = key
            if (!running) {
                running = true
                runCatching { c.startForegroundService(Intent(c, AssistService::class.java).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_TEXT, text)) }
            } else {
                Notifications.show(c, ID, notification(c, title, text))
            }
        }

        /** Stops the FGS and removes its notification; safe to call when it was never started. */
        fun stop(c: Context) {
            if (!running && lastKey == null) return
            running = false
            lastKey = null
            runCatching { c.stopService(Intent(c, AssistService::class.java)) }
            runCatching { c.getSystemService(NotificationManager::class.java).cancel(ID) }
        }
    }
}

/** Callbacks into the live [AssistantManager] registered while it is alive (same process as the FGS). */
object AssistRuntime {
    @Volatile var onStop: (() -> Unit)? = null
    @Volatile var onPanic: (() -> Unit)? = null
}

/** Notification action handler: STOP (soft STOP + all notes off) and ПАНИКА. */
class AssistActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AssistService.ACTION_STOP -> {
                val cb = AssistRuntime.onStop
                if (cb != null) cb() else AssistService.stop(context)
            }
            AssistService.ACTION_PANIC -> AssistRuntime.onPanic?.invoke()
        }
    }
}

/** Once a day (the hub's limit for apps): read the list, update preloaded queued firmwares and say what is new. */
class DailyWorker(private val c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!c.prefs().getBoolean("alerts", true)) return@withContext Result.success()
        val prefs = c.prefs()
        val sources = configuredSources(prefs)
        val catalog = runCatching { runBlocking { MultiCatalogRepository(c.filesDir).load(sources) } }.getOrNull() ?: return@withContext Result.retry()
        val store = PackageStore(File(c.filesDir, "packages"))
        val libStore = LibraryStore(File(c.filesDir, "library.json"))
        val before = libStore.load()

        // Download the new files first; only then touch the library, so being offline never breaks a queue.
        val autoDone = ArrayList<FirmwareUpdate>()
        for (u in before.updates(catalog)) {
            if (UpdateReason.QUEUE !in u.reasons || u.currentId == u.entry.id) continue
            val oldSha = u.currentSha ?: continue
            val newSha = u.entry.sha256 ?: continue
            val src = u.entry.packageSource ?: continue
            if (newSha == oldSha || !store.has(oldSha)) continue      // only already preloaded queue items
            if (!store.has(newSha) && runCatching { store.download(src, newSha, u.entry.size) }.isFailure) continue
            if (store.has(newSha)) autoDone += u
        }
        val lib = if (autoDone.isEmpty()) before else {
            // Reload right before changing: the app may have edited the library while files downloaded.
            val fresh = libStore.load()
            val next = fresh.applyQueueUpdates(autoDone, System.currentTimeMillis())
            if (next != fresh) {
                libStore.save(next)
                val keep = next.referencedShas(catalog) + STOCK_SHA +
                    setOfNotNull(InstallJournal(File(c.filesDir, "install.json")).pending()?.sha256)
                for (u in autoDone) u.currentSha?.takeIf { it !in keep }?.let { store.delete(it) }
            }
            next
        }

        val told = prefs.getStringSet("told", emptySet())?.toSet() ?: emptySet()
        val autoNews = autoDone.filter { it.entry.sha256 !in told }
        val autoShas = autoNews.mapNotNull { it.entry.sha256 }.toSet()
        val news = lib.updates(catalog).filter { it.entry.sha256 !in told && it.entry.sha256 !in autoShas }
        val all = autoNews + news
        if (all.isNotEmpty()) {
            val title = when {
                autoNews.isNotEmpty() && news.isEmpty() ->
                    if (autoNews.size == 1) "Library: ${autoNews[0].entry.name} ${autoNews[0].entry.version ?: ""} downloaded".trim()
                    else "${autoNews.size} firmwares in your library updated"
                all.size == 1 -> "${all[0].entry.name} ${all[0].entry.version ?: ""} is out".trim()
                else -> "${all.size} of your firmwares have a new version"
            }
            val text = all.joinToString(", ") { u ->
                if (u in autoNews) "${u.entry.name} ${u.from ?: "?"} → ${u.entry.version ?: ""}".trim()
                else "${u.entry.name} ${u.entry.version ?: ""}".trim()
            }
            Notifications.show(c, 20, Notifications.build(c, Notifications.UPDATES, title, text).build())
            prefs.edit().putStringSet("told", told + all.mapNotNull { it.entry.sha256 }).apply()
        }
        Result.success()
    }
    companion object {
        fun schedule(c: Context) = WorkManager.getInstance(c).enqueueUniquePeriodicWork("daily", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<DailyWorker>(1, TimeUnit.DAYS).setInitialDelay(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
    }
}
