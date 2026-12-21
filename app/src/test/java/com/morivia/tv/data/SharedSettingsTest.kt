package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedSettingsTest {
    @Test
    fun lastLinksNeverGoToTheAccount() {
        val values = mapOf<String, Any?>(
            "last_links" to "{\"tt1\":{\"url\":\"https://example.invalid/stream\"}}",
            "large_text" to true,
        )
        val out = encodeSettings(values)
        assertFalse(out.has("last_links"))
        assertFalse(out.toString().contains("last_links"))
        assertFalse(out.toString().contains("example.invalid"))
        assertTrue(out.has("large_text"))
    }

    @Test
    fun keysOfIntegrationsStayOutOfTheSettingsRow() {
        val out = encodeSettings(mapOf("introdb_key" to "x", "anime_skip_id" to "y"))
        assertFalse(out.has("introdb_key"))
        assertFalse(out.has("anime_skip_id"))
    }

    @Test
    fun posterAddressSoundDelaysAndReleaseGroupsGoToTheAccount() {
        val out = encodeSettings(
            mapOf(
                "poster_pattern" to "https://posters.invalid/{imdb}.jpg",
                "audio_delay" to 120,
                "audio_delay_hdmi" to -80,
                "binge_tt1" to "addon\ngroup",
                BINGE_ORDER to "tt1",
            ),
        )
        listOf("poster_pattern", "audio_delay", "audio_delay_hdmi", "binge_tt1", BINGE_ORDER).forEach { assertTrue(it, out.has(it)) }
    }

    @Test
    fun onlyTheNewestReleaseGroupsGo() {
        val values = HashMap<String, Any?>()
        (1..250).forEach { values["binge_t$it"] = "a\ng" }
        values[BINGE_ORDER] = (1..250).joinToString("\n") { "t$it" }
        val out = encodeSettings(values)
        val sent = out.keys().asSequence().filter { it.startsWith("binge_") }.toSet()
        assertEquals(BINGE_MAX, sent.size)
        assertTrue("binge_t250" in sent)
        assertTrue("binge_t51" in sent)
        assertFalse("binge_t50" in sent)
    }

    @Test
    fun releaseGroupsWithoutAnOrderAreCappedToo() {
        val keys = (1..300).map { "binge_t$it" }
        assertEquals(BINGE_MAX, cappedBinge(keys, emptyList()).size)
    }

    @Test
    fun theOrderKeepsTheNewestAndDropsTheOldest() {
        val (next, dropped) = bingeOrderAfter(listOf("a", "b", "c"), "d", max = 3)
        assertEquals(listOf("b", "c", "d"), next)
        assertEquals(listOf("a"), dropped)
        val (again, none) = bingeOrderAfter(listOf("a", "b", "c"), "a", max = 3)
        assertEquals(listOf("b", "c", "a"), again)
        assertTrue(none.isEmpty())
    }

    @Test
    fun recentSearchesAreCappedAtTwenty() {
        val recent = (1..30).joinToString("\n") { "q$it" }
        val kept = cappedSearches(recent).split('\n')
        assertEquals(SEARCH_MAX, kept.size)
        assertEquals("q1", kept.first())
        assertEquals("", cappedSearches("\n \n"))
    }

    @Test
    fun aSignOutAndSignInBringsEverythingBack() {
        val before = mapOf<String, Any?>(
            "poster_pattern" to "https://posters.invalid/{imdb}.jpg",
            "audio_delay" to 120,
            "audio_delay_hdmi" to -80,
            "delay_per_output" to true,
            "binge_tt1" to "addon\ngroup",
            BINGE_ORDER to "tt1",
            "large_text" to false,
            "volume_boost" to 3,
            "hidden_catalogs" to setOf("a", "b"),
            "last_links" to "{\"v\":{\"url\":\"https://example.invalid/x\"}}",
            "introdb_key" to "fake",
        )
        val searches = mapOf(1 to "first one\nsecond", 3 to "third profile")
        // Through the account as JSON text, and back onto an empty TV.
        val row = org.json.JSONObject(settingsRow(before, searches).toString())
        val after = decodeValues(row, ::sharedSetting)
        assertEquals(before.filterKeys(::sharedSetting), after)
        assertEquals(searches, searchesIn(row))
        assertFalse(row.toString().contains("example.invalid"))
        assertFalse(row.toString().contains("fake"))
    }

    @Test
    fun aRowFromBefore369LeavesTheSearchesAlone() {
        val old = org.json.JSONObject().put("large_text", org.json.JSONObject().put("t", "b").put("v", true))
        assertEquals(null, searchesIn(old))
        // A new row without any searches empties them.
        assertEquals(emptyMap<Int, String>(), searchesIn(settingsRow(mapOf("large_text" to true), emptyMap())))
    }

    @Test
    fun theRowsOwnPartsAreNeverSettings() {
        listOf(SEARCH_KEY, PROFILE_SECTIONS, FORMAT_KEY, "last_links").forEach { assertFalse(it, sharedSetting(it)) }
        assertTrue(sharedSince369("binge_tt9"))
        assertTrue(sharedSince369("audio_delay_x"))
        assertFalse(sharedSince369("large_text"))
    }
}
