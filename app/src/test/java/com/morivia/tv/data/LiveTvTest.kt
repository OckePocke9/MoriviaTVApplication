package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveTvTest {
    @Test
    fun playlistGuideIsReadFromTheHeader() {
        assertEquals("http://a/guide.xml", LiveTvStore.playlistGuide("#EXTM3U url-tvg=\"http://a/guide.xml\"\n#EXTINF:-1,One\nhttp://a/1"))
        assertEquals("https://b/epg.xml.gz", LiveTvStore.playlistGuide("\n#EXTM3U x-tvg-url=\"https://b/epg.xml.gz, https://c/2.xml\""))
        assertNull(LiveTvStore.playlistGuide("#EXTM3U\n#EXTINF:-1,One\nhttp://a/1"))
        assertNull(LiveTvStore.playlistGuide("#EXTINF:-1 url-tvg=\"http://a/g.xml\",One"))
    }
}
