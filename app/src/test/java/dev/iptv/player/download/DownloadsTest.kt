package dev.iptv.player.download

import dev.iptv.player.data.ContentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadsTest {
    @Test
    fun contentRangeTotal() {
        assertEquals(1000L, VodDownloader.contentRangeTotal("bytes 100-999/1000"))
        assertNull(VodDownloader.contentRangeTotal("bytes 100-999/*"))
        assertNull(VodDownloader.contentRangeTotal(null))
    }

    @Test
    fun headersRoundTrip() {
        val d = Download(
            id = "p|MOVIE|1", playlistId = "p", streamId = "1", type = "SERIES", title = "Show S01E02", logo = null,
            url = "http://x/1.mkv", headers = "User-Agent: Foo/1.0\nReferer: http://a:8080/b",
            seriesId = "9", season = 1, episode = 2,
        )
        assertEquals(mapOf("User-Agent" to "Foo/1.0", "Referer" to "http://a:8080/b"), Downloads.headersOf(d))
        val s = Downloads.streamOf(d)
        assertEquals(ContentType.SERIES, s.type)
        assertEquals("9", s.seriesId)
        assertEquals(2, s.episode)
    }

    @Test
    fun idMatchesFavoriteKeyFormat() {
        assertEquals("p|MOVIE|42", Downloads.idOf("p", ContentType.MOVIE, "42"))
    }
}
