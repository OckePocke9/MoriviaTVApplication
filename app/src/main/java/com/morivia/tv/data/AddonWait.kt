package com.morivia.tv.data

/**
 * How long the loading screen waits for the account's add-on list before Home is built.
 *
 * As Nuvio TV, entering a profile does not wait for the account: a TV that already has the account's list builds
 * Home from it at once, and the fetch that follows rebuilds Home only if the list really changed. Only the first
 * entry on this TV (just signed in or signed up, a new TV) waits a moment for it, so Home does not first open empty.
 */
object AddonWait {
    /** At most this long on the first entry; offline, Home then opens on what the TV has. */
    const val FIRST_ENTRY_MS = 3_000L

    fun forEntry(signedIn: Boolean, listHere: Boolean): Long =
        if (signedIn && !listHere) FIRST_ENTRY_MS else 0L
}
