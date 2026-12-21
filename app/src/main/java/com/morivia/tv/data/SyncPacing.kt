package com.morivia.tv.data

/**
 * When the account is fetched while no live channel is open, the way Nuvio TV paces its sync: everything when a
 * profile is entered; what is watched and the library when the app comes to the front or the viewer moves to another
 * page (at most every two minutes) and every fifteen minutes while the app stays in front; add-ons, profiles and
 * settings again when the app comes back after fifteen minutes; Sync now at most every half minute. Nothing while the
 * app is in the background, and nothing on its own while something plays. Times are the device's uptime clock.
 * Each answer that says yes also counts as done, so a failure waits as long as a success before the next try.
 */
class SyncPacing {
    /** Whether the app is in front. */
    var inFront = false

    /** Whether a film or episode is playing. */
    var playing = false

    private var key: String? = null
    private var allAt = NEVER
    private var watchAt = NEVER
    private var forcedAt = NEVER

    /** Another account or profile: its first fetch is not held back by the last one's. */
    private fun follow(profile: String) {
        if (key == profile) return
        key = profile
        allAt = NEVER
        watchAt = NEVER
        forcedAt = NEVER
    }

    /** A profile was entered: everything is fetched, unless it was a moment ago. */
    fun entry(profile: String, now: Long): Boolean {
        follow(profile)
        if (now - allAt < ENTRY_GAP_MS) return false
        allAt = now
        watchAt = now
        return true
    }

    /** Sync now, or a sign-in: everything, at most every half minute. */
    fun forced(profile: String, now: Long): Boolean {
        follow(profile)
        if (now - forcedAt < FORCED_GAP_MS) return false
        forcedAt = now
        allAt = now
        watchAt = now
        return true
    }

    /** Back in front: everything when the last full fetch is fifteen minutes old. */
    fun panel(profile: String, now: Long): Boolean {
        follow(profile)
        if (allAt == NEVER || !inFront || playing || now - allAt < PANEL_GAP_MS) return false
        allAt = now
        watchAt = now
        return true
    }

    /** Back in front or another page: what is watched and the library, at most every two minutes. */
    fun activity(profile: String, now: Long): Boolean = watch(profile, now, ACTIVITY_GAP_MS)

    /** The fifteen-minute look while the app stays in front. */
    fun periodic(profile: String, now: Long): Boolean = watch(profile, now, 0L)

    private fun watch(profile: String, now: Long, gap: Long): Boolean {
        follow(profile)
        // Nothing before the profile's first fetch, which brings all of it.
        if (allAt == NEVER || !inFront || playing || now - watchAt < gap) return false
        watchAt = now
        return true
    }

    companion object {
        private const val NEVER = -(1L shl 40)
        const val ACTIVITY_GAP_MS = 2 * 60_000L
        const val ACTIVITY_DELAY_MS = 2_500L
        const val PANEL_GAP_MS = 15 * 60_000L
        const val PERIODIC_MS = 15 * 60_000L
        const val FORCED_GAP_MS = 30_000L
        /** Entering the same profile again within this time fetches nothing new. */
        const val ENTRY_GAP_MS = 5 * 60_000L
    }
}
