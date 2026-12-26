package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonSyncPlanTest {
    private val cinemeta = "https://cinemeta.example/manifest.json"
    private val subtitles = "https://subtitles.example/manifest.json"
    private val torrents = "https://torrents.example/key=secret/manifest.json"
    private val other = "https://torrents.example/key=other/manifest.json"

    @Test
    fun signInWithAnotherListHereKeepsTheAccountsAddons() {
        // A TV that just signed in knows nothing of the account yet and has its own list.
        val plan = planAddons(listOf(cinemeta, torrents), listOf(cinemeta, torrents), emptySet(), listOf(subtitles), emptySet())
        assertEquals(listOf(cinemeta, torrents), plan.installHere)
        assertTrue(plan.deleteRemote.isEmpty())
        assertTrue(plan.removeHere.isEmpty())
    }

    /** An account that suddenly has none takes nothing from a TV that knew several: the TV keeps them and fills it again. */
    @Test
    fun anEmptyListOnTheAccountTakesNothingAwayHere() {
        val here = listOf(cinemeta, torrents, other)
        val known = mutableSetOf(cinemeta, torrents)
        assertTrue(addonListStartedOver(emptyList(), known))
        known.clear()
        val plan = planAddons(emptyList(), emptyList(), known, here, emptySet())
        assertTrue(plan.removeHere.isEmpty())
        assertTrue(plan.deleteRemote.isEmpty())
        // One add-on taken away there is still followed, also when it was the only one.
        assertEquals(false, addonListStartedOver(emptyList(), setOf(cinemeta)))
        assertEquals(false, addonListStartedOver(listOf(cinemeta), setOf(cinemeta, torrents)))
    }

    @Test
    fun anAddonLostHereWithoutTheViewerIsFetchedAgain() {
        // Known from the account, gone here (replaced by another copy, another account's list): never deleted there.
        val plan = planAddons(listOf(cinemeta, torrents), listOf(cinemeta, torrents), setOf(cinemeta, torrents), listOf(cinemeta, other), emptySet())
        assertEquals(listOf(torrents), plan.installHere)
        assertTrue(plan.deleteRemote.isEmpty())
    }

    @Test
    fun anAddonOnlyOnTheAccountIsKeptAndFetched() {
        val plan = planAddons(listOf(cinemeta, torrents), listOf(cinemeta, torrents), setOf(cinemeta), listOf(cinemeta), emptySet())
        assertEquals(listOf(torrents), plan.installHere)
        assertTrue(plan.deleteRemote.isEmpty())
    }

    @Test
    fun anAddonTheViewerTookAwayGoesFromTheAccount() {
        val plan = planAddons(listOf(cinemeta, torrents), listOf(cinemeta, torrents), setOf(cinemeta, torrents), listOf(cinemeta), setOf(torrents))
        assertEquals(listOf(torrents), plan.deleteRemote)
        assertTrue(plan.installHere.isEmpty())
    }

    @Test
    fun anAddonTakenAwayOnTheAccountGoesFromThisTv() {
        val plan = planAddons(listOf(cinemeta), listOf(cinemeta), setOf(cinemeta, torrents), listOf(cinemeta, torrents), emptySet())
        assertEquals(listOf(torrents), plan.removeHere)
        assertTrue(plan.deleteRemote.isEmpty())
    }
}
