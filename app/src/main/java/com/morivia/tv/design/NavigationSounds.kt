package com.morivia.tv.design

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.view.KeyEvent
import android.view.Window
import com.morivia.tv.AppGraph

/**
 * The remote's sounds, as on the Google TV home screen: a tick when focus moves, a click when something is chosen,
 * and the Back sound for Back. When focus has nowhere to go it stays quiet, without the harsh "can't" beep.
 * Compose moves focus itself,
 * so Android plays none of these on its own. They go through the system, so they follow the TV's
 * "Sound effects" setting, and video keeps quiet while its controls are hidden.
 */
object NavigationSounds {
    /** Set by the players: whether their controls are on screen. */
    @Volatile
    var playerControls = false

    /** Call after a window has dealt with [event]; [handled] says whether anything used the key. */
    fun after(context: Context, event: KeyEvent, handled: Boolean, dialog: Boolean = false) {
        if (!dialog && AppGraph.playing != null && !playerControls) return
        val effect = effectFor(event, handled) ?: return
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        audio.playSoundEffect(effect)
    }

    private fun effectFor(event: KeyEvent, handled: Boolean): Int? {
        fun move(sound: Int): Int? = when {
            event.action != KeyEvent.ACTION_DOWN -> null
            // Focus had nowhere to go, at the edge of a row or a screen: no sound at all.
            !handled -> null
            else -> sound
        }
        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> move(AudioManager.FX_FOCUS_NAVIGATION_UP)
            KeyEvent.KEYCODE_DPAD_DOWN -> move(AudioManager.FX_FOCUS_NAVIGATION_DOWN)
            KeyEvent.KEYCODE_DPAD_LEFT -> move(AudioManager.FX_FOCUS_NAVIGATION_LEFT)
            KeyEvent.KEYCODE_DPAD_RIGHT -> move(AudioManager.FX_FOCUS_NAVIGATION_RIGHT)
            // A choice, a switch or a box clicks once, when the button goes down.
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                if (handled && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) AudioManager.FX_KEY_CLICK else null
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
