package com.morivia.tv.data

/**
 * Where the app opens after a profile is picked on Who's watching (382). Another profile always starts on Home: no tab,
 * Settings section, See All or Continue Watching page, and no setting to give focus back to, is kept from the profile
 * left. The same profile again keeps the place it was left at.
 */
object ProfileSwitch {
    data class Place(
        val tab: String,
        val settingsSection: String,
        val seeAll: Boolean,
        val continueAll: Boolean,
        val settingsReturn: Boolean,
    )

    const val HOME = "HOME"

    val start = Place(tab = HOME, settingsSection = "", seeAll = false, continueAll = false, settingsReturn = false)

    fun after(left: Place, otherProfile: Boolean): Place = if (otherProfile) start else left

    /**
     * The same profile again, its things already read on this TV, opens at once where it was left, with no loading
     * screen; another profile, or one not read yet (a fresh start), goes through the loading screen.
     */
    fun opensAtOnce(otherProfile: Boolean, needsReading: Boolean): Boolean = !otherProfile && !needsReading
}
