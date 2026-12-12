package com.morivia.tv.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit

/** How much of Settings is shown on this TV. Switching only hides or shows pages; no value changes. */
class ExperienceStore(context: Context) {
    private val prefs = context.getSharedPreferences("morivia_experience", Context.MODE_PRIVATE)

    /** Null until the viewer has chosen. */
    var mode by mutableStateOf(prefs.getString("mode", null))
        private set

    val essential: Boolean get() = mode == ESSENTIAL

    /** Takes the choice again after the account changed it. */
    fun reload() {
        mode = prefs.getString("mode", null)
    }

    fun choose(value: String) {
        mode = value
        prefs.edit { putString("mode", value) }
    }

    companion object {
        const val ESSENTIAL = "essential"
        const val ADVANCED = "advanced"
    }
}
