package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** Picking another profile on Who's watching always opens Home; the same profile keeps its place (382). */
class ProfileSwitchTest {
    private val inSettings = ProfileSwitch.Place("SETTINGS", "profiles", seeAll = false, continueAll = false, settingsReturn = true)
    private val onSeeAll = ProfileSwitch.Place("MOVIES", "", seeAll = true, continueAll = false, settingsReturn = false)
    private val onContinue = ProfileSwitch.Place("HOME", "", seeAll = false, continueAll = true, settingsReturn = false)

    @Test
    fun anotherProfileAlwaysStartsOnHome() {
        for (left in listOf(inSettings, onSeeAll, onContinue, ProfileSwitch.start)) {
            assertEquals(ProfileSwitch.start, ProfileSwitch.after(left, otherProfile = true))
        }
        assertEquals(ProfileSwitch.HOME, ProfileSwitch.start.tab)
    }

    @Test
    fun theSameProfileKeepsItsPlace() {
        for (left in listOf(inSettings, onSeeAll, onContinue)) {
            assertEquals(left, ProfileSwitch.after(left, otherProfile = false))
        }
    }

    @Test
    fun onlyTheSameProfileAlreadyReadSkipsTheLoadingScreen() {
        assertEquals(true, ProfileSwitch.opensAtOnce(otherProfile = false, needsReading = false))
        assertEquals(false, ProfileSwitch.opensAtOnce(otherProfile = false, needsReading = true))
        assertEquals(false, ProfileSwitch.opensAtOnce(otherProfile = true, needsReading = true))
        assertEquals(false, ProfileSwitch.opensAtOnce(otherProfile = true, needsReading = false))
    }
}
