package com.morivia.tv.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * The plugins, Collections and media servers a profile 2–6 keeps for itself (382), one document per profile and kind
 * in `profile_data`, in the same form as the account's shared row of that kind ([SharedSync]). Only the kinds a profile
 * keeps of its own go up and come back; the first profile's stay in the account's shared rows. The newer side wins,
 * as there. What is in a document is never logged: media servers can hold sign-ins.
 */
class ProfileDataSync(
    private val context: Context,
    private val account: AccountStore,
    private val profiles: ProfileStore,
    private val scope: CoroutineScope,
    private val clientId: () -> String,
) {
    /** The account's number (1–6) for a profile on this TV, or null when it has none yet. */
    var numberOf: (String) -> Int? = { null }

    /** Called on the main thread with the profile and kind whose document came from the account. */
    var applied: (String, OwnData) -> Unit = { _, _ -> }

    private val marks = SyncMarks(context.getSharedPreferences("morivia_sync", Context.MODE_PRIVATE), "own_data_changed_", "own_data_seen_")
    private val lock = Mutex()
    private var applying = false
    private var pushJob: Job? = null
    private var watched: Map<SharedPreferences, Pair<String, OwnData>> = emptyMap()

    // Kept as a field: SharedPreferences holds its listeners weakly.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, _ ->
        if (applying) return@OnSharedPreferenceChangeListener
        val (id, kind) = watched[prefs] ?: return@OnSharedPreferenceChangeListener
        if (!profiles.ownsData(id, kind)) return@OnSharedPreferenceChangeListener
        marks.changed(markOf(id, kind))
        schedulePush()
    }

    /** Follows the own files of every profile but the first; called whenever profiles are loaded or changed. */
    fun watch() {
        watched.keys.forEach { it.unregisterOnSharedPreferenceChangeListener(listener) }
        val first = profiles.primaryId
        watched = profiles.profiles.filter { it.id != first }.flatMap { profile ->
            OwnData.entries.map { kind -> fileOf(profile.id, kind) to (profile.id to kind) }
        }.toMap()
        watched.keys.forEach { it.registerOnSharedPreferenceChangeListener(listener) }
    }

    private fun fileOf(id: String, kind: OwnData) = context.getSharedPreferences(kind.file + id, Context.MODE_PRIVATE)

    /** Forgets what this TV and the account last agreed on, at every sign-in and sign-out. */
    fun newSession() {
        pushJob?.cancel()
        marks.forgetAll()
    }

    /** A profile now keeps [kind] of its own: its document is brought up to date at once (382). */
    fun ownChanged() {
        if (!account.signedIn) return
        scope.launch { runCatching { sync() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it } }
    }

    /** A profile's own list was just copied from the first profile's (385): it goes to the account with the next sync. */
    fun markChanged(profileId: String, kind: OwnData) = marks.changed(markOf(profileId, kind))

    private fun schedulePush() {
        if (!account.signedIn) return
        pushJob?.cancel()
        pushJob = scope.launch {
            delay(PUSH_AFTER_MS)
            runCatching { sync() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
    }

    /** Whether a change here was not taken by the account although its moment has come (395). */
    fun waits(): Boolean = pushJob?.isActive != true && marks.unsent { numberOf(it.substringAfterLast('_')) != null }

    /** Before Sign out (395): a change still waiting its moment, or not taken by the account before, goes now. */
    suspend fun sendLast() {
        if (pushJob?.isActive != true && !marks.unsent()) return
        pushJob?.cancel()
        sync()
    }

    /** Brings both sides up to date for every list a profile keeps of its own. */
    suspend fun sync() {
        if (!account.signedIn) return
        lock.withLock {
            val rows = JSONArray(account.userRpc("sync_pull_profile_data"))
            val remote = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
                .associateBy { it.optInt("profile_index") to it.optString("kind") }
            val first = profiles.primaryId
            for (profile in profiles.profiles.toList()) {
                if (profile.id == first) continue
                val n = numberOf(profile.id)?.takeIf { it in 2..6 } ?: continue
                for (kind in OwnData.entries) {
                    if (!profiles.ownsData(profile.id, kind)) continue
                    val prefs = fileOf(profile.id, kind)
                    val theirs = remote[n to kind.key]
                    val theirAt = theirs?.let { ProfileSettingsSync.accountTime(it.optString("updated_at")) } ?: 0L
                    val mark = markOf(profile.id, kind)
                    marks.found(mark, theirs?.optJSONObject("data"), theirAt)
                    // Read before the values: a change that comes after them moves it.
                    val changedAt = marks.changedAt(mark)
                    val mine = encodeValues(prefs.all) { true }
                    val theirsHold = theirs?.optJSONObject("data")?.let { decodeValues(it) { true }.isNotEmpty() } == true
                    when (sharedStep(theirs != null, theirAt, marks.seenAt(mark), changedAt, mine.length() == 0, theirsHold)) {
                        SharedStep.Nothing -> Unit
                        SharedStep.Take -> {
                            val data = theirs?.optJSONObject("data") ?: mine // Not a row this app can read: what is here stays.
                            if (data.toString() != mine.toString()) {
                                applying = true
                                try { take(prefs, data) } finally { applying = false }
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { applied(profile.id, kind) }
                            }
                            marks.taken(mark, theirAt)
                        }
                        SharedStep.Send -> try {
                            marks.sending(mark, mine, changedAt)
                            val answer = OwnWrites.around {
                                account.userRpc(
                                    "sync_push_profile_data",
                                    JSONObject().put("p_profile_index", n).put("p_kind", kind.key).put("p_data", mine)
                                        .put("p_origin_client_id", clientId()),
                                )
                            }
                            val at = ProfileSettingsSync.accountTime(answer.trim().trim('"')).takeIf { it > 0 } ?: System.currentTimeMillis()
                            marks.sent(mark, at)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Only the kind, never what is in it.
                            android.util.Log.w("MoriviaSync", "Own ${kind.key} not on the account yet: ${e.javaClass.simpleName}")
                        }
                    }
                }
            }
        }
    }

    /** A deleted profile's marks go with it; the account removes its documents with the profile. */
    fun forget(profileId: String) = OwnData.entries.forEach { marks.forget(markOf(profileId, it)) }

    private fun markOf(id: String, kind: OwnData) = kind.key + "_" + id

    private fun take(prefs: SharedPreferences, data: JSONObject) {
        prefs.edit(commit = true) {
            clear()
            for ((key, value) in decodeValues(data) { true }) {
                @Suppress("UNCHECKED_CAST")
                when (value) {
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                    is Long -> putLong(key, value)
                    is Float -> putFloat(key, value)
                    is String -> putString(key, value)
                    is Set<*> -> putStringSet(key, value as Set<String>)
                }
            }
        }
    }

    private companion object {
        const val PUSH_AFTER_MS = 2_000L
    }
}
