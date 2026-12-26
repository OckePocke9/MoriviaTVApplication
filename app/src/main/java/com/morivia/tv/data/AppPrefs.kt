package com.morivia.tv.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit

/** The few choices that belong to this TV rather than to a profile, because they matter before one is picked. */
object AppPrefs {
    private var prefs: SharedPreferences? = null

    /** Whether the loading screen shows when the app opens and when a profile is chosen (383); this TV only. */
    var startupSplash by mutableStateOf(true)
        private set
    /** Whether pictures may live in graphics memory. Read when the app starts. */
    var hardwareImages by mutableStateOf(true)
        private set
    /** The app's language as a tag; empty follows the device. */
    var language by mutableStateOf("")
        private set
    /** Whether the update check also offers test versions (pre-releases) of the Android app. */
    var betaUpdates by mutableStateOf(false)
        private set
    /** Whether leaving Morivia also ends its process, so nothing keeps running in the background. */
    var closeFully by mutableStateOf(false)
        private set
    /** Whether each opening of the app goes straight to Home as the profile used last, instead of Who's watching. */
    var rememberLastProfile by mutableStateOf(false)
        private set
    /** Whether Settings > About shows the build number beside the version (387, five presses on that row); this TV only. */
    var showBuild by mutableStateOf(false)
        private set

    fun init(context: Context) {
        val p = context.getSharedPreferences("morivia_app", Context.MODE_PRIVATE)
        prefs = p
        startupSplash = p.getBoolean("startup_splash", true)
        hardwareImages = p.getBoolean("hardware_images", true)
        language = p.getString("app_language", "").orEmpty()
        betaUpdates = p.getBoolean("beta_updates", false)
        closeFully = p.getBoolean("close_fully", false)
        rememberLastProfile = p.getBoolean("remember_last_profile", false)
        showBuild = p.getBoolean("show_build", false)
    }

    fun changeShowBuild(value: Boolean) {
        showBuild = value
        prefs?.edit { putBoolean("show_build", value) }
    }

    fun changeRememberLastProfile(value: Boolean) {
        rememberLastProfile = value
        prefs?.edit { putBoolean("remember_last_profile", value) }
    }

    fun changeCloseFully(value: Boolean) {
        closeFully = value
        prefs?.edit { putBoolean("close_fully", value) }
    }

    fun changeStartupSplash(value: Boolean) {
        startupSplash = value
        prefs?.edit { putBoolean("startup_splash", value) }
    }

    /** After Sign out of an account (394): the loading screen on, no profile remembered, and leaving keeps the app. */
    fun resetStartChoices() {
        changeStartupSplash(START_SPLASH_DEFAULT)
        changeRememberLastProfile(REMEMBER_LAST_DEFAULT)
        changeCloseFully(CLOSE_FULLY_DEFAULT)
    }

    const val START_SPLASH_DEFAULT = true
    const val REMEMBER_LAST_DEFAULT = false
    const val CLOSE_FULLY_DEFAULT = false

    fun changeBetaUpdates(value: Boolean) {
        betaUpdates = value
        prefs?.edit { putBoolean("beta_updates", value) }
    }

    /** True while no language was ever picked on this TV, not even the device's own (383). */
    fun languageNeverChosen(): Boolean = prefs?.contains("app_language") == false

    fun changeLanguage(tag: String) {
        language = tag
        prefs?.edit { putString("app_language", tag) }
    }

    fun changeHardwareImages(value: Boolean) {
        hardwareImages = value
        prefs?.edit { putBoolean("hardware_images", value) }
    }
}
