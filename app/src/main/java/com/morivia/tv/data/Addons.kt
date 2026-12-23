package com.morivia.tv.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/** One "extra" a catalog accepts, such as genre, search or skip. */
data class CatalogExtra(val name: String, val required: Boolean, val options: List<String>)

/** A catalog an add-on offers: a list of titles of one type. */
data class AddonCatalog(val type: String, val id: String, val name: String, val extras: List<CatalogExtra>) {
    /**
     * Catalogs that need input with nothing to pick from (a search word) can't be shown as a plain Home row.
     * One that needs a genre or a year from its own list is shown with the first one.
     */
    val needsInput: Boolean get() = extras.any { it.required && it.options.isEmpty() }

    /** The first option of every required extra that has a list, for a row nobody has picked anything for. */
    val defaults: Map<String, String> get() = extras.filter { it.required && it.options.isNotEmpty() }.associate { it.name to it.options.first() }
    fun supports(extra: String): Boolean = extras.any { it.name == extra }
    fun options(extra: String): List<String> = extras.firstOrNull { it.name == extra }?.options.orEmpty()
}

data class AddonResource(val name: String, val types: List<String>?, val idPrefixes: List<String>?)

/** An installed add-on (Stremio add-on protocol), described by its manifest. */
data class Addon(
    val manifestUrl: String,
    val id: String,
    val version: String,
    val name: String,
    val description: String,
    val logo: String?,
    val types: List<String>,
    val idPrefixes: List<String>?,
    val resources: List<AddonResource>,
    val catalogs: List<AddonCatalog>,
    val rawManifest: String,
) {
    val baseUrl: String get() = manifestUrl.removeSuffix("/manifest.json")

    /** True when this add-on answers [resource] requests for this type and id. */
    fun serves(resource: String, type: String, id: String): Boolean {
        val r = resources.firstOrNull { it.name == resource } ?: return false
        val types = r.types ?: this.types
        val prefixes = r.idPrefixes ?: idPrefixes
        return type in types && (prefixes.isNullOrEmpty() || prefixes.any { id.startsWith(it) })
    }

    companion object {
        fun parse(manifestUrl: String, raw: String): Addon {
            val m = JSONObject(raw)
            val id = m.optString("id")
            val name = m.optString("name")
            require(id.isNotBlank() && name.isNotBlank()) { "Not an add-on manifest" }
            val types = m.optJSONArray("types").strings()
            val idPrefixes = m.optJSONArray("idPrefixes")?.strings()
            val resources = buildList {
                val array = m.optJSONArray("resources") ?: JSONArray()
                for (i in 0 until array.length()) {
                    when (val r = array.opt(i)) {
                        is String -> add(AddonResource(r, null, null))
                        is JSONObject -> add(
                            AddonResource(
                                r.optString("name"),
                                r.optJSONArray("types")?.strings(),
                                r.optJSONArray("idPrefixes")?.strings(),
                            ),
                        )
                    }
                }
            }
            val catalogs = buildList {
                val array = m.optJSONArray("catalogs") ?: JSONArray()
                for (i in 0 until array.length()) {
                    val c = array.optJSONObject(i) ?: continue
                    add(
                        AddonCatalog(
                            type = c.optString("type"),
                            id = c.optString("id"),
                            name = c.optString("name").ifBlank { c.optString("id") },
                            extras = parseExtras(c),
                        ),
                    )
                }
            }
            return Addon(
                manifestUrl = manifestUrl,
                id = id,
                version = m.optString("version"),
                name = name,
                description = m.optString("description"),
                logo = m.optString("logo").takeIf { it.startsWith("http") },
                types = types,
                idPrefixes = idPrefixes,
                resources = resources,
                catalogs = catalogs,
                rawManifest = raw,
            )
        }

        private fun parseExtras(c: JSONObject): List<CatalogExtra> {
            val extra = c.optJSONArray("extra")
            if (extra != null) {
                return buildList {
                    for (i in 0 until extra.length()) {
                        val e = extra.optJSONObject(i) ?: continue
                        add(CatalogExtra(e.optString("name"), e.optBoolean("isRequired"), e.optJSONArray("options").strings()))
                    }
                }
            }
            // Older manifests list the names only.
            val required = c.optJSONArray("extraRequired").strings()
            val supported = c.optJSONArray("extraSupported").strings()
            val genres = c.optJSONArray("genres").strings()
            return (supported + required).distinct().map { name ->
                CatalogExtra(name, name in required, if (name == "genre") genres else emptyList())
            }
        }
    }
}

