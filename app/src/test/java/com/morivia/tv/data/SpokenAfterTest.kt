package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenAfterTest {
    /** Feeds the field one change after another, as the keyboard does, and says which changes were speech. */
    private fun run(vararg steps: String): List<String?> = steps.toList().zipWithNext { a, b -> spokenAfter(a, b) }

    @Test
    fun lettersTypedOneByOneNeverCount() {
        assertEquals(listOf(null, null, null, null, null), run("M", "Ma", "Max", "Max ", "Max m", "Max ma"))
    }

    @Test
    fun deletingSpaceAndCursorMovesNeverCount() {
        assertEquals(listOf(null, null, null), run("Max", "Ma", "Ma ", "Ma "))
        assertNull(spokenAfter("Max", "Max"))
    }

    @Test
    fun aSuggestionFinishingTheWordDoesNotCount() {
        assertNull(spokenAfter("bat", "batman"))
        assertNull(spokenAfter("batman ", "batman begins"))
    }

    @Test
    fun anEmptyFieldIsNeverReplaced() {
        assertNull(spokenAfter("", " mad max"))
        assertNull(spokenAfter("  ", "   mad max"))
    }

    @Test
    fun wordsSaidAfterTheOldTextAreFound() {
        assertEquals("mad", spokenAfter("Max", "Max mad"))
        assertEquals("mad max fury road", spokenAfter("Max", "Max mad max fury road"))
        assertEquals("batman", spokenAfter("Max", "Max batman"))
    }

    @Test
    fun oneLetterAfterASpaceIsTyping() {
        assertNull(spokenAfter("Max", "Max a"))
    }

    @Test
    fun afterTheMicrophoneStartsOnlyTheWordsSaidCount() {
        assertEquals("", saidOver("Max", "Max"))
        assertEquals("batman", saidOver("Max", "Max batman"))
        assertEquals("batman", saidOver("Max", "Maxbatman"))
        assertEquals("bat", saidOver("Max", "Max bat"))
    }

    @Test
    fun deletingIntoTheOldTextEndsTheListening() {
        assertNull(saidOver("Max", "Ma"))
        assertNull(saidOver("Max", ""))
    }

    @Test
    fun onlyTheVoiceKeysStartIt() {
        assertTrue(isVoiceKey(android.view.KeyEvent.KEYCODE_SEARCH))
        assertTrue(isVoiceKey(android.view.KeyEvent.KEYCODE_VOICE_ASSIST))
        assertTrue(isVoiceKey(android.view.KeyEvent.KEYCODE_ASSIST))
        assertFalse(isVoiceKey(android.view.KeyEvent.KEYCODE_A))
        assertFalse(isVoiceKey(android.view.KeyEvent.KEYCODE_DEL))
        assertFalse(isVoiceKey(android.view.KeyEvent.KEYCODE_SPACE))
        assertFalse(isVoiceKey(android.view.KeyEvent.KEYCODE_DPAD_CENTER))
    }

    private fun sign(edit: ImeEdit, length: Int = 1, composing: Boolean = false, sinceKey: Long = 5000, sinceOpen: Long = 5000, sinceApp: Long = 5000, text: Boolean = true) =
        speechSign(edit, length, composing, sinceKey, sinceOpen, sinceApp, text)

    @Test
    fun typingWithTheRemoteIsNeverSpeech() {
        // Every letter, space, deletion and suggestion comes right after a key.
        for (edit in ImeEdit.entries) for (len in 0..12) for (composing in listOf(true, false))
            assertFalse(sign(edit, len, composing, sinceKey = 0)) .also { assertFalse(sign(edit, len, composing, sinceKey = 699)) }
    }

    @Test
    fun oneLetterOrAWordInProgressIsNotSpeech() {
        assertFalse(sign(ImeEdit.Commit, 1))
        assertFalse(sign(ImeEdit.Compose, 1))
        assertFalse(sign(ImeEdit.Commit, 6, composing = true))
        assertFalse(sign(ImeEdit.Compose, 6, composing = true))
    }

    @Test
    fun theKeyboardsOwnTidyingIsNotSpeech() {
        assertFalse(sign(ImeEdit.FinishComposing, sinceOpen = 100))
        assertFalse(sign(ImeEdit.FinishComposing, sinceApp = 200))
        assertFalse(sign(ImeEdit.Commit, 6, sinceApp = 200))
        assertFalse(sign(ImeEdit.FinishComposing, text = false))
        assertFalse(sign(ImeEdit.Commit, 6, text = false))
    }

    @Test
    fun theKeyboardStartingToListenIsSpeech() {
        assertTrue(sign(ImeEdit.FinishComposing))
        assertTrue(sign(ImeEdit.FinishComposing, composing = true))
        assertTrue(sign(ImeEdit.Commit, 6))
        assertTrue(sign(ImeEdit.Compose, 2))
    }
}
