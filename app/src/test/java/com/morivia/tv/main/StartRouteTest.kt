package com.morivia.tv.main

import com.morivia.tv.data.GUEST_PROFILE_NAME
import com.morivia.tv.data.SessionMode
import com.morivia.tv.data.StartPage
import com.morivia.tv.data.startPage
import com.morivia.tv.data.startsOnMenu
import com.morivia.tv.data.themeWithoutProfile
import com.morivia.tv.design.MoriviaTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartRouteTest {
    @Test
    fun theMenuOnlyUntilItWasLeftOnce() {
        assertTrue(startsOnMenu(SessionMode.SIGNED_OUT, seenStart = false))
        assertFalse(startsOnMenu(SessionMode.SIGNED_OUT, seenStart = true))
    }

    @Test
    fun signedInOrWithoutAccountNeverStartsOnTheMenu() {
        for (seen in listOf(true, false)) {
            assertFalse(startsOnMenu(SessionMode.ACCOUNT, seen))
            assertFalse(startsOnMenu(SessionMode.GUEST, seen))
        }
    }

    @Test fun oneOpenProfileAlwaysGoesStraightHome() {
        for (remember in listOf(true, false)) {
            org.junit.Assert.assertEquals(StartPage.HOME, startPage(SessionMode.GUEST, true, 1, onlyLocked = false, rememberLast = remember, lastLocked = false))
            org.junit.Assert.assertEquals(StartPage.HOME, startPage(SessionMode.ACCOUNT, true, 1, onlyLocked = false, rememberLast = remember, lastLocked = null))
            org.junit.Assert.assertEquals(StartPage.WHO_IS_WATCHING, startPage(SessionMode.ACCOUNT, true, 1, onlyLocked = true, rememberLast = remember, lastLocked = true))
        }
    }

    @Test fun severalProfilesAskWhoIsWatchingUnlessTheLastOneIsRemembered() {
        org.junit.Assert.assertEquals(StartPage.WHO_IS_WATCHING, startPage(SessionMode.ACCOUNT, true, 3, false, rememberLast = false, lastLocked = false))
        org.junit.Assert.assertEquals(StartPage.HOME, startPage(SessionMode.ACCOUNT, true, 3, false, rememberLast = true, lastLocked = false))
        org.junit.Assert.assertEquals(StartPage.HOME, startPage(SessionMode.GUEST, true, 2, false, rememberLast = true, lastLocked = false))
    }

    @Test fun aLockedOrMissingLastProfileIsNeverEnteredByItself() {
        org.junit.Assert.assertEquals(StartPage.WHO_IS_WATCHING, startPage(SessionMode.ACCOUNT, true, 3, false, rememberLast = true, lastLocked = true))
        org.junit.Assert.assertEquals(StartPage.WHO_IS_WATCHING, startPage(SessionMode.ACCOUNT, true, 3, false, rememberLast = true, lastLocked = null))
        org.junit.Assert.assertEquals(StartPage.WHO_IS_WATCHING, startPage(SessionMode.GUEST, true, 0, false, rememberLast = true, lastLocked = null))
    }

    @Test fun signedOutStillStartsOnTheMenu() {
        org.junit.Assert.assertEquals(StartPage.MENU, startPage(SessionMode.SIGNED_OUT, false, 0, false, rememberLast = true, lastLocked = false))
    }

    @Test fun theAutomaticProfileIsAlwaysProfile1() {
        org.junit.Assert.assertEquals("Profile 1", GUEST_PROFILE_NAME)
    }

    @Test fun withoutAProfileTheAppIsOriginalUnlessAnAccountShowsItsProfiles() {
        val first = MoriviaTheme.entries.first { it != MoriviaTheme.ORIGINAL }
        org.junit.Assert.assertEquals(first, themeWithoutProfile(SessionMode.ACCOUNT, signingOut = false, firstProfile = first))
        org.junit.Assert.assertEquals(MoriviaTheme.ORIGINAL, themeWithoutProfile(SessionMode.ACCOUNT, signingOut = true, firstProfile = first))
        org.junit.Assert.assertEquals(MoriviaTheme.ORIGINAL, themeWithoutProfile(SessionMode.SIGNED_OUT, signingOut = false, firstProfile = null))
        org.junit.Assert.assertEquals(MoriviaTheme.ORIGINAL, themeWithoutProfile(SessionMode.GUEST, signingOut = false, firstProfile = first))
        org.junit.Assert.assertEquals(MoriviaTheme.ORIGINAL, themeWithoutProfile(SessionMode.ACCOUNT, signingOut = false, firstProfile = null))
    }
}