/** A title as catalogs list it. */
data class MetaPreview(
    val id: String,
    val type: String,
    val name: String,
    val poster: String?,
    val posterShape: String = "poster",
    val background: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val releaseInfo: String? = null,
    val imdbRating: String? = null,
    val genres: List<String> = emptyList(),
    /** The release date as yyyy-MM-dd, when the catalog says. */
    val released: String? = null,
) {
    /** Not out yet, by the date or else the year. */
    fun unreleased(today: String): Boolean = released?.let { it > today }
        ?: ((releaseInfo?.take(4)?.toIntOrNull() ?: 0) > today.take(4).toInt())

    companion object {
        fun parse(m: JSONObject, fallbackType: String): MetaPreview? {
            val id = m.optString("id").ifBlank { m.optString("imdb_id") }
            if (id.isBlank()) return null
            return MetaPreview(
                id = id,
                type = m.optString("type").ifBlank { fallbackType },
                name = m.optString("name").htmlDecoded(),
                poster = m.optString("poster").takeIf { it.startsWith("http") },
                posterShape = m.optString("posterShape").ifBlank { "poster" },
                background = m.optString("background").takeIf { it.startsWith("http") },
                logo = m.optString("logo").takeIf { it.startsWith("http") },
                description = m.optString("description").takeIf { it.isNotBlank() }?.htmlDecoded(),
                releaseInfo = m.optString("releaseInfo").ifBlank { m.optString("year") }.takeIf { it.isNotBlank() },
                imdbRating = m.optString("imdbRating").takeIf { it.isNotBlank() && it != "null" },
                genres = (m.optJSONArray("genres") ?: m.optJSONArray("genre")).strings(),
                released = m.optString("released").take(10).takeIf { it.length == 10 },
            )
        }
    }
}

/**
 * The active profile's installed add-ons, in the viewer's order. Every profile has its own list (spec 1.3).
 * A new profile starts with no add-ons: the viewer installs the ones they want.
 */
class AddonStore(private val context: Context) {
    /** The list from before add-ons belonged to a profile. */
    private val shared = context.getSharedPreferences("morivia_addons", Context.MODE_PRIVATE)
    private var profileId: String? = null
    private var prefs = shared

    private fun prefs(id: String) = context.getSharedPreferences("morivia_addons_$id", Context.MODE_PRIVATE)

    /**
     * Gives every profile that existed before add-ons belonged to a profile the list they all shared, once.
     * The shared list is then cleared, so a profile made later starts from the defaults instead.
     */
    fun migrate(profileIds: Collection<String>) {
        if (!shared.contains(KEY_LIST)) return
        val list = shared.getString(KEY_LIST, "[]")
        val done = shared.getBoolean(KEY_DEFAULTS_DONE, false)
        profileIds.forEach { id ->
            val own = prefs(id)
            if (!own.contains(KEY_LIST) && !own.contains(KEY_DEFAULTS_DONE)) {
                own.edit(commit = true) { putString(KEY_LIST, list).putBoolean(KEY_DEFAULTS_DONE, done) }
            }
        }
        shared.edit(commit = true) { clear() }
    }

    var addons by mutableStateOf<List<Addon>>(emptyList())
        private set

    /** Answers for TMDB's lists, which look like an add-on's catalogs. */
    var tmdb: TmdbStore? = null

    /** The viewer's media servers, whose libraries also look like catalogs. */
    var media: MediaStore? = null

    /** False until the default add-ons have been installed once (a fresh install offline). */
    val defaultsInstalled: Boolean get() = profileId != null && prefs.getBoolean(KEY_DEFAULTS_DONE, false)

    /** Bumped whenever the list changes, so Home knows to reload. */
    var revision by mutableIntStateOf(0)
        private set

    /** Shows the profile's own add-ons. */
    fun loadFor(id: String) {
        val same = id == profileId
        val before = signature(addons)
        profileId = id
        prefs = prefs(id)
        addons = emptyList()
        load()
        // The same list read again (the shared list on another profile, the same profile again): Home is not
        // rebuilt for a list that did not change.
        if (!same || signature(addons) != before) revision++
    }

    fun deleteFor(id: String) {
        prefs(id).edit { clear() }
    }

