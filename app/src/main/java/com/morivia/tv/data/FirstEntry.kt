package com.morivia.tv.data

/**
 * The first time a profile is opened on this TV (385, the owner's order): Loading, then that profile's numbers (with
 * an account), then Essential or Advanced, then Home. Each profile has it once after every sign-in, sign-up or
 * Without an account, and a profile made later has it at its first opening.
 */
object FirstEntry {
    /** The loading screen waits at most this long for Home; after it Home opens with what has come (385; was 15 s). */
    const val HOME_READY_MS = 5_000L

    /** True while [profileId] has not had its first-time pages since the last sign-in. */
    fun pending(profileId: String?, done: Set<String>): Boolean = profileId != null && profileId !in done

    /**
     * Once, at the first start of 385: every profile on this TV that already has its Essential / Advanced choice
     * counts as done, so nothing changes by itself on a TV in use. When the question was still to come after a
     * sign-in ([asking], the 383 flag) nothing is marked: it comes as it would have.
     */
    fun seeded(asking: Boolean, withChoice: Collection<String>, done: Set<String>): Set<String> =
        if (asking) done else done + withChoice

    /** The numbers page: only with an account, and only in the first-time pages. */
    fun showsNumbers(account: Boolean, firstTime: Boolean): Boolean = account && firstTime

    /**
     * Whether the guest's profiles are only the one made in this visit ([madeNow]), exactly as it was made and with
     * nothing saved in it: then leaving by the start menu loses nothing (395).
     */
    fun untouchedGuest(profiles: List<Profile>, madeNow: Profile?, somethingSaved: (String) -> Boolean): Boolean {
        val only = profiles.singleOrNull() ?: return false
        return only == madeNow && !only.locked && !somethingSaved(only.id)
    }

    /**
     * One profile's numbers from the account's overview: null when the account could not be asked (dashes stay); a
     * profile the account has nothing for yet shows zeros.
     */
    fun countsFor(overview: Map<String, AccountSync.ProfileCounts>?, profileId: String): AccountSync.ProfileCounts? =
        overview?.let { it[profileId] ?: ZERO }

    /**
     * Hours watched on the numbers page (389): the hours counted on this TV; 0 once the account has answered and there is
     * truly nothing to count (nothing watched there or here, no service connected); else null, a dash, until counted.
     */
    fun hoursShown(counted: Int?, accountWatched: Int?, watchedHere: Int, anyService: Boolean): Int? =
        counted ?: if (accountWatched == 0 && watchedHere == 0 && !anyService) 0 else null

    /** Settings > Account's Total row: the sums over every profile shown. */
    fun total(counts: Collection<AccountSync.ProfileCounts>): AccountSync.ProfileCounts = AccountSync.ProfileCounts(
        addons = counts.sumOf { it.addons },
        plugins = counts.sumOf { it.plugins },
        library = counts.sumOf { it.library },
        progress = counts.sumOf { it.progress },
        watched = counts.sumOf { it.watched },
    )

    val ZERO = AccountSync.ProfileCounts(0, 0, 0, 0, 0)
}
