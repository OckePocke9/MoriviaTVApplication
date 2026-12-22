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
 * The settings of profiles 2–6 on the account, one row each in `profile_settings` (379). The first profile's settings
 * stay in the account's settings row ([SharedSync]), which morivia.app reads and edits. The newer side wins, as there:
 * a row changed elsewhere since this TV last saw it comes here; a file changed here since goes up; a profile with no
 * row yet sends its settings once (on its first run they are a copy of the first profile's, see [OwnSettings]).
 */
class ProfileSettingsSync(
    private val context: Context,
    private val account: AccountStore,
    private val profiles: ProfileStore,
    private val scope: CoroutineScope,
    private val clientId: () -> String,
) {
    /** The account's number (1–6) for a profile on this TV, or null when it has none yet. */
    var numberOf: (String) -> Int? = { null }

    /** Called on the main thread with the profile whose settings came from the account. */
    var applied: (String) -> Unit = {}

    private val state = context.getSharedPreferences("morivia_sync", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private var applying = false
    private var pushJob: Job? = null
    private var watched: Map<String, SharedPreferences> = emptyMap()

    // Kept as a field: SharedPreferences holds its listeners weakly.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (applying) return@OnSharedPreferenceChangeListener
        val id = watched.entries.firstOrNull { it.value === prefs }?.key ?: return@OnSharedPreferenceChangeListener
        if (key != null && !ownRowSetting(key)) return@OnSharedPreferenceChangeListener
        state.edit { putLong(changedKey(id), System.currentTimeMillis()) }
        schedulePush()
    }

    /** Follows the settings files of every profile but the first; called whenever profiles are loaded or changed. */
    fun watch() {
        watched.values.forEach { it.unregisterOnSharedPreferenceChangeListener(listener) }
        val first = profiles.primaryId
        watched = profiles.profiles.filter { it.id != first }
            .associate { it.id to context.getSharedPreferences("morivia_settings_${it.id}", Context.MODE_PRIVATE) }
        watched.values.forEach { it.registerOnSharedPreferenceChangeListener(listener) }
    }

    /** Forgets what this TV and the account last agreed on, at every sign-in and sign-out. */
    fun newSession() {
        pushJob?.cancel()
        state.edit { state.all.keys.filter { it.startsWith(PREFIX_CHANGED) || it.startsWith(PREFIX_SEEN) }.forEach { remove(it) } }
    }

    private fun schedulePush() {
        if (!account.signedIn) return
        pushJob?.cancel()
        pushJob = scope.launch {
            delay(PUSH_AFTER_MS)
            runCatching { sync() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
    }

    /** Brings both sides up to date for every profile but the first. */
    suspend fun sync() {
        if (!account.signedIn) return
        lock.withLock {
            val rows = JSONArray(account.userRpc("sync_pull_profile_settings"))
            val remote = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.associateBy { it.optInt("profile_index") }
            val first = profiles.primaryId
            for (profile in profiles.profiles.toList()) {
                if (profile.id == first) continue
                val n = numberOf(profile.id)?.takeIf { it in 2..6 } ?: continue
                // A profile opened since 379 has its own file; one never opened yet starts as the first profile's.
                OwnSettings.ensure(context, profile.id, first)
                val prefs = context.getSharedPreferences("morivia_settings_${profile.id}", Context.MODE_PRIVATE)
                val theirs = remote[n]
                val theirAt = theirs?.let { accountTime(it.optString("updated_at")) } ?: 0L
                val changedAt = state.getLong(changedKey(profile.id), 0L)
                val seenAt = state.getLong(seenKey(profile.id), 0L)
                val mine = encodeOwnRow(prefs.all)
                when (sharedStep(theirs != null, theirAt, seenAt, changedAt, mine.length() == 0)) {
                    SharedStep.Nothing -> Unit
                    SharedStep.Take -> {
                        val data = theirs?.optJSONObject("data") ?: JSONObject()
                        if (data.toString() != mine.toString()) {
                            applying = true
                            try { decodeOwnRow(prefs, data) } finally { applying = false }
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { applied(profile.id) }
                        }
                        state.edit { putLong(seenKey(profile.id), theirAt).putLong(changedKey(profile.id), theirAt) }
                    }
                    SharedStep.Send -> {
                        val answer = OwnWrites.around {
                            account.userRpc(
                                "sync_push_profile_settings",
                                JSONObject().put("p_profile_index", n).put("p_data", mine).put("p_origin_client_id", clientId()),
                            )
                        }
                        val at = accountTime(answer.trim().trim('"')).takeIf { it > 0 } ?: System.currentTimeMillis()
                        state.edit { putLong(seenKey(profile.id), at).putLong(changedKey(profile.id), at) }
                    }
                }
            }
        }
    }

    /** A deleted profile's marks go with it; the account removes its row with the profile. */
    fun forget(profileId: String) {
        state.edit { remove(changedKey(profileId)).remove(seenKey(profileId)) }
    }

    private fun changedKey(id: String) = PREFIX_CHANGED + id
    private fun seenKey(id: String) = PREFIX_SEEN + id

    private fun decodeOwnRow(prefs: SharedPreferences, data: JSONObject) {
        prefs.edit(commit = true) {
            // What never goes to the account (keys, Live TV sources, private ones) stays as it is on this TV.
            prefs.all.keys.filter(::ownRowSetting).forEach { remove(it) }
            for ((key, value) in decodeValues(data, ::ownRowSetting)) {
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

    companion object {
        private const val PUSH_AFTER_MS = 2_000L
        private const val PREFIX_CHANGED = "own_settings_changed_"
        private const val PREFIX_SEEN = "own_settings_seen_"

        /** Whether a setting of a profile 2–6 goes to its row: as the first profile's, but no keys and no Live TV. */
        fun ownRowSetting(key: String): Boolean =
            sharedSetting(key) && key !in OwnSettings.KEY_ENTRIES && !key.startsWith("live_")

        /** A profile's settings file as its row keeps it. */
        fun encodeOwnRow(values: Map<String, Any?>): JSONObject {
            val order = (values[BINGE_ORDER] as? String).orEmpty().split('\n').filter { it.isNotEmpty() }
            val binge = cappedBinge(values.keys.filter { it.startsWith("binge_") }, order)
            return encodeValues(values) { key -> ownRowSetting(key) && (!key.startsWith("binge_") || key in binge) }
        }

        /** The account's time stamp (ISO 8601) in milliseconds, or 0 when it cannot be read. */
        fun accountTime(text: String): Long = runCatching {
            // Read by hand: java.time needs Android 8, and the app runs from Android 7.
            val m = Regex("""^(\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}:\d{2})(?:\.(\d+))?(Z|[+-]\d{2}(?::?\d{2})?)$""").matchEntire(text.trim())!!
            val format = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            val base = format.parse(m.groupValues[1].replace('T', ' '))!!.time
            val millis = m.groupValues[2].padEnd(3, '0').take(3).toLong()
            val zone = m.groupValues[3]
            val offset = if (zone == "Z") 0L else {
                val digits = zone.drop(1).replace(":", "")
                val minutes = digits.take(2).toLong() * 60 + digits.drop(2).ifEmpty { "0" }.toLong()
                (if (zone[0] == '-') -1 else 1) * minutes * 60_000L
            }
            base + millis - offset
        }.getOrDefault(0L)
    }
}
