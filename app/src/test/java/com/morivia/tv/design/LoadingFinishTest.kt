package com.morivia.tv.design

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The loading line's sweep runs on to the end once the next page is ready (383): never back, never past the end. */
class LoadingFinishTest {
    @Test fun startsWhereTheSegmentIsAndEndsAtTheEnd() {
        assertEquals(0.3f, finishAt(0f, 0.3f, 0.5f), 1e-5f)
        assertEquals(1f, finishAt(1f, 0.3f, 0.5f), 1e-5f)
    }

    @Test fun keepsTheSpeedItHadAtTheStart() {
        val place = 0.4f
        val push = 0.9f
        val step = 0.001f
        val slope = (finishAt(step, place, push) - place) / step
        assertEquals(push, slope, 0.01f)
    }

    @Test fun neverGoesBackWhateverTheSpeedWithinTheLimit() {
        for (place in listOf(0f, 0.2f, 0.5f, 0.8f, 0.99f)) {
            for (share in listOf(0f, 0.5f, 1f, 2f, 3f)) {
                val push = share * (1f - place)
                var last = place
                for (i in 1..200) {
                    val p = finishAt(i / 200f, place, push)
                    assertTrue("place $place push $push at $i", p >= last - 1e-6f)
                    assertTrue(p <= 1f)
                    last = p
                }
            }
        }
    }

    @Test fun leavesTheLineWhereTheRunSaysAndSoonerFromFurtherOn() {
        assertEquals(1f, finishLeaves(0f, 0f), 1e-3f)
        assertEquals(0f, finishLeaves(1f, 0.5f), 1e-6f)
        var last = 1f
        for (place in listOf(0.1f, 0.3f, 0.5f, 0.7f, 0.9f)) {
            val s = finishLeaves(place, 0.4f)
            assertTrue(s < last)
            assertEquals(1f, finishAt(s, place, 0.4f), 1e-4f)
            assertTrue(finishAt(s - 0.01f, place, 0.4f) < 1f)
            last = s
        }
    }
}
