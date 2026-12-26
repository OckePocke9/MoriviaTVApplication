package com.morivia.tv.data

import com.morivia.tv.design.MORIVIA_AVATARS
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Build379Test {
    // Own writes: a change heard while this TV writes, or just after, is its own.
    @Test fun ownWritesWindow() {
        assertTrue(OwnWrites.ownAt(1, 0L, 100_000L))
        assertTrue(OwnWrites.ownAt(0, 100_000L, 103_999L))
        assertFalse(OwnWrites.ownAt(0, 100_000L, 104_000L))
        assertFalse(OwnWrites.ownAt(0, 0L, 5_000L))
    }

    // The live channel tries again after minutes, never in a loop.
    @Test fun liveRetryBacksOff() {
        assertEquals(60_000L, AccountLive.retryWait(0, 0.5))
        assertEquals(120_000L, AccountLive.retryWait(1, 0.5))
        assertEquals(240_000L, AccountLive.retryWait(2, 0.5))
        assertEquals(AccountLive.MAX_WAIT_MS, AccountLive.retryWait(30, 0.5))
        assertEquals(90_000L, AccountLive.retryWait(1, 0.0))
        assertEquals(150_000L, AccountLive.retryWait(1, 1.0))
    }

    // A heard change waits for a still moment: nothing playing, no key for 1.5 s.
    @Test fun heardChangeWaitsForStill() {
        assertFalse(AccountSync.stillNow(playing = true, sinceKeyMs = 60_000L))
        assertFalse(AccountSync.stillNow(playing = false, sinceKeyMs = 1_499L))
        assertTrue(AccountSync.stillNow(playing = false, sinceKeyMs = 1_500L))
    }

    // A copy of settings takes everything but keys and Live TV sources, which stay the target's.
    @Test fun copiedKeepsTargetsKeysAndLive() {
        val source = mapOf("theme" to "dark", "introdb_key" to "a", "live_sources" to "x", "binge_1" to true)
        val target = mapOf("theme" to "light", "introdb_key" to "b", "live_sources" to "y", "other" to 3)
        val out = OwnSettings.copied(source, target)
        assertEquals("dark", out["theme"])
        assertEquals(true, out["binge_1"])
        assertEquals("b", out["introdb_key"])
        assertEquals("y", out["live_sources"])
        assertFalse("other" in out)
    }

    // Copy settings (391) leaves the catalog order and the box's playback settings as the target has them.
    @Test fun copyKeepsTargetsCatalogsAndPlayback() {
        val source = mapOf(
            "theme" to "dark", "catalog_order" to "a\nb", "hidden_catalogs" to setOf("c"), "player" to "mpv",
            "audio_delay_hdmi" to 120, "buffer_ahead" to 240, "subtitle_size" to 3, "live_sources" to "x",
        )
        val target = mapOf("theme" to "light", "catalog_order" to "b\na", "player" to "internal", "live_sources" to "y")
        val out = OwnSettings.copied(source, target, OwnSettings::keptOnCopy)
        assertEquals("dark", out["theme"])
        assertEquals(3, out["subtitle_size"])
        assertEquals("b\na", out["catalog_order"])
        assertEquals("internal", out["player"])
        assertEquals("y", out["live_sources"])
        assertFalse("hidden_catalogs" in out)
        assertFalse("audio_delay_hdmi" in out)
        assertFalse("buffer_ahead" in out)
    }

    @Test fun ownRowHasNoKeysOrLive() {
        assertFalse(ProfileSettingsSync.ownRowSetting("introdb_key"))
        assertFalse(ProfileSettingsSync.ownRowSetting("anime_skip_id"))
        assertFalse(ProfileSettingsSync.ownRowSetting("poster_pattern"))
        assertFalse(ProfileSettingsSync.ownRowSetting("live_sources"))
    }

    @Test fun accountTimeReadsIsoOrZero() {
        assertEquals(1_766_448_000_000L, ProfileSettingsSync.accountTime("2025-12-23T00:00:00+00:00"))
        assertEquals(1_766_448_000_123L, ProfileSettingsSync.accountTime("2025-12-23T02:00:00.123456+02:00"))
        assertEquals(1_766_448_000_000L, ProfileSettingsSync.accountTime("2025-12-23T00:00:00Z"))
        assertEquals(0L, ProfileSettingsSync.accountTime("not a time"))
    }

    // The 13 seed rows sent for public.profile_art parse completely, in order.
    @Test fun seedCatalogParses() {
        val raw = javaClass.classLoader!!.getResource("profile_art_seed.json")!!.readText()
        val rows = AvatarCatalog.parseRows(raw)
        assertEquals(MORIVIA_AVATARS, rows.map { it.id })
        val source = JSONArray(raw)
        rows.forEachIndexed { i, row -> assertEquals(source.getJSONObject(i).getJSONArray("draw").length(), row.draw.size) }
    }

    // Bad data is left out, never a crash; places are kept inside the picture.
    @Test fun catalogParseIsDefensive() {
        assertTrue(AvatarCatalog.parseRows("not json").isEmpty())
        assertTrue(AvatarCatalog.parseRows("{}").isEmpty())
        val rows = AvatarCatalog.parseRows(
            """[{"id":"Bad-Id","title":"x","draw":[{"k":"dot","x":0.5,"y":0.5,"r":0.1}]},
                {"id":"ok","title":"","draw":[{"k":"dot","x":0.5,"y":0.5,"r":0.1}]},
                {"id":"nodraw","title":"N","draw":[{"k":"spiral"}]},
                {"id":"big","title":"B","sort_order":2,"draw":[{"k":"dot","x":5,"y":-1,"r":0.1,"c":"ink"},{"k":"dot","x":0.5,"c":"blue","y":0.5,"r":0.1},{"k":"shape","p":[0,0,1]},{"k":"path","d":[["L",0,0],["Z"]]}]},
                {"id":"big","title":"Again","draw":[{"k":"dot","x":0.5,"y":0.5,"r":0.1}]}]""",
        )
        assertEquals(listOf("big"), rows.map { it.id })
        val dot = rows[0].draw.single() as ArtOp.Dot
        assertEquals(1f, dot.x)
        assertEquals(0f, dot.y)
        val many = JSONArray((1..100).joinToString(",", "[", "]") { """{"k":"dot","x":0.5,"y":0.5,"r":0.1}""" })
        assertEquals(AvatarCatalog.MAX_OPS, AvatarCatalog.parseDraw(many).size)
    }

    @Test fun avatarIdsFromTheAccount() {
        assertTrue(AvatarCatalog.acceptable(""))
        assertTrue(AvatarCatalog.acceptable("cat"))
        assertTrue(AvatarCatalog.acceptable("new_one_2"))
        assertFalse(AvatarCatalog.acceptable("Cat"))
        assertFalse(AvatarCatalog.acceptable("x".repeat(33)))
    }
}

