package com.morivia.tv.design

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.view.KeyEvent
import android.view.Window
import com.morivia.tv.AppGraph
import com.morivia.tv.data.Diag

/**
 * The remote's sounds, as on the Google TV home screen. The tick when focus moves and the click when something is
 * chosen are the system's own, played by Compose itself (the tick only when focus really moves, not at an edge),
 * so neither is played here. Only the Back sound is, which Compose does not play. It goes through the system, so it
 * follows the TV's "Sound effects" setting, and video keeps quiet while its controls are hidden.
 */
object NavigationSounds {
    /** Set by the players: whether their controls are on screen. */
    @Volatile
    var playerControls = false

    /** Call after a window has dealt with [event]; [handled] says whether anything used the key. */
    fun after(context: Context, event: KeyEvent, handled: Boolean, dialog: Boolean = false) {
        if (!dialog && AppGraph.playing != null && !playerControls) {
            note(event, handled, dialog, "video playing without controls, no sound")
            return
        }
        val effect = effectFor(event, handled)
        if (effect == null) {
            note(event, handled, dialog, "no sound")
            return
        }
        // One press gives one tick: a remote that sends the same press twice (over Bluetooth and HDMI), or a
        // window that passes it on, must not tick again a moment later.
        val now = event.eventTime
        if (effect == lastEffect && now - lastAt in 0 until ONE_PRESS_MS) {
            note(event, handled, dialog, "same press again, no sound")
            return
        }
        lastEffect = effect
        lastAt = now
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        audio.playSoundEffect(effect)
        note(event, handled, dialog, "sound '${NAMES[effect] ?: effect}'")
    }

    private fun note(event: KeyEvent, handled: Boolean, dialog: Boolean, what: String) = Diag.log {
        val action = if (event.action == KeyEvent.ACTION_DOWN) "down" else "up"
        "key ${KeyEvent.keyCodeToString(event.keyCode)} $action repeat=${event.repeatCount} device=${event.deviceId} " +
            "at=${event.eventTime} handled=$handled window=${if (dialog) "dialog" else "main"}: $what"
    }

    private val NAMES = buildMap {
        put(AudioManager.FX_FOCUS_NAVIGATION_UP, "move up")
        put(AudioManager.FX_FOCUS_NAVIGATION_DOWN, "move down")
        put(AudioManager.FX_FOCUS_NAVIGATION_LEFT, "move left")
        put(AudioManager.FX_FOCUS_NAVIGATION_RIGHT, "move right")
        put(AudioManager.FX_KEY_CLICK, "click")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) put(AudioManager.FX_BACK, "back")
    }

    private var lastEffect = -1
    private var lastAt = Long.MIN_VALUE / 2
    private const val ONE_PRESS_MS = 90L

    private fun effectFor(event: KeyEvent, handled: Boolean): Int? {
        return when (event.keyCode) {
            // Moving focus plays no sound here: Compose plays the system tick itself when focus really moves, the
            // same tick the Google TV home screen plays. Playing it here too gave two ticks for every step
            // (recorded from the emulator's sound output: two ticks about 23 ms apart).
            // OK plays no sound here either: Compose plays the system click itself when a choice is made, and a
            // second one from here gave two clicks per press.
            // Back acts when it is let go.
            KeyEvent.KEYCODE_BACK -> when {
                !handled || event.action != KeyEvent.ACTION_UP || event.isCanceled -> null
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> AudioManager.FX_BACK
                else -> AudioManager.FX_KEY_CLICK
            }
            else -> null
        }
    }

    /** Gives a dialog's window the same sounds as the app's main window. Safe to call more than once. */
    fun attach(window: Window) {
        val inner = window.callback ?: return
        if (inner is Sounding) return
        window.callback = Sounding(inner, window)
    }

    private class Sounding(private val inner: Window.Callback, private val window: Window) : Window.Callback by inner {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            val handled = inner.dispatchKeyEvent(event)
            after(window.context, event, handled, dialog = true)
            return handled
        }
    }
}
