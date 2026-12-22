package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** The confirmations after Save say exactly what was done (382). */
class ProfileNoticesTest {
    private fun after(pinSet: Boolean = false, wasLocked: Boolean = false, pinRemoved: Boolean = false, settings: Boolean = false, keys: Boolean = false) =
        ProfileNotices.afterSave(pinSet, wasLocked, pinRemoved, settings, keys)

    @Test
    fun nothingDoneSaysNothing() {
        assertEquals(emptyList<ProfileNotices.Notice>(), after())
    }

    @Test
    fun aPinIsSavedChangedOrRemoved() {
        assertEquals(listOf(ProfileNotices.Notice.PIN_SAVED), after(pinSet = true))
        assertEquals(listOf(ProfileNotices.Notice.PIN_CHANGED), after(pinSet = true, wasLocked = true))
        assertEquals(listOf(ProfileNotices.Notice.PIN_REMOVED), after(pinRemoved = true, wasLocked = true))
    }

    @Test
    fun copiesFollowThePin() {
        assertEquals(
            listOf(ProfileNotices.Notice.PIN_SAVED, ProfileNotices.Notice.SETTINGS_COPIED, ProfileNotices.Notice.KEYS_COPIED),
            after(pinSet = true, settings = true, keys = true),
        )
        assertEquals(listOf(ProfileNotices.Notice.KEYS_COPIED), after(keys = true))
    }
}