class FirstProfileTest {
    // The first profile takes the lowest free number; every other new profile one above the first's.
    @Test fun firstTakesLowest() {
        assertEquals(1, newProfileNumber(emptySet(), null, 6))
        assertEquals(1, newProfileNumber(setOf(2, 3), null, 6))
    }

    @Test fun newProfileNeverBelowTheFirst() {
        // Profile 1 deleted, profile 2 is first: a new profile gets 3, not the free 1.
        assertEquals(3, newProfileNumber(setOf(2), 2, 6))
        assertEquals(2, newProfileNumber(setOf(1), 1, 6))
        assertEquals(5, newProfileNumber(setOf(2, 3, 4), 2, 6))
        // Only numbers below the first are free: none is given (the profile stays on this TV).
        assertEquals(null, newProfileNumber(setOf(2, 3, 4, 5, 6), 2, 6))
    }

    // The heir is the lowest number on the account, not the first on screen after a Move.
    @Test fun heirIsLowestNumber() {
        val numbers = mapOf("a" to 4, "b" to 2, "c" to 3)
        assertEquals("b", heirOf(listOf("a", "b", "c"), numbers::get))
        assertEquals("x", heirOf(listOf("x", "y"), { null }))
        assertEquals("b", heirOf(listOf("x", "b"), numbers::get))
        assertEquals(null, heirOf(emptyList(), numbers::get))
    }
}
