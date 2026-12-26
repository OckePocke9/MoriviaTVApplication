package com.morivia.tv.design

import org.junit.Assert.assertEquals
import org.junit.Test

class FitTextTest {
    @Test fun theFullSizeIsTriedFirstAndAloneWhenItFits() {
        val asked = mutableListOf<Int>()
        assertEquals(0, firstFitting(14) { asked += it; true })
        assertEquals(listOf(0), asked)
    }

    @Test fun theLargestThatFitsIsFoundWhateverItIs() {
        for (last in 1..20) for (first in 0..last) assertEquals(first, firstFitting(last) { it >= first })
    }

    @Test fun whenNothingFitsTheSmallestIsTaken() = assertEquals(14, firstFitting(14) { false })

    @Test fun noStepsAtAllIsTheFullSize() = assertEquals(0, firstFitting(0) { false })
}