    /** A profile's own list begun now (379): empty, and kept empty: no defaults are put in it, not even a guest's. */
    fun startEmpty(id: String) {
        prefs(id).edit { clear().putBoolean(KEY_GUEST_DEFAULTS_DONE, true) }
    }

    private fun load() {
        val raw = prefs.getString(KEY_LIST, null) ?: return
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return
        addons = buildList {
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                runCatching { Addon.parse(o.getString("url"), o.getString("manifest")) }.getOrNull()?.let(::add)
            }
        }
    }

    /**
     * Installs the default add-ons the first time a profile is used. There are none: a profile starts empty. Without an
     * account ([guest]): a profile whose list is empty gets the two defaults once (see
     * [GUEST_DEFAULTS]), in one change before Home is built; taken away, they stay away.
     */
    suspend fun ensureDefaults(guest: Boolean = false) {
        val profile = profileId ?: return
        if (guest && GUEST_DEFAULTS.isNotEmpty() && addons.isEmpty() && !prefs.getBoolean(KEY_GUEST_DEFAULTS_DONE, false)) {
            val got = GUEST_DEFAULTS.mapNotNull { url -> runCatching { fetch(url) }.getOrNull() }
            if (profileId != profile) return
            if (got.size == GUEST_DEFAULTS.size && addons.isEmpty()) {
                prefs.edit { putStringSet(KEY_GUEST_DEFAULTS, got.map { it.manifestUrl }.toSet()).putBoolean(KEY_GUEST_DEFAULTS_DONE, true) }
                save(got)
            }
        }
        if (prefs.getBoolean(KEY_DEFAULTS_DONE, false)) return
        val installed = DEFAULTS.mapNotNull { url -> runCatching { fetch(url) }.getOrNull() }
        // The viewer may have switched profile while the manifests loaded.
        if (profileId != profile) return
        if (DEFAULTS.isEmpty()) {
            prefs.edit { putBoolean(KEY_DEFAULTS_DONE, true) }
            return
        }
        if (installed.isEmpty()) return
        save(installed + addons.filter { a -> installed.none { it.id == a.id } })
        prefs.edit { putBoolean(KEY_DEFAULTS_DONE, true) }
    }

    /** Installs an add-on from its address, or replaces the installed copy with the same id. */
    suspend fun install(input: String, byUser: Boolean = false): Addon {
        val addon = fetch(normalize(input))
        val existing = addons.indexOfFirst { it.id == addon.id }
        if (existing >= 0 && !byUser) {
            // Brought by the account while another copy of the same add-on is here: both stay where they are,
            // so nothing the viewer did not touch is lost on the account.
            if (addons[existing].manifestUrl != addon.manifestUrl) return addon
        }
        if (byUser) {
            // Added by the viewer: no longer one of the guest's defaults.
            forgetGuestDefault(addon.manifestUrl)
            remembered(addon.manifestUrl, false)
            if (existing >= 0 && addons[existing].manifestUrl != addon.manifestUrl) remembered(addons[existing].manifestUrl, true)
        }
        save(if (existing >= 0) addons.toMutableList().also { it[existing] = addon } else addons + addon)
        return addon
    }

    /** Takes an add-on away because the account no longer has it: the account is not told. */
    fun remove(addon: Addon) = save(addons.filter { it.id != addon.id })

    /** The viewer took the add-on away on this TV: the account takes it away too at the next sync. */
    fun removeByUser(addon: Addon) {
        // A guest default taken away is only gone from this TV: an account that has the same add-on keeps it.
        addons.filter { it.id == addon.id }.forEach { if (!forgetGuestDefault(it.manifestUrl)) remembered(it.manifestUrl, true) }
        remove(addon)
    }

    /** The add-ons here that came as a guest's defaults (not added by the viewer). */
    val guestDefaults: Set<String> get() = prefs.getStringSet(KEY_GUEST_DEFAULTS, emptySet()).orEmpty()

    /** True when [url] was one of the guest's defaults; it no longer is. */
    fun forgetGuestDefault(url: String): Boolean {
        val now = guestDefaults
        if (url !in now) return false
        prefs.edit { putStringSet(KEY_GUEST_DEFAULTS, now - url) }
        return true
    }

    /**
     * Addresses the viewer took away on this TV and the account still has to be told about. Only these are ever
     * deleted on the account: an add-on missing here for any other reason is fetched again instead.
     */
    val removedByUser: Set<String> get() = prefs.getStringSet(KEY_REMOVED, emptySet()).orEmpty()

    /** The account was told, or has no such add-on any more. */
    fun forgetRemoved(urls: Collection<String>) {
        if (urls.isEmpty()) return
        prefs.edit { putStringSet(KEY_REMOVED, removedByUser - urls.toSet()) }
    }

    private fun remembered(url: String, removed: Boolean) {
        val now = if (removed) removedByUser + url else removedByUser - url
        prefs.edit { putStringSet(KEY_REMOVED, now) }
    }

    fun move(addon: Addon, delta: Int) {
        val list = addons.toMutableList()
        val from = list.indexOfFirst { it.id == addon.id }
        val to = from + delta
        if (from < 0 || to !in list.indices) return
        list.add(to, list.removeAt(from))
        save(list)
    }

    /**
     * Makes the list exactly [urls], in that order, installing the ones that are new. Returns the
     * addresses that could not be added.
     */
    suspend fun arrange(urls: List<String>, byUser: Boolean = false): List<String> {
        if (byUser) {
            addons.map { it.manifestUrl }.filter { it !in urls }.forEach { remembered(it, true) }
            urls.forEach { remembered(it, false) }
        }
        val failed = mutableListOf<String>()
        val next = urls.mapNotNull { url ->
            addons.firstOrNull { it.manifestUrl == url }
                ?: runCatching { fetch(normalize(url)) }.getOrElse {
                    failed += url
                    null
                }
        }
        save(next.distinctBy { it.id })
        return failed
    }

    /** Fetches every manifest again, keeping the old copy of any add-on that doesn't answer. */
    suspend fun refreshAll() = coroutineScope {
        val fresh = addons.map { a -> async { runCatching { fetch(a.manifestUrl) }.getOrDefault(a) } }.awaitAll()
        save(fresh)
    }

    suspend fun catalog(addon: Addon, catalog: AddonCatalog, given: Map<String, String> = emptyMap()): List<MetaPreview> {
        val extras = catalog.defaults + given
        if (addon.id == TmdbStore.SOURCE_ID) return tmdb?.titles(catalog.type, catalog.id, extras).orEmpty()
        if (addon.id.startsWith(MediaStore.SOURCE_PREFIX)) return media?.titles(addon, catalog, extras).orEmpty()
        val extraPath = if (extras.isEmpty()) "" else "/" + extras.entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
        val url = "${addon.baseUrl}/catalog/${enc(catalog.type)}/${enc(catalog.id)}$extraPath.json"
        val metas = MoriviaHttp.getJson(url).optJSONArray("metas") ?: JSONArray()
        // The titles are read off the screen's thread too (380).
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            buildList {
                for (i in 0 until metas.length()) {
                    metas.optJSONObject(i)?.let { MetaPreview.parse(it, catalog.type) }?.let(::add)
                }
            }.distinctBy { it.id }
        }
    }

    /** Full details of a title from the first add-on, in the user's order, that has them. */
    suspend fun meta(type: String, id: String): MetaDetail? {
        if (id.startsWith(MediaStore.ID_PREFIX)) return media?.meta(type, id)
        for (addon in addons.filter { it.serves("meta", type, id) }) {
            val meta = runCatching {
                MoriviaHttp.getJson("${addon.baseUrl}/meta/${enc(type)}/${enc(id)}.json").optJSONObject("meta")
            }.getOrNull()
            if (meta != null) return MetaDetail.parse(meta, type, addon.name)
        }
        return null
    }

    /** One add-on's sources for a movie or an episode. */
    suspend fun streams(addon: Addon, type: String, id: String): List<Stream> {
        val list = MoriviaHttp.getJson("${addon.baseUrl}/stream/${enc(type)}/${enc(id)}.json").optJSONArray("streams") ?: JSONArray()
        return buildList { for (i in 0 until list.length()) list.optJSONObject(i)?.let { add(Stream.parse(it, addon.name)) } }
    }

    /** One add-on's subtitle files for a movie or an episode. */
    suspend fun subtitles(addon: Addon, type: String, id: String): List<AddonSubtitle> {
        val list = MoriviaHttp.getJson("${addon.baseUrl}/subtitles/${enc(type)}/${enc(id)}.json").optJSONArray("subtitles") ?: JSONArray()
        return buildList { for (i in 0 until list.length()) list.optJSONObject(i)?.let { AddonSubtitle.parse(it, addon.name, i) }?.let(::add) }
    }

    private suspend fun fetch(url: String): Addon {
        val raw = MoriviaHttp.getText(url)
        return Addon.parse(url, raw)
    }

    /** Told after every change to the list, so the account can follow it. */
    var onChanged: (() -> Unit)? = null

    /** Changes made inside [batch] count as one: Home is told once, at the end, and only if the list really changed. */
    private val changes = ChangeBatch<List<Pair<String, String>>>()

    private fun signature(list: List<Addon>) = list.map { it.manifestUrl to it.rawManifest }

    /** Runs [block], whose changes to the list reach Home as one change (none if the list ends as it started). */
    suspend fun <T> batch(block: suspend () -> T): T {
        changes.open(signature(addons))
        try {
            return block()
        } finally {
            if (changes.close(signature(addons))) revision++
        }
    }

    private fun save(list: List<Addon>) {
        if (profileId == null) return
        addons = list
        if (!changes.open) revision++

        onChanged?.invoke()
        val array = JSONArray()
        list.forEach { array.put(JSONObject().put("url", it.manifestUrl).put("manifest", it.rawManifest)) }
        prefs.edit { putString(KEY_LIST, array.toString()) }
    }

    companion object {
        private const val KEY_LIST = "list"
        private const val KEY_DEFAULTS_DONE = "defaults_done"
        private const val KEY_REMOVED = "removed_by_user"
        private const val KEY_GUEST_DEFAULTS = "guest_defaults"
        private const val KEY_GUEST_DEFAULTS_DONE = "guest_defaults_done"
        /** Add-ons every new profile would start with. Empty on purpose: the viewer chooses their own. */
        val DEFAULTS = emptyList<String>()
        /** What Morivia gives a profile without an account: Stremio's public Cinemeta and OpenSubtitles v3. */
        // The owner, build 376: no ready-made add-ons, API keys or anything else for any account. No profile, guest or
        // account, ever gets an add-on by itself; a guest starts with none, as an account does.
        val GUEST_DEFAULTS = emptyList<String>()

        /** Accepts stremio:// links, addresses without https:// and addresses without /manifest.json. */
        fun normalize(input: String): String {
            var url = input.trim()
            if (url.startsWith("stremio://", ignoreCase = true)) url = "https://" + url.substring("stremio://".length)
            if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
                url = "https://$url"
            }
            url = url.trimEnd('/')
            // The link to an add-on's own settings page is often what gets copied; the add-on sits beside it.
            if (url.endsWith("/configure", ignoreCase = true)) url = url.dropLast("/configure".length).trimEnd('/')
            if (!url.endsWith("/manifest.json")) url += "/manifest.json"
            return url
        }

        private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }
}

