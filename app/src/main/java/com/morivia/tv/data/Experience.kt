package com.morivia.tv.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit

/**
 * How much of Settings is shown: Essential or Advanced. Switching only hides or shows pages; no value changes.
 *
 * Since 383 each profile has its own choice, kept in its own settings (which go to the account with them); a profile
 * without one is asked. The account-wide copy ("morivia_experience", account_data kind 'experience') is still kept
 * up to date with the last choice made on this TV, and gave every profile that existed before 383 its first choice.
 */
class ExperienceStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("morivia_experience", Context.MODE_PRIVATE)
    // Kept apart from the account-wide copy, which goes to the account whole.
    private val asking = context.getSharedPreferences("morivia_experience_ask", Context.MODE_PRIVATE)
    private var profilePrefs: SharedPreferences? = null

    /** The profile in use's choice; null until it has chosen. */
    var mode by mutableStateOf<String?>(null)
        private set

    /**
     * Set after signing in, signing up and Continue without account (383): the question comes once more when a
     * profile is entered next, with the choice it has (if any) in focus.
     */
    var askOnce by mutableStateOf(asking.getBoolean(KEY_ASK, false))
        private set

    val essential: Boolean get() = mode == ESSENTIAL

    /** Reads the choice of the profile [profileId] (null: no profile in use). */
    fun loadFor(profileId: String?) {
        profilePrefs = profileId?.let { context.getSharedPreferences(SETTINGS_PREFIX + it, Context.MODE_PRIVATE) }
        reload()
    }

    /** Takes the choice again after the profile's settings changed (from the account, or a copy). */
    fun reload() {
        mode = profilePrefs?.getString(KEY_MODE, null)?.takeIf { it == ESSENTIAL || it == ADVANCED }
    }

    fun choose(value: String) {
        mode = value
        profilePrefs?.edit { putString(KEY_MODE, value) }
        prefs.edit { putString("mode", value) }
        askOnce = false
        asking.edit { putBoolean(KEY_ASK, false) }
    }

    /** The question comes once more at the next profile entered (383). */
    fun askAfterEntry() {
        askOnce = true
        asking.edit { putBoolean(KEY_ASK, true) }
    }

    /**
     * Once, at the first start of 383: every profile on this TV that has no choice of its own takes the one this TV
     * had until now, so nothing visibly changes for it. Profiles made later start without one and are asked.
     */
    fun seedProfiles(profileIds: Collection<String>) {
        if (asking.getBoolean(KEY_SEEDED, false)) return
        val before = prefs.getString("mode", null)?.takeIf { it == ESSENTIAL || it == ADVANCED }
        if (before != null) profileIds.forEach { id ->
            val file = context.getSharedPreferences(SETTINGS_PREFIX + id, Context.MODE_PRIVATE)
            if (!file.contains(KEY_MODE)) file.edit { putString(KEY_MODE, before) }
        }
        asking.edit { putBoolean(KEY_SEEDED, true) }
    }

    companion object {
        const val ESSENTIAL = "essential"
        const val ADVANCED = "advanced"
        /** The key of the choice in a profile's settings file. */
        const val KEY_MODE = "experience"
        private const val KEY_ASK = "ask_once"
        private const val KEY_SEEDED = "seeded_383"
        private const val SETTINGS_PREFIX = "morivia_settings_"
    }
}
