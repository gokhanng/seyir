package dev.iptv.player.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File

/** Last fetched details of each opened series, kept on disk so the series page opens without a connection. */
object SeriesDiskCache {
    private const val MAX_FILES = 300
    private val json = Json { ignoreUnknownKeys = true }

    private fun dir(context: Context) = File(context.filesDir, "series-cache").apply { mkdirs() }

    private fun file(context: Context, playlistId: String, seriesId: String): File {
        val name = "$playlistId|$seriesId".hashCode().toUInt().toString(16) + "_" + seriesId.filter { it.isLetterOrDigit() }.take(24)
        return File(dir(context), "$name.json")
    }

    suspend fun read(context: Context, playlistId: String, seriesId: String): SeriesInfo? = withContext(Dispatchers.IO) {
        runCatching { json.decodeFromString(SeriesInfo.serializer(), file(context, playlistId, seriesId).readText()) }.getOrNull()
    }

    suspend fun write(context: Context, playlistId: String, seriesId: String, info: SeriesInfo) = withContext(Dispatchers.IO) {
        runCatching {
            val target = file(context, playlistId, seriesId)
            val tmp = File(target.path + ".tmp")
            tmp.writeText(json.encodeToString(SeriesInfo.serializer(), info))
            tmp.renameTo(target)
            val files = dir(context).listFiles().orEmpty()
            if (files.size > MAX_FILES) files.sortedBy { it.lastModified() }.take(files.size - MAX_FILES).forEach { it.delete() }
        }
        Unit
    }
}
