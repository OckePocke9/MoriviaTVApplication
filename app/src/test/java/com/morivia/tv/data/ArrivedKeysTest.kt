package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A profile arriving from the account gets its own empty keys once; those here at 391's first start stay (391). */
class ArrivedKeysTest {
    @Test
    fun profilesHereAtTheFirstStartAreRecordedOnce() {
        assertEquals(setOf("a", "b"), ArrivedKeys.firstRecord(alreadyRecorded = false, known = emptySet(), here = listOf("a", "b")))
        assertEquals(setOf("a"), ArrivedKeys.firstRecord(alreadyRecorded = true, known = setOf("a"), here = listOf("a", "c")))
    }

    @Test
    fun aRecordedProfileIsLeftAlone() {
        assertFalse(ArrivedKeys.needsOwnKeys("b", primaryId = "a", recorded = true, known = setOf("a", "b")))
    }

    @Test
    fun aProfileArrivingLaterGetsItsOwnKeysOnce() {
        assertTrue(ArrivedKeys.needsOwnKeys("c", primaryId = "a", recorded = true, known = setOf("a", "b")))
        assertFalse(ArrivedKeys.needsOwnKeys("c", primaryId = "a", recorded = true, known = setOf("a", "b", "c")))
    }

    @Test
    fun theFirstProfileAndAnUnrecordedTvAreNeverTouched() {
        assertFalse(ArrivedKeys.needsOwnKeys("a", primaryId = "a", recorded = true, known = emptySet()))
        assertFalse(ArrivedKeys.needsOwnKeys("c", primaryId = "a", recorded = false, known = emptySet()))
    }
}
