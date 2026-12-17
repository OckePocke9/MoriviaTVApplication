package com.morivia.tv.data

import android.util.Log

/**
 * Checking lines for testing on a device, off unless turned on with
 * `adb shell setprop log.tag.MoriviaDiag DEBUG` (and off again with `setprop log.tag.MoriviaDiag INFO`).
 * Viewers never see or pay for them.
 */
object Diag {
    const val TAG = "MoriviaDiag"

    inline fun log(message: () -> String) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, message())
    }
}
