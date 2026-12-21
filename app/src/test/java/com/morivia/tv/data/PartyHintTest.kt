package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PartyHintTest {
    private val hash = "0123456789abcdef0123456789abcdef01234567"

    private fun stream(description: String, url: String? = null, infoHash: String? = null) =
        Stream("Torrentio", "[TB+] Torrentio 1080p", description, url, null, null, infoHash, emptyMap(), null)

    @Test
    fun infoHashWins() {
        assertEquals(hash, WatchParty.hintFor(stream("x", infoHash = hash.uppercase())))
    }

    @Test
    fun debridLinkGivesOnlyItsHash() {
        val link = "https://torrentio.example/resolve/torbox/SECRETKEY123/${hash.uppercase()}/null/0/File.mkv"
        val hint = WatchParty.hintFor(stream("File.mkv\n👤 10", url = link))
        assertEquals(hash, hint)
        assertFalse(hint!!.contains("SECRET"))
    }

    @Test
    fun seedersDoNotChangeTheHint() {
        val now = WatchParty.hintFor(stream("You.Can.See.Everything.2026.720p\n👤 2716 💾 1 GB"))
        val later = WatchParty.hintFor(stream("You.Can.See.Everything.2026.720p\n👤 2802 💾 1 GB"))
        assertEquals("You.Can.See.Everything.2026.720p", now)
        assertEquals(now, later)
    }
}
