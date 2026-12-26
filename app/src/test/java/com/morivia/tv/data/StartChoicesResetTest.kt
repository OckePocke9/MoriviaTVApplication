package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class StartChoicesResetTest {
    @Test fun signOutPutsTheStartChoicesBackAndLeavesTheRest() {
        AppPrefs.changeStartupSplash(false)
        AppPrefs.changeRememberLastProfile(true)
        AppPrefs.changeCloseFully(true)
        AppPrefs.changeLanguage("de")
        AppPrefs.changeHardwareImages(false)
        AppPrefs.changeBetaUpdates(true)
        AppPrefs.changeShowBuild(true)

        AppPrefs.resetStartChoices()

        assertEquals(true, AppPrefs.startupSplash)
        assertEquals(false, AppPrefs.rememberLastProfile)
        assertEquals(false, AppPrefs.closeFully)
        assertEquals("de", AppPrefs.language)
        assertEquals(false, AppPrefs.hardwareImages)
        assertEquals(true, AppPrefs.betaUpdates)
        assertEquals(true, AppPrefs.showBuild)
    }

    @Test fun theDefaultsAreHowMoriviaStarts() {
        assertEquals(true, AppPrefs.START_SPLASH_DEFAULT)
        assertEquals(false, AppPrefs.REMEMBER_LAST_DEFAULT)
        assertEquals(false, AppPrefs.CLOSE_FULLY_DEFAULT)
    }
}
