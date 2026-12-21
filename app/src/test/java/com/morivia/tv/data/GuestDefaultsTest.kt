package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 376: no profile, guest or account, gets an add-on by itself, and nothing goes up to an account as a default. */
class GuestDefaultsTest {
    private val cinemeta = "https://v3-cinemeta.strem.io/manifest.json"
    private val subs = "https://opensubtitles-v3.strem.io/manifest.json"
    private val own = "https://example.org/manifest.json"

    @Test fun noAddonIsGivenByItself() = assertTrue(AddonStore.GUEST_DEFAULTS.isEmpty())

    @Test fun leftoverDefaultsNeverGoUpToAnEmptyAccount() = assertEquals(listOf(cinemeta, subs), guestDefaultsToDrop(emptyList(), listOf(cinemeta, subs)))

    @Test fun leftoverDefaultsLeaveAnAccountWithAddons() = assertEquals(listOf(cinemeta, subs), guestDefaultsToDrop(listOf(own), listOf(cinemeta, subs)))

    @Test fun anAccountsOwnCopyStays() = assertEquals(listOf(subs), guestDefaultsToDrop(listOf(cinemeta, own), listOf(cinemeta, subs)))

    @Test fun addedByTheViewerIsNeverDropped() = assertTrue(guestDefaultsToDrop(listOf(own), emptyList()).isEmpty())
}
