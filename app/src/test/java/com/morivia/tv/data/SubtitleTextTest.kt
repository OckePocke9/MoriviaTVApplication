package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleTextTest {
    @Test
    fun utf8IsLeftAlone() {
        assertNull(SubtitleText.decode("1\n00:00:01,000 --> 00:00:02,000\nŻółć\n".toByteArray(Charsets.UTF_8), "pl"))
    }

    @Test
    fun polishCodePageBecomesReadable() {
        val bytes = "Zażółć gęślą jaźń".toByteArray(charset("windows-1250"))
        assertEquals("Zażółć gęślą jaźń", SubtitleText.decode(bytes, "pol"))
    }

    @Test
    fun russianCodePageBecomesReadable() {
        val bytes = "Привет, мир".toByteArray(charset("windows-1251"))
        assertEquals("Привет, мир", SubtitleText.decode(bytes, "ru"))
    }

    @Test
    fun utf16WithMarkIsLeftAlone() {
        assertNull(SubtitleText.decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x41, 0x00), "en"))
    }

    @Test
    fun westernIsTheFallback() {
        assertEquals("windows-1252", SubtitleText.codePage("sv"))
        assertTrue(SubtitleText.decode("Hörde du?".toByteArray(charset("windows-1252")), "swe") == "Hörde du?")
    }
}
