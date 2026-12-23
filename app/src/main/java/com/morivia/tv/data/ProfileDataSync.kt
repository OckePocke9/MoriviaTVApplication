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

    private val state = context.getSharedPreferences("morivia_sync", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private var applying = false
    private var pushJob: Job? = null
    private var watched: Map<SharedPreferences, Pair<String, OwnData>> = emptyMap()

    // Kept as a field: SharedPreferences holds its listeners weakly.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, _ ->
        if (applying) return@OnSharedPreferenceChangeListener
        val (id, kind) = watched[prefs] ?: return@OnSharedPreferenceChangeListener
        if (!profiles.ownsData(id, kind)) return@OnSharedPreferenceChangeListener
        state.edit { putLong(changedKey(id, kind), System.currentTimeMillis()) }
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
        state.edit { state.all.keys.filter { it.startsWith(PREFIX_CHANGED) || it.startsWith(PREFIX_SEEN) }.forEach { remove(it) } }
    }

    /** A profile now keeps [kind] of its own: its document is brought up to date at once (382). */
    fun ownChanged() {
        if (!account.signedIn) return
        scope.launch { runCatching { sync() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it } }
    }

    /** A profile's own list was just copied from the first profile's (385): it goes to the account with the next sync. */
    fun markChanged(profileId: String, kind: OwnData) {
        state.edit { putLong(changedKey(profileId, kind), System.currentTimeMillis()) }
    }

    private fun schedulePush() {
        if (!account.signedIn) return
        pushJob?.cancel()
        pushJob = scope.launch {
            delay(PUSH_AFTER_MS)
            runCatching { sync() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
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
                    val changedAt = state.getLong(changedKey(profile.id, kind), 0L)
                    val seenAt = state.getLong(seenKey(profile.id, kind), 0L)
                    val mine = encodeValues(prefs.all) { true }
                    when (sharedStep(theirs != null, theirAt, seenAt, changedAt, mine.length() == 0)) {
                        SharedStep.Nothing -> Unit
                        SharedStep.Take -> {
                            val data = theirs?.optJSONObject("data") ?: JSONObject()
                            if (data.toString() != mine.toString()) {
                                applying = true
                                try { take(prefs, data) } finally { applying = false }
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { applied(profile.id, kind) }
                            }
                            state.edit { putLong(seenKey(profile.id, kind), theirAt).putLong(changedKey(profile.id, kind), theirAt) }
                        }
                        SharedStep.Send -> try {
                            val answer = OwnWrites.around {
                                account.userRpc(
                                    "sync_push_profile_data",
                                    JSONObject().put("p_profile_index", n).put("p_kind", kind.key).put("p_data", mine)
                                        .put("p_origin_client_id", clientId()),
                                )
                            }
                            val at = ProfileSettingsSync.accountTime(answer.trim().trim('"')).takeIf { it > 0 } ?: System.currentTimeMillis()
                            state.edit { putLong(seenKey(profile.id, kind), at).putLong(changedKey(profile.id, kind), at) }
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
    fun forget(profileId: String) {
        state.edit { OwnData.entries.forEach { remove(changedKey(profileId, it)).remove(seenKey(profileId, it)) } }
    }

    private fun changedKey(id: String, kind: OwnData) = PREFIX_CHANGED + kind.key + "_" + id
    private fun seenKey(id: String, kind: OwnData) = PREFIX_SEEN + kind.key + "_" + id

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
        const val PREFIX_CHANGED = "own_data_changed_"
        const val PREFIX_SEEN = "own_data_seen_"
    }
}
