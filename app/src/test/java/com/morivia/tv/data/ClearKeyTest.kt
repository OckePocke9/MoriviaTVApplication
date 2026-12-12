package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClearKeyTest {
    @Test
    fun readsKeyPairs() {
        val key = ClearKey.parse("0123456789abcdef0123456789abcdef:fedcba9876543210fedcba9876543210, aa:bb")!!
        assertEquals(2, key.keys.size)
        assertEquals("fedcba9876543210fedcba9876543210", key.keys["0123456789abcdef0123456789abcdef"])
        assertNull(key.licenseUrl)
    }

    @Test
    fun readsLicenseServer() {
        assertEquals("https://license.example/ck", ClearKey.parse("https://license.example/ck")!!.licenseUrl)
    }

    @Test
    fun ignoresNothing() {
        assertNull(ClearKey.parse(""))
        assertNull(ClearKey.parse("no keys here"))
    }

    @Test
    fun playlistLinesGiveTheChannelItsKeys() {
        val text = """
            #EXTM3U
            #EXTINF:-1 tvg-id="one" group-title="News",Locked
            #KODIPROP:inputstream.adaptive.license_type=clearkey
            #KODIPROP:inputstream.adaptive.license_key=0123456789abcdef0123456789abcdef:fedcba9876543210fedcba9876543210
            https://example.test/one.mpd
            #EXTINF:-1 tvg-id="two",Open
            https://example.test/two.m3u8
            #EXTINF:-1 tvg-id="three",Widevine
            #KODIPROP:inputstream.adaptive.license_type=com.widevine.alpha
            #KODIPROP:inputstream.adaptive.license_key=https://license.example/wv
            https://example.test/three.mpd
        """.trimIndent()
        val channels = LiveTvStore.parseM3u("s", text)
        assertEquals(3, channels.size)
        assertEquals(1, channels[0].clearKey!!.keys.size)
        assertNull(channels[1].clearKey)
        assertNull(channels[2].clearKey)
    }
}
