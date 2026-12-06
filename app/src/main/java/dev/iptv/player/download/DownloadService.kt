package dev.iptv.player.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dev.iptv.player.App
import dev.iptv.player.R
import dev.iptv.player.data.Setting
import dev.iptv.player.data.localizedContext
import dev.iptv.player.record.RecordingMath
import dev.iptv.player.record.RecordingStorage
import dev.iptv.player.record.StreamRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException

/**
 * Foreground service (type dataSync) that works through the download queue one file at a time and stops when the
 * queue is empty or something starts streaming ([Downloads.hold]).
 */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null
    @Volatile private var current: VodDownloader? = null
    @Volatile private var currentId: String? = null
    @Volatile private var currentTitle = ""
    @Volatile private var bytes = 0L
    @Volatile private var total = 0L
    @Volatile private var languageContext: Context? = null
    @Volatile private var waiting: Int? = null

    private fun message(id: Int, vararg args: Any): String = (languageContext ?: this).getString(id, *args)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!enterForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_RUN -> if (loop?.isActive != true) loop = scope.launch { runQueue() }
            ACTION_HOLD -> current?.stop()
            ACTION_CANCEL -> if (intent.getStringExtra(EXTRA_ID) == currentId) current?.stop()
            ACTION_PAUSE_ALL -> scope.launch {
                DownloadDb.get(this@DownloadService).dao().pauseAll()
                current?.stop()
            }
        }
        if (loop?.isActive != true) finish()
        return START_NOT_STICKY
    }

    // Android 15 limits dataSync services to ~6 h a day: stop cleanly, the queue resumes next time.
    override fun onTimeout(startId: Int, fgsType: Int) {
        current?.stop()
        finish()
    }

    override fun onDestroy() {
        running = false
        current?.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun finish() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private suspend fun runQueue() {
        val dao = DownloadDb.get(this).dao()
        try {
            val repo = (application as App).repository
            languageContext = repo.settings.localizedContext(this)
            val ua = repo.settings.get(Setting.UserAgent).ifBlank { "IPTVPlayer/0.1" }
            val client = StreamRecorder.newClient(ua)
            dao.requeueRunning()
            while (scope.isActive && !Downloads.held) {
                val next = dao.nextQueued() ?: break
                // Wait (notification says why) until a usable connection is there; the user can stop from the notification.
                val wait = waitReason(repo)
                if (wait != null) {
                    if (waiting != wait) {
                        waiting = wait
                        updateNotification()
                    }
                    delay(5_000)
                    continue
                }
                if (waiting != null) waiting = null
                download(dao, client, next, repo)
            }
        } finally {
            current = null
            currentId = null
            dao.requeueRunning()
            finish()
        }
    }

    /** Why downloading cannot start now (string id), or null when it can. */
    private suspend fun waitReason(repo: dev.iptv.player.data.Repository): Int? {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return null
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return R.string.dl_waiting_network
        if (cm.isActiveNetworkMetered && repo.settings.get(Setting.DownloadWifiOnly)) return R.string.dl_waiting_wifi
        return null
    }

    private suspend fun download(dao: DownloadDao, client: okhttp3.OkHttpClient, d: Download, repo: dev.iptv.player.data.Repository) {
        val dir = Downloads.dir(this)
        val part = d.filePath?.takeIf { it.endsWith(".part") }?.let(::File) ?: newPartFile(dir, d)
        dao.put(d.copy(status = DlStatus.RUNNING, filePath = part.path, error = null))
        currentId = d.id
        currentTitle = d.title
        bytes = d.bytes
        total = d.totalBytes
        updateNotification()
        val downloader = VodDownloader(
            client, d.url, Downloads.headersOf(d), part, Downloads.RESERVE_BYTES,
            freeBytes = { RecordingStorage.freeBytes(dir) },
            onProgress = { b, t -> bytes = b; total = t },
        )
        current = downloader
        if (Downloads.held) downloader.stop()
        val reporter = scope.launch {
            while (isActive) {
                delay(2_000)
                dao.setProgress(d.id, bytes, total)
                updateNotification()
                // Left Wi-Fi (or lost the connection): stop here, the item goes back to the queue and waits.
                if (waitReason(repo) != null) downloader.stop()
            }
        }
        val result = runCatching { downloader.run() }
        reporter.cancel()
        current = null
        currentId = null

        val row = dao.get(d.id)
        if (row == null) {
            // Deleted while downloading.
            part.delete()
            return
        }
        result.fold(
            onSuccess = { complete ->
                if (complete) {
                    val final = File(part.path.removeSuffix(".part"))
                    val file = if (part.renameTo(final)) final else part
                    dao.put(row.copy(status = DlStatus.DONE, filePath = file.path, bytes = file.length(), totalBytes = file.length(), error = null))
                    Downloads.refreshCache(this)
                } else {
                    dao.setProgress(d.id, part.length(), total)
                    // Stopped: by a stream (back to the queue) or by the user (stays paused).
                    if (row.status == DlStatus.RUNNING) dao.setStatus(d.id, DlStatus.QUEUED)
                }
            },
            onFailure = { e ->
                dao.setProgress(d.id, part.length(), total)
                dao.setStatus(d.id, DlStatus.FAILED, failureMessage(e))
                if (e is DownloadException && e.reason == DownloadError.HLS_UNSUPPORTED) part.delete()
            },
        )
    }

    private fun newPartFile(dir: File, d: Download): File {
        val ext = d.url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "")
            .lowercase().takeIf { it in setOf("mp4", "mkv", "avi", "mov", "m4v", "ts", "webm") } ?: "mp4"
        val base = RecordingMath.slug(d.title, 60).ifBlank { "video" }
        var n = 1
        while (true) {
            val name = if (n == 1) base else "${base}_$n"
            if (!File(dir, "$name.$ext").exists() && !File(dir, "$name.$ext.part").exists()) return File(dir, "$name.$ext.part")
            n++
        }
    }

    private fun failureMessage(e: Throwable): String = when (e) {
        is DownloadException -> when (e.reason) {
            DownloadError.HLS_UNSUPPORTED -> message(R.string.dl_error_hls)
            DownloadError.HTTP -> message(R.string.dl_error_http, e.httpCode)
            DownloadError.NO_SPACE -> message(R.string.dl_error_space)
            DownloadError.EMPTY -> message(R.string.dl_error_empty)
        }
        is IOException -> message(R.string.dl_error_network)
        else -> message(R.string.dl_error_failed)
    }

    // region notification

    private fun notification(): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)
                ?.createNotificationChannel(NotificationChannel(CHANNEL_ID, message(R.string.dl_channel_name), NotificationManager.IMPORTANCE_LOW))
        }
        val pause = PendingIntent.getService(
            this, 1, Intent(this, DownloadService::class.java).setAction(ACTION_PAUSE_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, dev.iptv.player.MainActivity::class.java)
                .putExtra("section", "DOWNLOADS")
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val t = total
        val b = bytes
        val percent = if (t > 0) (b * 100 / t).toInt().coerceIn(0, 100) else -1
        val text = if (t > 0) "${RecordingMath.formatBytes(b)} / ${RecordingMath.formatBytes(t)}" else RecordingMath.formatBytes(b)
        val waitingFor = waiting
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(if (waitingFor != null) message(R.string.dl_notification_title) else currentTitle.ifEmpty { message(R.string.dl_notification_title) })
            .setContentText(if (waitingFor != null) message(waitingFor) else text)
            .apply { if (waitingFor == null) setProgress(100, percent.coerceAtLeast(0), percent < 0) }
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, message(R.string.dl_pause_all), pause)
            .build()
    }

    private fun enterForeground(): Boolean = try {
        val n = notification()
        if (Build.VERSION.SDK_INT >= 29) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
        true
    } catch (_: Exception) {
        false
    }

    private fun updateNotification() {
        runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification()) }
    }

    // endregion

    companion object {
        const val ACTION_RUN = "dev.iptv.player.DL_RUN"
        const val ACTION_HOLD = "dev.iptv.player.DL_HOLD"
        const val ACTION_CANCEL = "dev.iptv.player.DL_CANCEL"
        const val ACTION_PAUSE_ALL = "dev.iptv.player.DL_PAUSE_ALL"
        const val EXTRA_ID = "dl_id"
        private const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 4201

        @Volatile var running = false
            private set
    }
}
