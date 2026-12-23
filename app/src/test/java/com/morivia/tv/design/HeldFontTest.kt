package com.morivia.tv.design

import androidx.compose.ui.text.font.FontFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** The typeface Who's watching keeps (384) is the one the profile's choice gives, whatever the choice is now. */
class HeldFontTest {
    @Test
    fun theHeldChoiceGivesTheSameTypefacesAsTheLiveOne() {
        for (choice in listOf("morivia", "jakarta", "device")) {
            MoriviaFonts.choice = choice
            assertEquals(JakartaSans, familyFor(choice, heading = true))
            assertEquals(Inter, familyFor(choice, heading = false))
        }
        MoriviaFonts.choice = "morivia"
    }

    @Test
    fun aHeldChoiceDoesNotFollowTheProfileNow() {
        MoriviaFonts.choice = "morivia"
        assertEquals(FontFamily.SansSerif, familyFor("device", heading = true))
        assertEquals(FontFamily.SansSerif, familyFor("device", heading = false))
        assertNotEquals(Inter, familyFor("device", heading = false))
        MoriviaFonts.choice = "device"
        assertNotEquals(JakartaSans, familyFor("morivia", heading = true))
        assertNotEquals(familyFor("morivia", heading = false), familyFor("jakarta", heading = false))
        assertEquals(familyFor("morivia", heading = true), familyFor("jakarta", heading = true))
        MoriviaFonts.choice = "morivia"
    }
}
