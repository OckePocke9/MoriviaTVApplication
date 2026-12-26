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
    private val prefs = context.stored("morivia_experience")
    // Kept apart from the account-wide copy, which goes to the account whole.
    private val asking = context.stored("morivia_experience_ask")
    private var profilePrefs: SharedPreferences? = null

    /** The profile in use's choice; null until it has chosen. */
    var mode by mutableStateOf<String?>(null)
        private set

    /** The profile whose choice is read now. */
    private var profileId: String? = null

    /**
     * The profiles on this TV that have had their first-time pages since the last sign-in, sign-up or Without an
     * account (385; before, one flag for the whole TV).
     */
    private var done: Set<String> = asking.getStringSet(KEY_DONE, emptySet()).orEmpty().toSet()

    /**
     * True while the profile in use has not had its first-time pages yet (385, per profile): its numbers (with an
     * account), then the question, with the choice it has (if any) in focus.
     */
    var askOnce by mutableStateOf(false)
        private set

    val essential: Boolean get() = mode == ESSENTIAL

    /** Reads the choice of the profile [profileId] (null: no profile in use). */
    fun loadFor(profileId: String?) {
        profilePrefs = profileId?.let { context.stored(SETTINGS_PREFIX + it) }
        expect(profileId)
        reload()
    }

    /**
     * The profile about to be entered (385): whether its first-time pages come is known at once, before its settings
     * are read, so the page shown first is the right one.
     */
    fun expect(profileId: String?) {
        this.profileId = profileId
        askOnce = FirstEntry.pending(profileId, done)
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
        profileId?.let { id ->
            done = done + id
            asking.edit { putStringSet(KEY_DONE, done) }
        }
    }

    /**
     * How Home looks for the profile in use (388), kept in its own settings like the experience. Only [LAYOUT_CLASSIC],
     * today's Home, can be chosen so far, so Home does not read it: whatever is kept (the name used up to 394, nothing,
     * a layout of a later build) is Classic here, and stays as it is until something is chosen.
     */
    fun chooseHomeLayout(value: String) {
        profilePrefs?.edit { putString(KEY_HOME_LAYOUT, value) }
    }

    /** Every profile has its first-time pages again, each the first time it is opened on this TV (383; per profile 385). */
    fun askAfterEntry() {
        done = emptySet()
        askOnce = profileId != null
        asking.edit { putStringSet(KEY_DONE, done).putBoolean(KEY_SEEDED_385, true) }
    }

    /**
     * Once, at the first start of 385: every profile on this TV that has its choice already counts as done, so nothing
     * changes by itself on a TV in use; the first-time pages come after the next sign-in and for new profiles. A
     * question still waiting from a sign-in before (the 383 flag) still comes.
     */
    fun seedDone385(profileIds: Collection<String>) {
        if (asking.getBoolean(KEY_SEEDED_385, false)) return
        val withChoice = profileIds.filter { id ->
            context.stored(SETTINGS_PREFIX + id).getString(KEY_MODE, null)
                .let { it == ESSENTIAL || it == ADVANCED }
        }
        done = FirstEntry.seeded(asking.getBoolean(KEY_ASK, false), withChoice, done)
        asking.edit { putStringSet(KEY_DONE, done).putBoolean(KEY_SEEDED_385, true).remove(KEY_ASK) }
        askOnce = FirstEntry.pending(profileId, done)
    }

    /** A profile deleted on this TV leaves the list. */
    fun forget(profileId: String) {
        if (profileId !in done) return
        done = done - profileId
        asking.edit { putStringSet(KEY_DONE, done) }
    }

    /**
     * Once, at the first start of 383: every profile on this TV that has no choice of its own takes the one this TV
     * had until now, so nothing visibly changes for it. Profiles made later start without one and are asked.
     */
    fun seedProfiles(profileIds: Collection<String>) {
        if (asking.getBoolean(KEY_SEEDED, false)) return
        val before = prefs.getString("mode", null)?.takeIf { it == ESSENTIAL || it == ADVANCED }
        if (before != null) profileIds.forEach { id ->
            val file = context.stored(SETTINGS_PREFIX + id)
            if (!file.contains(KEY_MODE)) file.edit { putString(KEY_MODE, before) }
        }
        asking.edit { putBoolean(KEY_SEEDED, true) }
    }

    companion object {
        const val ESSENTIAL = "essential"
        const val ADVANCED = "advanced"
        /** The key of the choice in a profile's settings file. */
        const val KEY_MODE = "experience"
        /** The key of the Home layout in a profile's settings file (388). */
        const val KEY_HOME_LAYOUT = "home_layout"
        /** Today's Home: a large featured title, then rows. */
        const val LAYOUT_CLASSIC = "classic"
        /** Shown among the choices, not there to choose yet (395). */
        const val LAYOUT_GRID = "grid"
        const val LAYOUT_MODERN = "modern"

        /** The layouts in the order they are shown. */
        val LAYOUTS = listOf(LAYOUT_CLASSIC, LAYOUT_GRID, LAYOUT_MODERN)

        /** Whether a layout can be chosen in this build. */
        fun canChoose(layout: String): Boolean = layout == LAYOUT_CLASSIC
        private const val KEY_ASK = "ask_once"
        private const val KEY_SEEDED = "seeded_383"
        private const val KEY_DONE = "done_385"
        private const val KEY_SEEDED_385 = "seeded_385"
        private const val SETTINGS_PREFIX = "morivia_settings_"
    }
}
