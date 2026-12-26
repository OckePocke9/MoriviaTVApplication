package com.morivia.tv.design

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SteadyMotionTest {
    private val ms = 1_000_000L

    @Test fun `frames on time move it on by their own time`() {
        var at = 0f
        repeat(10) { at = steadyStep(at, 16 * ms, 460f) }
        assertEquals(160f, at, 0.01f)
    }

    @Test fun `a frame that came late never moves it on by more than two frames`() {
        assertEquals(134f, steadyStep(100f, 250 * ms, 460f), 0.01f)
    }

    @Test fun `it ends exactly at its end and never goes back`() {
        assertEquals(460f, steadyStep(455f, 16 * ms, 460f), 0.01f)
        assertTrue(steadyStep(100f, -5 * ms, 460f) >= 100f)
    }
}
