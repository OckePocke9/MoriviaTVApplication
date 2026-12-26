package com.morivia.tv.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.morivia.tv.data.ProfileChoices.Group
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Every profile's service choices ([ProfileChoices]) on the account, one document each (395), the first profile's too.
 * The newer side wins, as for the other rows: after a sign-in the account's document comes here, a choice made here goes
 * up a moment later, and an account without a document takes this TV's once. Sign-ins and keys stay on each TV.
 */
class ProfileChoicesSync(
    private val context: Context,
    private val account: AccountStore,
    private val profiles: ProfileStore,
    private val scope: CoroutineScope,
    private val clientId: () -> String,
) {
    /** The account's number (1–6) for a profile on this TV, or null when it has none yet. */
    var numberOf: (String) -> Int? = { null }

    /** Whose file a profile uses for a group: its own, or the first profile's while it uses that one's login. */
    var ownerOf: (String, Group) -> String = { id, _ -> id }

    /** Called on the main thread with the profile whose choices came from the account, and the groups that changed. */
    var applied: (String, Set<Group>) -> Unit = { _, _ -> }

    private val marks = SyncMarks(context.getSharedPreferences("morivia_sync", Context.MODE_PRIVATE), "choices_changed_", "choices_seen_")
    private val lock = Mutex()
    private var applying = false
    private var pushJob: Job? = null
    private var watched: Map<SharedPreferences, Pair<String, Group>> = emptyMap()

    // Kept as a field: SharedPreferences holds its listeners weakly. A file emptied as a whole (no key) is a profile
    // being cleared from this TV, never a choice.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (applying || key == null) return@OnSharedPreferenceChangeListener
        val (id, group) = watched[prefs] ?: return@OnSharedPreferenceChangeListener
        if (key !in group.kinds) return@OnSharedPreferenceChangeListener
        marks.changed(id)
        schedulePush()
    }

    fun fileOf(id: String, group: Group): SharedPreferences = context.getSharedPreferences(group.file + id, Context.MODE_PRIVATE)

    /** Follows the files of every profile; called whenever profiles are loaded or changed. */
    fun watch() {
        watched.keys.forEach { it.unregisterOnSharedPreferenceChangeListener(listener) }
        watched = profiles.profiles.flatMap { profile -> Group.entries.map { fileOf(profile.id, it) to (profile.id to it) } }.toMap()
        watched.keys.forEach { it.registerOnSharedPreferenceChangeListener(listener) }
    }

    /** Forgets what this TV and the account last agreed on, at every sign-in and sign-out. */
    fun newSession() {
        pushJob?.cancel()
        marks.forgetAll()
    }

    private fun schedulePush() {
        if (!account.signedIn) return
        pushJob?.cancel()
        pushJob = scope.launch {
            delay(PUSH_AFTER_MS)
            sync()
        }
    }

    /** Whether a change here was not taken by the account although its moment has come (395). */
    fun waits(): Boolean = pushJob?.isActive != true && marks.unsent { numberOf(it) != null }

    /** Before Sign out (395): a choice still waiting its moment, or not taken by the account before, goes now. */
    suspend fun sendLast() {
        if (pushJob?.isActive != true && !marks.unsent()) return
        pushJob?.cancel()
        sync()
    }

    /** Brings both sides up to date for every profile. What fails is tried again at the next fetch, and stops nothing else. */
    suspend fun sync() {
        if (!account.signedIn) return
        try {
            lock.withLock { syncAll() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never what is in a document.
            android.util.Log.w("MoriviaSync", "Service choices not synced: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun syncAll() {
        val rows = JSONArray(account.userRpc("sync_pull_profile_choices"))
        val remote = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.associateBy { it.optInt("profile_index") }
        for (profile in profiles.profiles.toList()) {
            val id = profile.id
            val n = numberOf(id)?.takeIf { it in 1..6 } ?: continue
            val own = Group.entries.filter { ownerOf(id, it) == id }
            val theirs = remote[n]
            val theirAt = theirs?.let { ProfileSettingsSync.accountTime(it.optString("updated_at")) } ?: 0L
            marks.found(id, theirs?.optJSONObject("data"), theirAt)
            // Read before the values: a change that comes after them moves it.
            val changedAt = marks.changedAt(id)
            val mine = ProfileChoices.document(own.associateWith { fileOf(id, it).all })
            val theirsHold = theirs?.optJSONObject("data")?.let { data -> own.any { ProfileChoices.decode(it, data)?.isNotEmpty() == true } } == true
            when (sharedStep(theirs != null, theirAt, marks.seenAt(id), changedAt, ProfileChoices.nothingChosen(mine), theirsHold)) {
                SharedStep.Nothing -> Unit
                SharedStep.Take -> {
                    val data = theirs?.optJSONObject("data") ?: JSONObject()
                    val changed = own.filterTo(LinkedHashSet()) { group ->
                        val values = ProfileChoices.decode(group, data) ?: return@filterTo false
                        if (ProfileChoices.encode(group, values).toString() == mine.optJSONObject(group.key)?.toString()) return@filterTo false
                        applying = true
                        try { fileOf(id, group).edit(commit = true) { ProfileChoices.write(this, group, values) } } finally { applying = false }
                        true
                    }
                    marks.taken(id, theirAt)
                    if (changed.isNotEmpty()) applied(id, changed)
                }
                SharedStep.Send -> {
                    marks.sending(id, mine, changedAt)
                    val answer = OwnWrites.around {
                        account.userRpc(
                            "sync_push_profile_choices",
                            JSONObject().put("p_profile_index", n).put("p_data", mine).put("p_origin_client_id", clientId()),
                        )
                    }
                    val at = ProfileSettingsSync.accountTime(answer.trim().trim('"')).takeIf { it > 0 } ?: System.currentTimeMillis()
                    marks.sent(id, at)
                }
            }
        }
    }

    /** A deleted profile's marks go with it; the account removes its document with the profile. */
    fun forget(profileId: String) = marks.forget(profileId)

    private companion object {
        const val PUSH_AFTER_MS = 2_000L
    }
}
