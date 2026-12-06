package dev.iptv.player.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import dev.iptv.player.R

/**
 * "Listen in the background": while the player is open and this is on, leaving the app or turning the screen off keeps
 * the sound playing. A mediaPlayback foreground service keeps the process alive and shows a media notification
 * (lock screen controls); the player itself stays owned by the player screen.
 */
object BackgroundAudio {
    @Volatile var player: Player? = null
        internal set
    @Volatile var session: MediaSession? = null
        internal set
    @Volatile var title: String = ""

    fun attach(player: Player, session: MediaSession?) {
        this.player = player
        this.session = session
    }

    fun detach(context: Context, player: Player) {
        if (this.player !== player) return
        stop(context)
        this.player = null
        this.session = null
    }

    /** Called while the activity is still visible (ON_PAUSE): Android only allows starting it from the foreground. */
    fun start(context: Context) {
        runCatching {
            ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java).setAction(PlaybackService.ACTION_SHOW))
        }
    }

    fun stop(context: Context) {
        if (PlaybackService.running) runCatching { context.startService(Intent(context, PlaybackService::class.java).setAction(PlaybackService.ACTION_HIDE)) }
    }
}

class PlaybackService : Service() {
    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = update()
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = update()
    }
    private var listening: Player? = null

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
        val player = BackgroundAudio.player
        when (intent?.action) {
            ACTION_TOGGLE -> player?.let { if (it.playWhenReady) it.pause() else it.play() }
            ACTION_CLOSE -> { player?.pause(); finish(); return START_NOT_STICKY }
            ACTION_HIDE -> { finish(); return START_NOT_STICKY }
        }
        if (player == null) {
            finish()
            return START_NOT_STICKY
        }
        if (listening !== player) {
            listening?.removeListener(listener)
            player.addListener(listener)
            listening = player
        }
        update()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        listening?.removeListener(listener)
        listening = null
        super.onDestroy()
    }

    private fun finish() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun action(action: String, code: Int) = PendingIntent.getService(
        this, code, Intent(this, PlaybackService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    @OptIn(UnstableApi::class)
    private fun notification(): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)
                ?.createNotificationChannel(NotificationChannel(CHANNEL_ID, getString(R.string.bg_channel_name), NotificationManager.IMPORTANCE_LOW))
        }
        val playing = BackgroundAudio.player?.playWhenReady == true
        val open = PendingIntent.getActivity(
            this, 2, Intent(this, dev.iptv.player.MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(BackgroundAudio.title.ifEmpty { getString(R.string.app_name) })
            .setContentText(getString(R.string.bg_listening))
            .setContentIntent(open)
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                getString(if (playing) R.string.bg_pause else R.string.bg_play),
                action(ACTION_TOGGLE, 1),
            )
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.bg_close), action(ACTION_CLOSE, 2))
        BackgroundAudio.session?.let { session ->
            builder.setStyle(MediaStyleNotificationHelper.MediaStyle(session).setShowActionsInCompactView(0, 1))
        }
        return builder.build()
    }

    private fun enterForeground(): Boolean = try {
        val n = notification()
        if (Build.VERSION.SDK_INT >= 29) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
        true
    } catch (_: Exception) {
        false
    }

    private fun update() {
        runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification()) }
    }

    companion object {
        const val ACTION_SHOW = "dev.iptv.player.BG_SHOW"
        const val ACTION_HIDE = "dev.iptv.player.BG_HIDE"
        const val ACTION_TOGGLE = "dev.iptv.player.BG_TOGGLE"
        const val ACTION_CLOSE = "dev.iptv.player.BG_CLOSE"
        private const val CHANNEL_ID = "playback"
        private const val NOTIFICATION_ID = 4301

        @Volatile var running = false
            private set
    }
}
