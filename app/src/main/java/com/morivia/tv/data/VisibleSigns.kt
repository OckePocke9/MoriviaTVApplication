package com.morivia.tv.data

/**
 * Text taken sign by sign as it is seen (395): an emoji made of several, a flag, a letter with its accent or vowel mark
 * is one sign and never cut in two. Worked out here and not by the device, whose own rules differ with its Android version.
 */
object VisibleSigns {
    /** The first whole sign of [text], leaving out spaces and invisible marks before it; empty when there is none. */
    fun first(text: String): String {
        var start = 0
        while (start < text.length) {
            val code = text.codePointAt(start)
            val type = Character.getType(code)
            if (!Character.isWhitespace(code) && !Character.isSpaceChar(code) && type != Character.FORMAT.toInt() && type != Character.CONTROL.toInt()) break
            start += Character.charCount(code)
        }
        return if (start < text.length) text.substring(start, end(text, start)) else ""
    }

    /** As many whole signs from the start of [text] as fit in [length] characters. */
    fun take(text: String, length: Int): String {
        if (text.length <= length) return text
        var at = 0
        while (at < text.length) {
            val next = end(text, at)
            if (next > length) break
            at = next
        }
        return text.substring(0, at)
    }

    /** Where the sign that begins at [start] ends. */
    private fun end(text: String, start: Int): Int {
        var before = text.codePointAt(start)
        var at = start + Character.charCount(before)
        // Two letters of a country are one flag.
        if (before in FLAG_LETTERS && at < text.length && text.codePointAt(at) in FLAG_LETTERS) {
            before = text.codePointAt(at)
            at += Character.charCount(before)
        }
        while (at < text.length) {
            val next = text.codePointAt(at)
            if (!belongs(before, next)) break
            before = next
            at += Character.charCount(next)
        }
        return at
    }

    private fun belongs(before: Int, next: Int): Boolean = when {
        next == JOINER || next in SKIN_TONES || next in TAGS || next == THAI_AM || next == LAO_AM -> true
        Character.getType(next).toByte() in MARKS -> true
        // Joined emoji: a family, a profession, a flag with a sign on it.
        before == JOINER -> Character.getType(next).toByte() == Character.OTHER_SYMBOL || next in HALF_LETTERS
        // Consonants written together in the scripts of India.
        before in LINKERS -> Character.isLetter(next)
        // A Korean syllable written with its parts.
        before in KOREAN_FIRST -> next in KOREAN_FIRST || next in KOREAN_VOWEL
        before in KOREAN_VOWEL -> next in KOREAN_VOWEL || next in KOREAN_LAST
        before in KOREAN_LAST -> next in KOREAN_LAST
        else -> false
    }

    private const val JOINER = 0x200D
    private const val THAI_AM = 0x0E33
    private const val LAO_AM = 0x0EB3
    private val FLAG_LETTERS = 0x1F1E6..0x1F1FF
    private val SKIN_TONES = 0x1F3FB..0x1F3FF
    private val TAGS = 0xE0020..0xE007F
    private val HALF_LETTERS = 0x0900..0x0DFF
    private val KOREAN_FIRST = 0x1100..0x115F
    private val KOREAN_VOWEL = 0x1160..0x11A7
    private val KOREAN_LAST = 0x11A8..0x11FF
    private val LINKERS = setOf(0x094D, 0x09CD, 0x0ACD, 0x0B4D, 0x0C4D, 0x0D4D)
    private val MARKS = setOf(Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK)
}
