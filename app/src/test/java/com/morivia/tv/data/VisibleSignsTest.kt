package com.morivia.tv.data

import com.morivia.tv.design.MoriviaTheme
import org.junit.Assert.assertEquals
import org.junit.Test

/** A profile's letter is the first whole sign of its name, and a name is never cut inside a sign (395). */
class VisibleSignsTest {
    private fun cp(vararg codes: Int) = codes.joinToString("") { String(Character.toChars(it)) }
    private fun letter(name: String) = Profile("p", name, MoriviaTheme.ORIGINAL).initial

    private val clapper = cp(0x1F3AC)
    private val family = cp(0x1F468, 0x200D, 0x1F469, 0x200D, 0x1F467)
    private val flag = cp(0x1F1F8, 0x1F1EA)
    private val hand = cp(0x1F44B, 0x1F3FD)
    private val heart = cp(0x2764, 0xFE0F)
    private val scotland = cp(0x1F3F4, 0xE0067, 0xE0062, 0xE0073, 0xE0063, 0xE0074, 0xE007F)

    @Test fun anEmojiIsWhole() {
        assertEquals(clapper, letter("${clapper}Film"))
        assertEquals(family, letter("$family home"))
        assertEquals(hand, letter("$hand$hand"))
        assertEquals(heart, letter(heart + "a"))
    }

    @Test fun aFlagIsWhole() {
        assertEquals(flag, letter(flag))
        assertEquals(flag, letter(flag + cp(0x1F1EB, 0x1F1EE)))
        assertEquals(scotland, letter(scotland + "x"))
    }

    @Test fun aLetterKeepsItsMarks() {
        assertEquals("E\u0301", letter("e\u0301mile"))
        assertEquals("\u05D1\u05BC", letter("\u05D1\u05BC\u05E8\u05D0"))
        assertEquals("\u0915\u094D\u0937", letter("\u0915\u094D\u0937\u092E"))
        assertEquals("\u1112\u1161\u11AB", letter("\u1112\u1161\u11AB\u1100"))
    }

    @Test fun plainAndEmptyNamesAreAsBefore() {
        assertEquals("M", letter("morivia"))
        assertEquals("Å", letter("  åsa"))
        assertEquals("1", letter("1st"))
        assertEquals("?", letter(""))
        assertEquals("?", letter("   "))
        assertEquals("A", letter("\u200Fanna"))
    }

    @Test fun theCutNeverSplitsASign() {
        assertEquals("a".repeat(20), VisibleSigns.take("a".repeat(25), 20))
        assertEquals("a".repeat(19), VisibleSigns.take("a".repeat(19) + clapper, 20))
        assertEquals("a".repeat(18) + clapper, VisibleSigns.take("a".repeat(18) + clapper + "b", 20))
        assertEquals("a".repeat(15), VisibleSigns.take("a".repeat(15) + family, 20))
        assertEquals("a".repeat(19), VisibleSigns.take("a".repeat(19) + "e\u0301", 20))
        assertEquals("", VisibleSigns.take("", 20))
    }
}
