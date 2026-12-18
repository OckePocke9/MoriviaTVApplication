package com.morivia.tv.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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
 * What every profile shares goes to the account and comes back on every TV: the first profile's
 * settings, plugin repositories, collections and media servers (with their sign-ins: the user's
 * choice, 2026-12-09), and the Essential/Advanced choice. The newest change
 * wins, kind by kind. Also keeps this TV on the account's list of connected TVs.
 *
 * Kept out: the keys of integrations (each profile can have its own login), sound delays per output
 * (they belong to this TV's speakers) and caches of the last links and release groups.
 */
class SharedSync(
    private val context: Context,
    private val account: AccountStore,
    private val profiles: ProfileStore,
    private val scope: CoroutineScope,
) {
    /** Called on the main thread after the account's copy of a kind was put on this TV. */
    var applied: (Kind) -> Unit = {}

    enum class Kind(val key: String) { SETTINGS("settings"), PLUGINS("plugins"), COLLECTIONS("collections"), EXPERIENCE("experience"), MEDIA("media_servers") }

    private val state = context.getSharedPreferences("morivia_sync", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private var applying = false
    private var pushJob: Job? = null
    private var watched: Map<Kind, SharedPreferences> = emptyMap()

    // Kept as a field: SharedPreferences holds its listeners weakly.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (applying) return@OnSharedPreferenceChangeListener
        val kind = watched.entries.firstOrNull { it.value === prefs }?.key ?: return@OnSharedPreferenceChangeListener
        if (key != null && !shared(kind, key)) return@OnSharedPreferenceChangeListener
        state.edit { putLong(changedKey(kind), System.currentTimeMillis()) }
        schedulePush()
    }

    private fun fileOf(kind: Kind): String? {
        val first = profiles.primaryId ?: return null
        return when (kind) {
            Kind.SETTINGS -> "morivia_settings_$first"
            Kind.PLUGINS -> "morivia_plugins_$first"
            Kind.COLLECTIONS -> "morivia_collections_$first"
            Kind.EXPERIENCE -> "morivia_experience"
            Kind.MEDIA -> "morivia_media_$first"
        }
    }

    /**
     * Forgets what this TV and the account last agreed on, at every sign-in and sign-out. The first sync after a
     * sign-in then always takes the account's copy: what this TV happens to hold never goes over the account's.
     */
    fun newSession() {
        pushJob?.cancel()
        state.edit { state.all.keys.filter { it.startsWith("data_changed_") || it.startsWith("data_seen_") }.forEach { remove(it) } }
    }

    /** Follows the first profile's files; called whenever profiles are loaded or changed. */
    fun watch() {
        watched.values.forEach { it.unregisterOnSharedPreferenceChangeListener(listener) }
        watched = Kind.entries.mapNotNull { kind ->
            fileOf(kind)?.let { kind to context.getSharedPreferences(it, Context.MODE_PRIVATE) }
        }.toMap()
        watched.values.forEach { it.registerOnSharedPreferenceChangeListener(listener) }
    }

    private fun shared(kind: Kind, key: String): Boolean =
        kind != Kind.SETTINGS || (key !in PRIVATE_KEYS && PRIVATE_PREFIXES.none { key.startsWith(it) })

    private fun changedKey(kind: Kind) = "data_changed_${kind.key}"
    private fun seenKey(kind: Kind) = "data_seen_${kind.key}"

    private fun schedulePush() {
        if (!account.signedIn) return
        pushJob?.cancel()
        pushJob = scope.launch {
            delay(PUSH_AFTER_MS)
            runCatching { sync() }
        }
    }

    /** Brings both sides up to date: the newer copy of each kind wins. */
    suspend fun sync() {
        if (!account.signedIn) return
        val user = account.userId ?: return
        lock.withLock {
            val rows = JSONArray(account.userGet("/rest/v1/account_data?user_id=eq.$user&select=kind,data,updated_at"))
            val remote = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.associateBy { it.optString("kind") }
            for (kind in Kind.entries) {
                val file = fileOf(kind) ?: continue
                val prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE)
                val theirs = remote[kind.key]
                val theirAt = theirs?.optLong("updated_at") ?: 0L
                val changedAt = state.getLong(changedKey(kind), 0L)
                val seenAt = state.getLong(seenKey(kind), 0L)
                val step = sharedStep(theirs != null, theirAt, seenAt, changedAt, encode(kind, prefs).length() == 0)
                when (step) {
                    SharedStep.Nothing -> Unit
                    // Changed on another TV or the site since this TV last agreed with the account, or the first sync
                    // since signing in: the account's copy comes here.
                    SharedStep.Take -> {
                        theirs ?: continue
                        val data = theirs.optJSONObject("data") ?: JSONObject()
                        if (data.toString() != encode(kind, prefs).toString()) {
                            applying = true
                            try { decode(kind, prefs, data) } finally { applying = false }
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { applied(kind) }
                        }
                        state.edit { putLong(seenKey(kind), theirAt).putLong(changedKey(kind), theirAt) }
                    }
                    // Changed here since: the account follows. The account had nothing yet: this TV's copy goes up.
                    SharedStep.Send -> {
                        val at = changedAt.takeIf { it > 0 } ?: System.currentTimeMillis()
                        val body = JSONObject().put("kind", kind.key).put("data", encode(kind, prefs)).put("updated_at", at)
                        account.userSend("POST", "/rest/v1/account_data?on_conflict=user_id,kind", JSONArray().put(body).toString(), "resolution=merge-duplicates,return=minimal")
                        state.edit { putLong(seenKey(kind), at).putLong(changedKey(kind), at) }
                    }
                }
            }
        }
    }

    // ---- Files to and from JSON ----

    private fun encode(kind: Kind, prefs: SharedPreferences): JSONObject {
        val out = JSONObject()
        for ((key, value) in prefs.all.toSortedMap()) {
            if (!shared(kind, key) || value == null) continue
            val typed = when (value) {
                is Boolean -> JSONObject().put("t", "b").put("v", value)
                is Int -> JSONObject().put("t", "i").put("v", value)
                is Long -> JSONObject().put("t", "l").put("v", value)
                is Float -> JSONObject().put("t", "f").put("v", value.toDouble())
                is String -> JSONObject().put("t", "s").put("v", value)
                is Set<*> -> JSONObject().put("t", "ss").put("v", JSONArray(value.filterIsInstance<String>().sorted()))
                else -> continue
            }
            out.put(key, typed)
        }
        return out
    }

    private fun decode(kind: Kind, prefs: SharedPreferences, data: JSONObject) {
        prefs.edit(commit = true) {
            // What is not shared stays as it is on this TV.
            prefs.all.keys.filter { shared(kind, it) }.forEach { remove(it) }
            for (key in data.keys()) {
                if (!shared(kind, key)) continue
                val o = data.optJSONObject(key) ?: continue
                when (o.optString("t")) {
                    "b" -> putBoolean(key, o.optBoolean("v"))
                    "i" -> putInt(key, o.optInt("v"))
                    "l" -> putLong(key, o.optLong("v"))
                    "f" -> putFloat(key, o.optDouble("v").toFloat())
                    "s" -> putString(key, o.optString("v"))
                    "ss" -> {
                        val array = o.optJSONArray("v") ?: JSONArray()
                        putStringSet(key, (0 until array.length()).map { array.optString(it) }.toSet())
                    }
                }
            }
        }
    }

    private companion object {
        const val PUSH_AFTER_MS = 2_000L
        val PRIVATE_KEYS = setOf("anime_skip_id", "introdb_key", "last_links", "poster_pattern")
        val PRIVATE_PREFIXES = listOf("binge_", "audio_delay_")
    }
}

internal enum class SharedStep { Nothing, Take, Send }

/**
 * What one kind's sync does. [seenAt] is 0 when this TV has not agreed with the account since signing in: then the
 * account's copy always wins, so a TV that has just signed in never sends what it happens to hold over the account's.
 */
internal fun sharedStep(theirsExist: Boolean, theirAt: Long, seenAt: Long, changedAt: Long, localEmpty: Boolean): SharedStep = when {
    theirsExist && seenAt == 0L -> SharedStep.Take
    theirsExist && theirAt > seenAt && theirAt >= changedAt -> SharedStep.Take
    theirsExist && changedAt > theirAt -> SharedStep.Send
    !theirsExist && !localEmpty -> SharedStep.Send
    else -> SharedStep.Nothing
}
