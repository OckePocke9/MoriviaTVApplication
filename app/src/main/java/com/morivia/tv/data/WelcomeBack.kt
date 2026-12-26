package com.morivia.tv.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.edit
import com.morivia.tv.AppGraph

/**
 * Which profiles were on the account when this TV signed in (395): their first page says "Welcome back", a profile made
 * later (also the first one after a sign-up) is greeted with "Welcome". Kept on this TV, so a restart changes nothing,
 * and forgotten at sign out. It only watches the session and the profile list; signing in and out know nothing of it.
 */
class WelcomeBack(context: Context) {
    private val prefs = context.getSharedPreferences("morivia_welcome", Context.MODE_PRIVATE)

    /** The profiles that were there; null until the account's first list is here. */
    private var back by mutableStateOf(prefs.getStringSet(KEY_BACK, null)?.toSet())

    fun isBack(profileId: String?): Boolean = profileId != null && back?.contains(profileId) == true

    /** Follows the session from the start of the app to its end. */
    suspend fun follow(graph: AppGraph) {
        // Signed in already when the app started, as after an update from a build without this.
        var atStart = graph.session.mode == SessionMode.ACCOUNT
        if (atStart && back == null && graph.profiles.profiles.isNotEmpty()) keep(graph.profiles.profiles.map { it.id }.toSet())
        var wasReady = false
        /** Made on this TV before the account's list was here. */
        val made = HashSet<String>()
        snapshotFlow { Triple(graph.session.mode == SessionMode.ACCOUNT, graph.connectedReady, graph.profiles.profiles.map { it.id }) }
            .collect { (account, ready, ids) ->
                // Signed out, or a new sign-in has begun: what was known is not this session's.
                if (!account || (wasReady && !ready)) {
                    atStart = false
                    made.clear()
                    forget()
                }
                wasReady = account && ready
                if (!account || back != null) return@collect
                val (known, own) = ids.partition { graph.sync.numberOf(it) != null }
                made += own
                firstList(known - made, ready, atStart, answered = graph.signedUpNumbers || !graph.sync.failed)?.let(::keep)
            }
    }

    private fun keep(ids: Set<String>) {
        back = ids
        prefs.edit { putStringSet(KEY_BACK, ids) }
    }

    private fun forget() {
        if (back == null) return
        back = null
        prefs.edit { remove(KEY_BACK) }
    }

    companion object {
        private const val KEY_BACK = "back"

        /**
         * The profiles that were there at sign-in, or null while that is not known yet. [onAccount]: the ones the account
         * has. [ready]: the list was asked for after a sign-in. [atStart]: the app started signed in, so an empty list
         * says nothing until it was asked for. [answered]: the account gave the list, so an empty one is truly empty.
         */
        fun firstList(onAccount: Collection<String>, ready: Boolean, atStart: Boolean, answered: Boolean): Set<String>? = when {
            !ready && !atStart -> null
            onAccount.isNotEmpty() -> onAccount.toSet()
            ready && answered -> emptySet()
            else -> null
        }
    }
}
