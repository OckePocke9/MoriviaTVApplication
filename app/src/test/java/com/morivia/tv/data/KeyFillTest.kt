package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Copy API keys fills in only what the target profile is missing (391). */
class KeyFillTest {
    @Test
    fun aKeyTheTargetHasStays() {
        val fill = KeyFill.tmdb(mapOf("key" to "from", "language" to "sv"), mapOf("key" to "mine"))
        assertEquals(0, fill.filled)
        assertTrue(fill.put.isEmpty())
    }

    @Test
    fun aMissingKeyComesWithItsSettingsButNeverOverTheTargets() {
        val fill = KeyFill.tmdb(mapOf("key" to "from", "language" to "sv", "enriching" to false), mapOf("language" to "fi"))
        assertEquals(1, fill.filled)
        assertEquals(mapOf("key" to "from", "enriching" to false), fill.put)
    }

    @Test
    fun aBlankKeyCountsAsNone() {
        val fill = KeyFill.tmdb(mapOf("key" to "from"), mapOf("key" to " "))
        assertEquals(1, fill.filled)
        assertEquals(mapOf("key" to "from"), fill.put)
        assertEquals(0, KeyFill.tmdb(mapOf("key" to " "), emptyMap<String, Any>()).filled)
    }

    @Test
    fun debridFillsEachServiceOnItsOwn() {
        val source = mapOf(
            "torbox_token" to "t1", "torbox_name" to "A",
            "alldebrid_token" to "a1", "alldebrid_name" to "B",
            "resolve" to false,
        )
        val target = mapOf("torbox_token" to "mine", "torbox_name" to "Me", "resolve" to true)
        val fill = KeyFill.debrid(source, target)
        assertEquals(1, fill.filled)
        assertEquals(mapOf("alldebrid_token" to "a1", "alldebrid_name" to "B"), fill.put)
    }

    @Test
    fun aDebridCodeSignInIsNeverCopied() {
        val source = mapOf("realdebrid_token" to "r", "realdebrid_refresh" to "x", "realdebrid_client" to "c")
        val fill = KeyFill.debrid(source, emptyMap<String, Any>())
        assertEquals(0, fill.filled)
        assertTrue(fill.put.isEmpty())
    }

    @Test
    fun theFirstProfilesCodeSignInIsUsedOnlyByATargetWithNoDebridOfItsOwn() {
        assertTrue(KeyFill.takesFirstDebrid(sourceIsFirst = true, sourceHasCodeSignIn = true, target = emptyMap<String, Any>()))
        assertTrue(KeyFill.takesFirstDebrid(true, true, mapOf("resolve" to false, "torbox_token" to " ")))
        assertFalse(KeyFill.takesFirstDebrid(true, true, mapOf("torbox_token" to "mine")))
        assertFalse(KeyFill.takesFirstDebrid(true, true, mapOf("realdebrid_refresh" to "x")))
        assertFalse(KeyFill.takesFirstDebrid(sourceIsFirst = false, sourceHasCodeSignIn = true, target = emptyMap<String, Any>()))
        assertFalse(KeyFill.takesFirstDebrid(sourceIsFirst = true, sourceHasCodeSignIn = false, target = emptyMap<String, Any>()))
    }

    @Test
    fun settingsFileGivesOnlyItsKeysEachOnItsOwn() {
        val keys = setOf("anime_skip_id", "introdb_key", "poster_pattern")
        val source = mapOf("anime_skip_id" to "s", "introdb_key" to "i", "player" to "mpv")
        val fill = KeyFill.single(source, mapOf("introdb_key" to "mine", "player" to "exo"), keys)
        assertEquals(1, fill.filled)
        assertEquals(mapOf("anime_skip_id" to "s"), fill.put)
    }

    @Test
    fun mdblistKeyComesWithItsUserOnly() {
        val fill = KeyFill.mdblist(mapOf("key" to "k", "user" to "u", "lists" to "x"), emptyMap<String, Any>())
        assertEquals(1, fill.filled)
        assertEquals(mapOf("key" to "k", "user" to "u"), fill.put)
        assertEquals(0, KeyFill.mdblist(mapOf("key" to "k"), mapOf("key" to "mine")).filled)
    }

    @Test
    fun noKeysMissingHasItsOwnNotice() {
        assertEquals(
            listOf(ProfileNotices.Notice.NO_KEYS_MISSING),
            ProfileNotices.afterSave(false, false, false, settingsCopied = false, keysCopied = false, keysMissingNone = true),
        )
        assertEquals(
            listOf(ProfileNotices.Notice.KEYS_COPIED),
            ProfileNotices.afterSave(false, false, false, settingsCopied = false, keysCopied = true, keysMissingNone = false),
        )
    }
}
