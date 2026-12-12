package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguagesTest {
    @Test
    fun aTrackWithoutALanguageIsUnstated() {
        assertTrue(Languages.unstated(null))
        assertTrue(Languages.unstated("  "))
        assertTrue(Languages.unstated("und"))
        assertTrue(Languages.unstated("UNK"))
    }

    @Test
    fun aTrackWithALanguageIsNot() {
        assertFalse(Languages.unstated("ita"))
        assertFalse(Languages.unstated("sv"))
    }

    @Test
    fun twoAndThreeLetterCodesMeanTheSameLanguage() {
        assertTrue(Languages.matches("swe", "sv"))
        assertTrue(Languages.matches("sv", "sv"))
        assertFalse(Languages.matches("ita", "sv"))
        assertFalse(Languages.matches("und", "sv"))
        assertFalse(Languages.matches(null, "sv"))
    }

    @Test
    fun theOlderThreeLetterCodesMeanTheSameLanguageToo() {
        assertTrue(Languages.matches("ger", "de"))
        assertTrue(Languages.matches("fre", "fr"))
        assertTrue(Languages.matches("dut", "nl"))
        assertTrue(Languages.matches("cze", "cs"))
        assertTrue(Languages.matches("chi", "zh"))
        assertTrue(Languages.matches("ger", "deu"))
        assertFalse(Languages.matches("ger", "nl"))
    }

    @Test
    fun tracksAreInTheSameLanguageWhenTheirCodesAgreeOrBothStateNone() {
        assertTrue(Languages.same("eng", "en"))
        assertTrue(Languages.same(null, "und"))
        assertFalse(Languages.same("eng", null))
        assertFalse(Languages.same("eng", "swe"))
    }

    // English text, English pictures, Swedish pictures, English pictures again, one that states no language.
    private val tracks = listOf("eng" to false, "eng" to true, "swe" to true, "eng" to true, null to true)

    @Test
    fun aSubtitleTrackIsFoundAgainByLanguageKindAndNumber() {
        assertEquals(SubtitlePick("eng", picture = true, number = 1), SubtitlePick.of(tracks, 3))
        // The other player names the languages with two letters and may list the tracks otherwise.
        val other = listOf("sv" to true, "en" to true, "en" to false, null to true, "en" to true)
        assertEquals(4, SubtitlePick.of(tracks, 3)?.among(other))
        assertEquals(0, SubtitlePick.of(tracks, 2)?.among(other))
        assertEquals(2, SubtitlePick.of(tracks, 0)?.among(other))
        assertEquals(3, SubtitlePick.of(tracks, 4)?.among(other))
    }

    @Test
    fun aSubtitleTrackTheOtherPlayerLacksIsNotFound() {
        assertNull(SubtitlePick.of(tracks, 2)?.among(listOf("en" to true, "sv" to false)))
        // With fewer tracks alike it, the first of them is taken.
        assertEquals(0, SubtitlePick.of(tracks, 3)?.among(listOf("en" to true)))
        assertNull(SubtitlePick.of(tracks, 9))
    }
}
