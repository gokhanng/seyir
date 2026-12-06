package dev.iptv.player.download

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

enum class DownloadError { HLS_UNSUPPORTED, HTTP, NO_SPACE, EMPTY }

class DownloadException(val reason: DownloadError, val httpCode: Int = 0) : IOException(reason.name)

/**
 * Downloads one progressive VOD file (Xtream movies / episodes are plain mp4 / mkv URLs) into [out], resuming from the
 * bytes already on disk with an HTTP Range request. Blocking: call [run] on an IO thread and [stop] from any other.
 * HLS playlists are rejected: offline HLS would need a segment downloader and a local playlist.
 */
class VodDownloader(
    private val client: OkHttpClient,
    private val url: String,
    private val headers: Map<String, String>,
    private val out: File,
    /** Bytes that must stay free on the disk after the file is complete. */
    private val reserveBytes: Long,
    private val freeBytes: () -> Long,
    private val onProgress: (bytes: Long, total: Long) -> Unit,
) {
    @Volatile private var stopped = false
    @Volatile private var call: Call? = null

    val isStopped get() = stopped

    fun stop() {
        stopped = true
        call?.cancel()
    }

    /** Returns true when the file is complete, false when [stop] interrupted it (the partial file is kept). */
    fun run(): Boolean {
        var failures = 0
        while (!stopped) {
            try {
                if (attempt()) return true
            } catch (e: DownloadException) {
                throw e
            } catch (e: IOException) {
                if (stopped) return false
                if (++failures > MAX_FAILURES) throw e
                sleep(2_000L * failures)
            }
        }
        return false
    }

    /** One connection: true when the whole file is on disk. */
    private fun attempt(): Boolean {
        val have = if (out.exists()) out.length() else 0L
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) -> builder.header(k, v) }
        if (have > 0) builder.header("Range", "bytes=$have-")
        val c = client.newCall(builder.build())
        call = c
        if (stopped) c.cancel()
        c.execute().use { response ->
            if (response.code == 416 && have > 0) return true // already complete
            if (!response.isSuccessful) throw DownloadException(DownloadError.HTTP, response.code)
            val body = response.body ?: throw DownloadException(DownloadError.EMPTY)
            val type = response.header("Content-Type").orEmpty().lowercase()
            if ("mpegurl" in type) throw DownloadException(DownloadError.HLS_UNSUPPORTED)
            val append = response.code == 206 && have > 0
            val start = if (append) have else 0L
            val length = body.contentLength()
            val total = when {
                append -> contentRangeTotal(response.header("Content-Range")) ?: (if (length > 0) have + length else 0L)
                else -> length.coerceAtLeast(0L)
            }
            if (total > 0 && total - start > freeBytes() - reserveBytes) throw DownloadException(DownloadError.NO_SPACE)
            val source = body.source()
            var written = start
            onProgress(written, total)
            FileOutputStream(out, append).use { os ->
                val buffer = ByteArray(64 * 1024)
                var first = !append
                var lastReport = 0L
                while (!stopped) {
                    val n = source.read(buffer)
                    if (n < 0) break
                    if (first) {
                        first = false
                        // Some panels serve an HLS playlist with a generic content type.
                        if (String(buffer, 0, minOf(n, 7), Charsets.US_ASCII) == "#EXTM3U") throw DownloadException(DownloadError.HLS_UNSUPPORTED)
                    }
                    os.write(buffer, 0, n)
                    written += n
                    val now = System.currentTimeMillis()
                    if (now - lastReport > 1_000) {
                        lastReport = now
                        onProgress(written, total)
                        if (freeBytes() < reserveBytes) throw DownloadException(DownloadError.NO_SPACE)
                    }
                }
            }
            onProgress(written, total)
            if (stopped) return false
            if (written <= 0) throw DownloadException(DownloadError.EMPTY)
            // A dropped connection ends the body early: reconnect and continue from where it stopped.
            if (total > 0 && written < total) throw IOException("connection closed at $written of $total")
            return true
        }
    }

    private fun sleep(ms: Long) {
        val until = System.currentTimeMillis() + ms
        while (!stopped && System.currentTimeMillis() < until) Thread.sleep(200)
    }

    companion object {
        private const val MAX_FAILURES = 6

        /** "bytes 100-199/1000" -> 1000. */
        fun contentRangeTotal(header: String?): Long? =
            header?.substringAfterLast('/', "")?.trim()?.toLongOrNull()?.takeIf { it > 0 }
    }
}
