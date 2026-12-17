package com.morivia.tv.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageChoicesTest {
    @Test
    fun everyPlaybackLanguageIsListedOnceAndSorted() {
        val choices = languageChoices("Unknown")
        assertEquals(PLAYBACK_LANGUAGES.size, choices.size)
        assertEquals(PLAYBACK_LANGUAGES.toSet(), choices.map { it.key }.toSet())
        assertTrue(choices.all { it.label.isNotBlank() })
        val order = java.text.Collator.getInstance(java.util.Locale.getDefault())
        assertEquals(choices.sortedWith { a, b -> order.compare(a.label, b.label) }, choices)
    }
}
