package com.toonvank.crate

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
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
    const val INSTALL = "install"; const val UPDATES = "updates"; const val PACK = "pack"
    fun channels(c: Context) = c.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
        NotificationChannel(INSTALL, "fm1-assistant: installing firmware", NotificationManager.IMPORTANCE_LOW),
        NotificationChannel(PACK, "fm1-assistant: sample pack generation", NotificationManager.IMPORTANCE_LOW),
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
