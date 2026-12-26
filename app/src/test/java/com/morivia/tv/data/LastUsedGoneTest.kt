package com.morivia.tv.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the app's icon and the loading screen go back to Original: the profile used last is no longer here (395). */
class LastUsedGoneTest {
    @Test fun theProfileUsedLastWasRemoved() {
        assertTrue(usedLastIsGone("b", listOf("a", "c")))
        assertTrue(usedLastIsGone("a", emptyList()))
    }

    @Test fun anotherProfileWasRemoved() {
        assertFalse(usedLastIsGone("b", listOf("a", "b")))
        assertFalse(usedLastIsGone("b", listOf("b")))
    }

    @Test fun theStartGoesOnByItselfWhenTheProfileInUseIsRemoved() {
        assertFalse(removedLeadsToPicker(loading = true, starting = true, inside = false))
        assertTrue(removedLeadsToPicker(loading = true, starting = false, inside = false))
        assertTrue(removedLeadsToPicker(loading = false, starting = false, inside = true))
        assertFalse(removedLeadsToPicker(loading = false, starting = false, inside = false))
    }

    @Test fun nobodyHasOpenedAProfileYet() {
        assertFalse(usedLastIsGone(null, listOf("a", "b")))
        assertFalse(usedLastIsGone(null, emptyList()))
    }
}
