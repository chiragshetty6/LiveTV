package com.chiragshety.livetv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CancellationException

class PlaylistTest {
    private fun parse(text: String) = Playlist.parse(text.trimIndent().reader().buffered())

    @Test fun readsUtf8AndQuotedCommasInChannelOrder() {
        val channels = parse("""
            #EXTM3U
            #EXTINF:-1 tvg-name="Local, Live" group-title="News;Local",Live, Bengaluru
            #EXTVLCOPT:http-referrer=https://example.org

            https://example.org/stream.m3u8
            #EXTINF:-1,ಕನ್ನಡ
            https://example.org:443/kan/live.m3u8
        """)
        assertEquals(listOf(
            Channel("Live, Bengaluru", "https://example.org/stream.m3u8", "News · Local"),
            Channel("ಕನ್ನಡ", "https://example.org:443/kan/live.m3u8", "")
        ), channels)
    }

    @Test fun acceptsOnlyHttpsAndExactHlsSuffix() {
        val invalid = listOf(
            "http://example.org/live.m3u8", "https://example.org/file.mp4",
            "https://example.org/file.m3u8?token=1", "https://example.org/file.m3u8#tag",
            "https://example.org/file.m3u8.ts", "https://example.org/?q=.m3u8",
            "https://bad host/live.m3u8", "https://user@example.org/live.m3u8",
            "https:///file.m3u8", "https://example.org:123456/file.m3u8", "file:///live.m3u8"
        )
        assertTrue(parse(invalid.joinToString("\n") { "#EXTINF:-1,Test\n$it" }).isEmpty())
    }

    @Test fun ignoresOrphanedAddressesAndInvalidNames() {
        assertTrue(parse("""
            https://example.org/orphan.m3u8
            #EXTINF:-1,Rejected
            http://example.org/no.m3u8
            https://example.org/unrelated.m3u8
            #EXTINF:-1,
            https://example.org/blank.m3u8
            #EXTINF:-1
            https://example.org/malformed.m3u8
        """).isEmpty())
    }

    @Test fun handlesBomAndWindowsLineEndings() {
        val channels = parse("\uFEFF#EXTINF:-1, Evening TV \r\nhttps://example.org/a.m3u8\r\n")
        assertEquals("Evening TV", channels.single().name)
    }

    @Test(expected = CancellationException::class)
    fun supportsCancellationDuringParsing() {
        Playlist.parse("#EXTM3U".reader().buffered()) { throw CancellationException() }
    }

    @Test fun combinesLinksInOrderAndKeepsRegionalVariants() {
        val guide = Playlist.merge(parse("""
            #EXTINF:-1 tvg-id="Local.us@West",Local West
            https://example.org/us.m3u8
            #EXTINF:-1 tvg-id="Local.in@SD",Local (576p)
            https://example.org/first.m3u8
            #EXTINF:-1 tvg-id="Local.in@HD",Local HD (1080p)
            https://example.org/second.m3u8
            #EXTINF:-1 tvg-country="IN",LOCAL
            https://example.org/third.m3u8
            #EXTINF:-1,Alias
            https://example.org/first.m3u8
            #EXTINF:-1 tvg-id="Local.us@East",Local East
            https://example.org/east.m3u8
        """))
        assertEquals(listOf("Local (576p)", "Local West", "Local East"), guide.map { it.name })
        assertEquals(listOf("first", "second", "third").map { "https://example.org/$it.m3u8" },
            (0..2).map { guide.first().stream(it) })
        assertEquals(null, guide.first().stream(3))
    }

    @Test fun ignoresSharedNetworkDomainsAsChannelIds() {
        val channels = listOf(
            Channel("News Kannada", "https://example.org/ka.m3u8", "News", "news.com", "IN"),
            Channel("News Gujarati", "https://example.org/gu.m3u8", "News", "news.com", "IN")
        )
        assertEquals(channels, Playlist.merge(channels))
    }

    @Test fun keepsDifferentCountriesSeparateAndSurvivesFeedFailure() {
        kotlinx.coroutines.runBlocking {
            val guide = Playlist.download { source, _ ->
                when {
                    "gnaidu05" in source -> throw java.io.IOException()
                    "Free-TV" in source -> listOf(Channel("News", "https://example.org/in.m3u8", "", country = "IN"))
                    else -> listOf(Channel("News", "https://example.org/us.m3u8", "", country = "US"))
                }
            }
            assertEquals(listOf("IN","US"), guide.map { it.country })
        }
    }
}
