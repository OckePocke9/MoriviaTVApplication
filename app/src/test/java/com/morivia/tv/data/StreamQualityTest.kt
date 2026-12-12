package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamQualityTest {
    private fun quality(name: String, description: String) =
        Stream("Torrentio", name, description, null, null, null, null, emptyMap(), null).quality

    @Test
    fun statedLinesWinOverUhd() {
        assertEquals("1080p", quality("[TB+] Torrentio 1080p HDR", "The Odyssey (2026) UHD-BDRip 1080p HDR AV1"))
    }

    @Test
    fun uhdAloneIsFourK() {
        assertEquals("4K", quality("Torrentio", "Movie UHD BluRay HDR"))
        assertEquals("4K", quality("Torrentio 4k", "Movie.2026.2160p.x265"))
    }

    @Test
    fun plainResolutions() {
        assertEquals("720p", quality("Torrentio", "Movie.720p.WEB"))
        assertEquals("480p", quality("Torrentio", "Movie.480p.DVD"))
    }
}
