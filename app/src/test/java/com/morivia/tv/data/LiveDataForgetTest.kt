package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveDataForgetTest {
    @Test fun theDeletedProfilesEntryIsTakenOut() =
        assertEquals("live_b", liveKeyToForget(setOf("live_a", "live_b", "app_font"), "b"))

    @Test fun aProfileWithoutAnEntryChangesNothing() =
        assertNull(liveKeyToForget(setOf("live_a", "app_font"), "b"))

    @Test fun anotherProfilesEntryIsNeverMatched() =
        assertNull(liveKeyToForget(setOf("live_bc", "live_ab"), "b"))
}
