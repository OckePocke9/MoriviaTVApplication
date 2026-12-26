package com.morivia.tv.design

import android.view.KeyEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 395: just after typing the arrows, OK and Back do not wait for a keyboard that is closing. */
class KeysAfterTypingTest {
    private var now = 10_000L
    private val keys = KeysAfterTyping { now }
    private val down = KeyEvent.KEYCODE_DPAD_DOWN

    private fun press(key: Int = down) = keys.goesRound(key, down = true, repeat = 0)
    private fun held(key: Int = down) = keys.goesRound(key, down = true, repeat = 1)
    private fun release(key: Int = down) = keys.goesRound(key, down = false, repeat = 0)

    @Test fun beforeAnyTypingEveryKeyGoesTheUsualWay() {
        assertFalse(press() || release())
    }

    @Test fun forAMomentAfterTheFieldWasLeftTheyGoRound() {
        keys.typing(); keys.left()
        for (key in listOf(down, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BACK)) assertTrue(press(key) && release(key))
        now += KeysAfterTyping.MOMENT_MS
        assertTrue(press() && release())
        now++
        assertFalse(press() || release())
    }

    @Test fun whileAFieldIsTypedInNothingGoesRound() {
        keys.typing()
        assertFalse(press() || release())
        // From one field straight to the next.
        keys.typing(); keys.left()
        assertFalse(press() || release())
    }

    @Test fun otherKeysNeverGoRound() {
        keys.typing(); keys.left()
        for (key in listOf(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_DEL)) assertFalse(press(key) || release(key))
    }

    @Test fun aHeldKeyAndItsReleaseStayOnTheWayTheyBegan() {
        keys.typing(); keys.left()
        assertTrue(press())
        now += 5_000
        assertTrue(held() && release())
        assertFalse(release())

        assertFalse(press())
        keys.typing(); keys.left()
        assertFalse(held() || release())
    }
}
