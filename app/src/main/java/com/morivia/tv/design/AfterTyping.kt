package com.morivia.tv.design

import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.platform.LocalView

/**
 * The arrows, OK and Back just after typing (395). Android shows every key to the on-screen keyboard before the app gets
 * it, and a keyboard that is busy closing holds the key up, on slow TVs for seconds. For a moment after a text field was
 * left, and only while no field is being typed in, these keys go round the keyboard.
 */
internal class KeysAfterTyping(private val now: () -> Long) {
    private var fields = 0
    private var leftAt: Long? = null
    private val round = HashSet<Int>()

    fun typing() { fields++ }

    fun left() {
        if (fields > 0) fields--
        leftAt = now()
    }

    /** Whether this event goes round the keyboard. What is decided at the press holds until the key is let go. */
    fun goesRound(key: Int, down: Boolean, repeat: Int): Boolean {
        if (down && repeat == 0) {
            val soon = leftAt?.let { now() - it in 0..MOMENT_MS } == true
            if (key in KEYS && fields == 0 && soon) round += key else round -= key
        }
        return if (down) key in round else round.remove(key)
    }

    companion object {
        const val MOMENT_MS = 1_500L
        private val KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BACK,
        )
    }
}

private val afterTyping = KeysAfterTyping(SystemClock::uptimeMillis)

/** On a text field: says when it is being typed in and when it was left. */
@Composable
internal fun Modifier.typedIn(): Modifier {
    val own = remember { booleanArrayOf(false) }
    fun set(focused: Boolean) {
        if (own[0] == focused) return
        own[0] = focused
        if (focused) afterTyping.typing() else afterTyping.left()
    }
    DisposableEffect(Unit) { onDispose { set(false) } }
    return onFocusChanged { set(it.isFocused) }
}

/** Around everything in a window: takes the keys just after typing before the keyboard does (see [KeysAfterTyping]). */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun Modifier.keysAfterTyping(): Modifier {
    val view = LocalView.current
    // Sent on this way, the event reaches the app as if the keyboard had passed it on: once, and in its order.
    val onward = remember(view) { BaseInputConnection(view, false) }
    return onPreInterceptKeyBeforeSoftKeyboard {
        val event = it.nativeKeyEvent
        val round = afterTyping.goesRound(event.keyCode, event.action == KeyEvent.ACTION_DOWN, event.repeatCount)
        if (round) onward.sendKeyEvent(event)
        round
    }
}
