package com.morivia.tv.data

/**
 * When the account's profile list was last read and put on this TV (395), so that Who's watching opened again a moment
 * later, or a profile entered from it, does not read the very same list once more. Kept in memory only.
 */
class ProfileListMemory {
    private var account: String? = null
    private var at: Long? = null
    private var whole = false

    /** The profiles' numbers on the account in that list. */
    var numbers: Set<Int> = emptySet()
        private set

    /** A read begins: until it is [applied] nothing counts as read. */
    fun begin() {
        at = null
        whole = true
    }

    /** The list of [account] is on this TV, at [now] by the clock since the TV started. Not when a part of it [failed]. */
    fun applied(account: String?, numbers: Set<Int>, now: Long) {
        if (!whole || account == null) return
        this.account = account
        this.numbers = numbers
        at = now
    }

    /** Something did not reach the account, or the account was left: the next read is a real one. */
    fun failed() {
        at = null
        whole = false
    }

    fun recent(account: String?, now: Long): Boolean {
        val read = at ?: return false
        return account != null && account == this.account && now - read in 0 until RECENT_MS
    }

    companion object {
        const val RECENT_MS = 10_000L
    }
}
