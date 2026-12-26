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
 * Since 369 the settings row also carries the poster address, sound delays, the release group per series (the
 * newest [BINGE_MAX]) and each profile's recent searches (the newest [SEARCH_MAX]): the first profile's at the top
 * of the row, the others' under [PROFILE_SECTIONS] by the account's profile number, so they all come back after
 * signing out. Kept out: the keys of integrations (they go with [KeySync]) and the last links, which can hold
 * links with a debrid service's token: they never leave this TV.
 */
class SharedSync(
    private val context: Context,
    private val account: AccountStore,
    private val profiles: ProfileStore,
    private val scope: CoroutineScope,
) {
    /** Called on the main thread after the account's copy of a kind was put on this TV. */
    var applied: (Kind) -> Unit = {}

    /** The account's number (1–6) for a profile on this TV, or null when it has none yet. */
    var numberOf: (String) -> Int? = { null }

    /** Whether the account holds this profile (395): until it holds the first one, its rows are neither read nor written for it. */
    var onAccount: (String) -> Boolean = { true }

    /** Whether this first profile was just made here (395, [NewFirst]): its own copies take the place of the account's rows. */
    var replacesRows: (String) -> Boolean = { false }

    /** Called once those copies are on the account. */
    var rowsReplaced: (String) -> Unit = {}

    /** Run with [newSession]: the other profiles' own settings start again too (379). */
    var alsoNewSession: () -> Unit = {}

    enum class Kind(val key: String) { SETTINGS("settings"), PLUGINS("plugins"), COLLECTIONS("collections"), EXPERIENCE("experience"), MEDIA("media_servers") }

    private val marks = SyncMarks(context.getSharedPreferences("morivia_sync", Context.MODE_PRIVATE), "data_changed_", "data_seen_")
    private val lock = Mutex()
    private var applying = false
    private var pushJob: Job? = null
    private var watched: Map<Kind, SharedPreferences> = emptyMap()

    // Kept as a field: SharedPreferences holds its listeners weakly.
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (applying) return@OnSharedPreferenceChangeListener
        // A profile's recent searches travel in the settings row.
        if (searches.any { it === prefs }) {
            if (key != null && key != SEARCH_RECENT) return@OnSharedPreferenceChangeListener
            marks.changed(Kind.SETTINGS.key)
            schedulePush()
            return@OnSharedPreferenceChangeListener
        }
        val kind = watched.entries.firstOrNull { it.value === prefs }?.key ?: return@OnSharedPreferenceChangeListener
        if (key != null && !shared(kind, key)) return@OnSharedPreferenceChangeListener
        marks.changed(kind.key)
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
        marks.forgetAll()
        alsoNewSession()
    }

    /** Another device made the account's first profile (395): the account's copies are its, and come here first. */
    fun firstElsewhere() {
        pushJob?.cancel()
        marks.forgetAll()
        watch()
    }

    /** Follows the first profile's files; called whenever profiles are loaded or changed. */
    fun watch() {
        // The first profile was deleted and the next one is first now (379): its own settings become the account's
        // settings row, so the account follows this TV instead of handing it the deleted profile's. The same for the
        // plugins, Collections and media servers it kept for itself (395).
        val first = profiles.primaryId
        if (watchedFirst != null && first != null && first != watchedFirst && profiles.profiles.none { it.id == watchedFirst }) {
            marks.changed(Kind.SETTINGS.key)
            OwnData.entries.filter { profiles.ownedDataBefore(first, it) }.forEach { marks.changed(it.key) }
            schedulePush()
        }
        watchedFirst = first
        watched.values.forEach { it.unregisterOnSharedPreferenceChangeListener(listener) }
        searches.forEach { it.unregisterOnSharedPreferenceChangeListener(listener) }
        watched = Kind.entries.mapNotNull { kind ->
            fileOf(kind)?.let { kind to context.getSharedPreferences(it, Context.MODE_PRIVATE) }
        }.toMap()
        searches = profiles.profiles.map { searchFile(it.id) }
        watched.values.forEach { it.registerOnSharedPreferenceChangeListener(listener) }
        searches.forEach { it.registerOnSharedPreferenceChangeListener(listener) }
    }

    /** The first profile when the files were last followed. */
    private var watchedFirst: String? = null

    /** Each profile's recent searches on this TV, followed so a new search goes to the account. */
    private var searches: List<SharedPreferences> = emptyList()

    private fun searchFile(profileId: String) = context.getSharedPreferences("morivia_search_$profileId", Context.MODE_PRIVATE)

    private fun shared(kind: Kind, key: String): Boolean = kind != Kind.SETTINGS || sharedSetting(key)

    private fun schedulePush() {
        if (!account.signedIn) return
        pushJob?.cancel()
        pushJob = scope.launch {
            delay(PUSH_AFTER_MS)
            runCatching { sync() }
        }
    }

    /** Whether a change here was not taken by the account although its moment has come (395). */
    fun waits(): Boolean = pushJob?.isActive != true && profiles.primaryId?.let { onAccount(it) && (replacesRows(it) || marks.unsent()) } == true

    /** Before Sign out (395): a change still waiting its moment, or not taken by the account before, goes now. */
    suspend fun sendLast() {
        val replacing = profiles.primaryId?.let(replacesRows) == true
        if (pushJob?.isActive != true && !marks.unsent() && !replacing) return
        pushJob?.cancel()
        sync()
    }

    /** Brings both sides up to date: the newer copy of each kind wins. */
    suspend fun sync() {
        if (!account.signedIn) return
        val user = account.userId ?: return
        lock.withLock {
            val first = profiles.primaryId ?: return@withLock
            if (!onAccount(first)) return@withLock
            val replacing = replacesRows(first)
            val rows = JSONArray(account.userGet("/rest/v1/account_data?user_id=eq.$user&select=kind,data,updated_at"))
            val remote = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.associateBy { it.optString("kind") }
            for (kind in Kind.entries) {
                val file = fileOf(kind) ?: continue
                val prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE)
                val theirs = remote[kind.key]
                val theirAt = theirs?.optLong("updated_at") ?: 0L
                marks.found(kind.key, theirs?.optJSONObject("data"), theirAt)
                // Read before the values: a change that comes after them moves it.
                val changedAt = marks.changedAt(kind.key)
                val mine = encode(kind, prefs)
                val theirsHold = theirs?.optJSONObject("data")?.let { decodeValues(it) { key -> shared(kind, key) }.isNotEmpty() } == true
                // What lies there is a deleted profile's: a first profile just made sends its own over it, empty or not.
                val step = if (replacing && kind != Kind.EXPERIENCE && theirs != null) SharedStep.Send
                else sharedStep(theirs != null, theirAt, marks.seenAt(kind.key), changedAt, mine.length() == 0, theirsHold)
                when (step) {
                    SharedStep.Nothing -> Unit
                    // Changed on another TV or the site since this TV last agreed with the account, or the first sync
                    // since signing in: the account's copy comes here.
                    SharedStep.Take -> {
                        theirs ?: continue
                        val data = theirs.optJSONObject("data") ?: mine // Not a row this app can read: what is here stays.
                        if (data.toString() != mine.toString()) {
                            applying = true
                            try { decode(kind, prefs, data) } finally { applying = false }
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { applied(kind) }
                        }
                        marks.taken(kind.key, theirAt)
                    }
                    // Changed here since: the account follows. The account had nothing yet: this TV's copy goes up.
                    SharedStep.Send -> {
                        val at = marks.sendTime(changedAt, theirAt)
                        val body = JSONObject().put("kind", kind.key).put("data", mine).put("updated_at", at)
                        OwnWrites.sends(OwnWrites.rowOf("account_data", body))
                        marks.sending(kind.key, mine, changedAt)
                        OwnWrites.around { account.userSend("POST", "/rest/v1/account_data?on_conflict=user_id,kind", JSONArray().put(body).toString(), "resolution=merge-duplicates,return=minimal") }
                        marks.sent(kind.key, at)
                    }
                }
            }
            if (replacing && profiles.primaryId == first) rowsReplaced(first)
        }
    }

    /**
     * At every sign-in, before Who's watching (the owner, build 376: Sign in and Sign up also ask Essential or Advanced):
     * the account's own choice comes to this TV; an account without one leaves this TV with none, so the choice is
     * asked after the profile is entered and then goes up to the account. No answer keeps this TV's choice as it is.
     */
    suspend fun takeExperienceAtSignIn() {
        val user = account.userId ?: return
        lock.withLock {
            val rows = JSONArray(account.userGet("/rest/v1/account_data?user_id=eq.$user&kind=eq.${Kind.EXPERIENCE.key}&select=data,updated_at"))
            val theirs = rows.optJSONObject(0)
            val prefs = context.getSharedPreferences("morivia_experience", Context.MODE_PRIVATE)
            applying = true
            try {
                if (theirs != null) decode(Kind.EXPERIENCE, prefs, theirs.optJSONObject("data") ?: JSONObject())
                else prefs.edit(commit = true) { clear() }
            } finally {
                applying = false
            }
            if (theirs != null) {
                marks.taken(Kind.EXPERIENCE.key, theirs.optLong("updated_at"))
            }
        }
    }

    // ---- Files to and from JSON ----

    private fun encode(kind: Kind, prefs: SharedPreferences): JSONObject {
        if (kind != Kind.SETTINGS) return encodeValues(prefs.all) { true }
        // Each profile's recent searches by its place on the account: the first profile is 1.
        val searches = HashMap<Int, String>()
        for (profile in profiles.profiles) {
            val n = placeOf(profile.id) ?: continue
            searches[n] = StoredValues(searchFile(profile.id)).getString(SEARCH_RECENT, null).orEmpty()
        }
        return settingsRow(prefs.all, searches)
    }

    /** 1 for the first profile, the account's number (2–6) for another, null while it has none. */
    private fun placeOf(profileId: String): Int? =
        if (profileId == profiles.primaryId) 1 else numberOf(profileId)?.takeIf { it in 2..6 }

    private fun decode(kind: Kind, prefs: SharedPreferences, data: JSONObject) {
        if (kind == Kind.SETTINGS) searchesIn(data)?.let(::takeSearches)
        // A row written before 369 never had the poster address, sound delays and release groups: those stay here.
        val older = kind == Kind.SETTINGS && !data.has(FORMAT_KEY)
        prefs.edit(commit = true) {
            // What is not shared stays as it is on this TV.
            prefs.all.keys.filter { shared(kind, it) && !(older && sharedSince369(it)) }.forEach { remove(it) }
            for ((key, value) in decodeValues(data) { shared(kind, it) }) {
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

    /** The account's recent searches go to each profile here, by its place on the account. */
    private fun takeSearches(searches: Map<Int, String>) {
        for (profile in profiles.profiles) {
            val n = placeOf(profile.id) ?: continue
            val kept = searches[n].orEmpty()
            searchFile(profile.id).edit(commit = true) {
                if (kept.isEmpty()) remove(SEARCH_RECENT) else putString(SEARCH_RECENT, kept)
            }
        }
    }

    companion object {
        private const val PUSH_AFTER_MS = 2_000L
    }
}

/** Where Search keeps a profile's recent searches in its own file (the same name as in [SearchModel]). */
internal const val SEARCH_RECENT = "recent"

/** A profile's recent searches in the settings row: the first profile's at the top, under this key. */
internal const val SEARCH_KEY = "search_history"

/** The other profiles' own parts of the settings row, by the account's profile number ("2" to "6"). */
internal const val PROFILE_SECTIONS = "@p"

/** The release group remembered per series: only this many of the newest go to the account. */
internal const val BINGE_MAX = 200

/** The order of the series with a remembered release group, newest last, as titles on lines. */
internal const val BINGE_ORDER = "recent_binge"

/** Recent searches kept on the account per profile. */
internal const val SEARCH_MAX = 20

/**
 * Settings that never leave this TV. The integrations' keys go with [KeySync]; the last links can hold a debrid
 * service's link with its token in it.
 */
internal val PRIVATE_SETTINGS = setOf("anime_skip_id", "introdb_key", "last_links")

/** Marks a settings row written since 369, which carries [sharedSince369] and the recent searches. */
internal const val FORMAT_KEY = "@f"
internal const val SETTINGS_FORMAT = 2

/** Whether a setting of the first profile goes to the account. */
internal fun sharedSetting(key: String): Boolean =
    key !in PRIVATE_SETTINGS && key != SEARCH_KEY && key != PROFILE_SECTIONS && key != FORMAT_KEY

/** The settings that stayed on the TV before 369. */
internal fun sharedSince369(key: String): Boolean =
    key == "poster_pattern" || key == BINGE_ORDER || key.startsWith("binge_") || key.startsWith("audio_delay_")

/** A settings file as the account keeps it: the private ones left out and only the newest [BINGE_MAX] release groups. */
internal fun encodeSettings(values: Map<String, Any?>): JSONObject {
    val order = (values[BINGE_ORDER] as? String).orEmpty().split('\n').filter { it.isNotEmpty() }
    val binge = cappedBinge(values.keys.filter { it.startsWith("binge_") }, order)
    return encodeValues(values) { key -> sharedSetting(key) && (!key.startsWith("binge_") || key in binge) }
}

/** The release groups that go to the account: the newest by [BINGE_ORDER] first, then the rest, [BINGE_MAX] in all. */
internal fun cappedBinge(keys: Collection<String>, order: List<String>, max: Int = BINGE_MAX): Set<String> {
    val present = keys.toSet()
    val newest = order.asReversed().map { "binge_$it" }.filter { it in present }.distinct()
    val rest = present.filter { it !in newest }.sorted()
    return (newest + rest).take(max).toSet()
}

/**
 * The first profile's settings row as the account keeps it, with each profile's recent searches by place (1 the
 * first profile, at the top; 2–6 in [PROFILE_SECTIONS]) and [FORMAT_KEY].
 */
internal fun settingsRow(values: Map<String, Any?>, searches: Map<Int, String>): JSONObject {
    val out = encodeSettings(values)
    val sections = JSONObject()
    for ((n, recent) in searches.toSortedMap()) {
        val kept = cappedSearches(recent)
        if (kept.isEmpty()) continue
        val typed = JSONObject().put("t", "s").put("v", kept)
        when (n) {
            1 -> out.put(SEARCH_KEY, typed)
            in 2..6 -> sections.put(n.toString(), JSONObject().put(SEARCH_KEY, typed))
        }
    }
    if (sections.length() > 0) out.put(PROFILE_SECTIONS, sections)
    if (out.length() > 0) out.put(FORMAT_KEY, SETTINGS_FORMAT)
    return out
}

/**
 * Each place's recent searches in a settings row (missing places have none), or null for a row written before 369:
 * then the searches on the TV stay as they are.
 */
internal fun searchesIn(data: JSONObject): Map<Int, String>? {
    if (!data.has(FORMAT_KEY)) return null
    val sections = data.optJSONObject(PROFILE_SECTIONS) ?: JSONObject()
    return (1..6).associateWith { n ->
        val typed = if (n == 1) data.optJSONObject(SEARCH_KEY) else sections.optJSONObject(n.toString())?.optJSONObject(SEARCH_KEY)
        cappedSearches((typed?.let(::typedValue) as? String).orEmpty())
    }.filterValues { it.isNotEmpty() }
}

/** The saved values in typed JSON, back as values; only the keys [keep] allows, never the row's own parts. */
internal fun decodeValues(data: JSONObject, keep: (String) -> Boolean): Map<String, Any> {
    val out = HashMap<String, Any>()
    for (key in data.keys()) {
        if (!keep(key) || key == SEARCH_KEY || key == PROFILE_SECTIONS || key == FORMAT_KEY) continue
        out[key] = data.optJSONObject(key)?.let(::typedValue) ?: continue
    }
    return out
}

/** The newest [SEARCH_MAX] recent searches (newest first), as they are kept: one per line. */
internal fun cappedSearches(recent: String): String =
    recent.split('\n').filter { it.isNotBlank() }.take(SEARCH_MAX).joinToString("\n")

/** Saved values as typed JSON, the account's form; only the keys [keep] allows. */
internal fun encodeValues(values: Map<String, Any?>, keep: (String) -> Boolean): JSONObject {
    val out = JSONObject()
    for ((key, value) in values.toSortedMap()) {
        if (!keep(key) || value == null) continue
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

/** The order of remembered release groups after one more series: newest last, at most [max]; and the ones dropped. */
internal fun bingeOrderAfter(order: List<String>, titleId: String, max: Int = BINGE_MAX): Pair<List<String>, List<String>> {
    val next = order.filter { it != titleId } + titleId
    val dropped = next.dropLast(max)
    return next.takeLast(max) to dropped
}

internal enum class SharedStep { Nothing, Take, Send }

/**
 * What one kind's sync does. [seenAt] is 0 when this TV has not agreed with the account since signing in: then the
 * account's copy always wins, so a TV that has just signed in never sends what it happens to hold over the account's.
 * A file that is empty although nothing was changed here since the last agreement was lost, not emptied (395): when the
 * account's copy holds something ([theirsHold]) it comes back from there.
 */
internal fun sharedStep(
    theirsExist: Boolean,
    theirAt: Long,
    seenAt: Long,
    changedAt: Long,
    localEmpty: Boolean,
    theirsHold: Boolean = false,
): SharedStep = when {
    theirsExist && seenAt == 0L -> SharedStep.Take
    theirsExist && localEmpty && theirsHold && changedAt <= seenAt -> SharedStep.Take
    theirsExist && theirAt > seenAt && theirAt >= changedAt -> SharedStep.Take
    theirsExist && changedAt > theirAt -> SharedStep.Send
    !theirsExist && !localEmpty -> SharedStep.Send
    else -> SharedStep.Nothing
}
