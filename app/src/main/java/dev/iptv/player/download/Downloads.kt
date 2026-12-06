package dev.iptv.player.download

import android.content.Context
import android.content.Intent
import android.os.Environment
import androidx.core.content.ContextCompat
import dev.iptv.player.data.ContentType
import dev.iptv.player.data.Playlist
import dev.iptv.player.data.Stream
import dev.iptv.player.record.RecordingMath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Offline downloads of movies and series episodes. One file downloads at a time (most providers allow a single
 * connection), and downloading is held back while anything streams: the player, multi-view or the live preview call
 * [hold] / [release].
 */
object Downloads {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val holds = AtomicInteger(0)
    /** Finished downloads: download id -> file path. Read synchronously by the player when it builds a media item. */
    private val local = ConcurrentHashMap<String, String>()
    @Volatile private var loaded = false

    const val RESERVE_BYTES = RecordingMath.RESERVE_BYTES

    fun idOf(playlistId: String, type: ContentType, streamId: String) = "$playlistId|$type|$streamId"
    fun idOf(playlist: Playlist, stream: Stream) = idOf(playlist.id, stream.type, stream.id)

    /** App-specific movies folder: no storage permission needed, removed with the app. */
    fun dir(context: Context): File {
        val external = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)?.let { File(it, "Seyir/Downloads") }
        if (external != null && (external.isDirectory || external.mkdirs())) return external
        return File(context.filesDir, "downloads").apply { mkdirs() }
    }

    val held: Boolean get() = holds.get() > 0

    // region local files

    suspend fun ensureLoaded(context: Context) {
        if (!loaded) refreshCache(context)
    }

    suspend fun refreshCache(context: Context) {
        val done = DownloadDb.get(context).dao().all().filter { it.status == DlStatus.DONE && it.filePath != null }
        local.clear()
        done.forEach { local[it.id] = it.filePath!! }
        loaded = true
    }

    /** The downloaded file for [stream], or null when it is not (fully) downloaded. */
    fun localFile(playlistId: String, stream: Stream): File? =
        local[idOf(playlistId, stream.type, stream.id)]?.let(::File)?.takeIf { it.isFile && it.length() > 0 }

    // endregion

    // region queue

    /** Adds [streams] to the queue (already queued / finished ones are left alone, failed ones are retried). */
    suspend fun enqueue(context: Context, playlist: Playlist, streams: List<Stream>, seriesName: String? = null) {
        val dao = DownloadDb.get(context).dao()
        val now = System.currentTimeMillis()
        streams.filter { it.url.isNotBlank() && it.type != ContentType.LIVE }.forEachIndexed { i, s ->
            val id = idOf(playlist, s)
            val existing = dao.get(id)
            when (existing?.status) {
                null -> dao.put(
                    Download(
                        id = id,
                        playlistId = playlist.id,
                        streamId = s.id,
                        type = s.type.name,
                        title = s.name,
                        logo = s.logo,
                        url = s.url,
                        headers = s.headers.entries.joinToString("\n") { "${it.key}: ${it.value}" },
                        seriesId = s.seriesId,
                        seriesName = seriesName,
                        season = s.season,
                        episode = s.episode,
                        // Keeps the season order: the queue runs oldest first.
                        createdAt = now + i,
                    ),
                )
                DlStatus.FAILED, DlStatus.PAUSED -> dao.setStatus(id, DlStatus.QUEUED)
                else -> Unit
            }
        }
        kick(context)
    }

    suspend fun delete(context: Context, d: Download) {
        val dao = DownloadDb.get(context).dao()
        if (d.status == DlStatus.RUNNING) send(context, DownloadService.ACTION_CANCEL, d.id)
        dao.delete(d.id)
        d.filePath?.let { path ->
            File(path).delete()
            File("$path.part").delete()
            if (path.endsWith(".part")) File(path.removeSuffix(".part")).delete()
        }
        local.remove(d.id)
    }

    suspend fun pause(context: Context, d: Download) {
        DownloadDb.get(context).dao().setStatus(d.id, DlStatus.PAUSED)
        if (d.status == DlStatus.RUNNING) send(context, DownloadService.ACTION_CANCEL, d.id)
    }

    suspend fun retry(context: Context, d: Download) {
        DownloadDb.get(context).dao().setStatus(d.id, DlStatus.QUEUED)
        kick(context)
    }

    suspend fun resumeAll(context: Context) {
        DownloadDb.get(context).dao().resumeAll()
        kick(context)
    }

    // endregion

    // region streaming gate

    /** Something started streaming: stop the running transfer so it does not take the provider's only connection. */
    fun hold(context: Context) {
        if (holds.incrementAndGet() == 1 && DownloadService.running) send(context, DownloadService.ACTION_HOLD, null)
    }

    fun release(context: Context) {
        if (holds.decrementAndGet() <= 0) {
            holds.set(0)
            kick(context)
        }
    }

    // endregion

    /** Starts the service when something waits in the queue and nothing streams. */
    fun kick(context: Context) {
        val app = context.applicationContext
        scope.launch {
            if (held) return@launch
            if (DownloadDb.get(app).dao().nextQueued() == null) return@launch
            send(app, DownloadService.ACTION_RUN, null)
        }
    }

    private fun send(context: Context, action: String, id: String?) {
        val intent = Intent(context, DownloadService::class.java).setAction(action)
        if (id != null) intent.putExtra(DownloadService.EXTRA_ID, id)
        runCatching {
            if (action == DownloadService.ACTION_RUN) ContextCompat.startForegroundService(context, intent)
            else if (DownloadService.running) context.startService(intent)
        }
    }

    fun headersOf(d: Download): Map<String, String> = d.headers.lines()
        .mapNotNull { line -> line.indexOf(':').takeIf { it > 0 }?.let { line.substring(0, it).trim() to line.substring(it + 1).trim() } }
        .toMap()

    /** Queue entry for the player built from a finished download (works offline, no catalog lookup). */
    fun streamOf(d: Download): Stream = Stream(
        id = d.streamId,
        name = d.title,
        logo = d.logo,
        url = d.url,
        categoryId = "",
        type = runCatching { ContentType.valueOf(d.type) }.getOrDefault(ContentType.MOVIE),
        seriesId = d.seriesId,
        headers = headersOf(d),
        season = d.season,
        episode = d.episode,
    )
}