internal fun JSONArray?.strings(): List<String> {
    if (this == null) return emptyList()
    return List(length()) { optString(it) }.filter { it.isNotBlank() }
}

/** Add-ons sometimes leave HTML codes such as "&amp;" in their text; this shows the characters they stand for. */
internal fun String.htmlDecoded(): String {
    if ('&' !in this) return this
    return HTML_CODE.replace(this) { m ->
        val code = m.groupValues[1]
        val point = when {
            code.startsWith("#x", ignoreCase = true) -> code.drop(2).toIntOrNull(16)
            code.startsWith("#") -> code.drop(1).toIntOrNull()
            else -> null
        }
        when {
            point != null -> if (Character.isValidCodePoint(point)) String(Character.toChars(point)) else m.value
            else -> HTML_NAMES[code] ?: m.value
        }
    }
}

private val HTML_CODE = Regex("&(#[xX][0-9a-fA-F]{1,6}|#[0-9]{1,7}|[a-zA-Z]{2,8});")
private val HTML_NAMES = mapOf(
    "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
    "ndash" to "–", "mdash" to "—", "hellip" to "…",
    "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”",
)

/**
 * Several changes counted as one: [open] where they start (with what there was), [close] where they end (with what
 * there is). Batches may nest; only the outermost close answers, true when what there is differs from the start.
 */
class ChangeBatch<S> {
    private var depth = 0
    private var start: S? = null

    /** True while changes are being gathered. */
    val open: Boolean get() = depth > 0

    fun open(now: S) {
        if (depth++ == 0) start = now
    }

    fun close(now: S): Boolean {
        if (depth == 0) return false
        if (--depth > 0) return false
        val changed = start != now
        start = null
        return changed
    }
}
