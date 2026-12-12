package com.morivia.tv.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * One catalog with fixed choices (such as a genre), read page by page.
 * Add-ons that support "skip" give more titles as the user scrolls.
 */
class CatalogPager(
    val addon: Addon,
    val catalog: AddonCatalog,
    val extras: Map<String, String>,
    private val store: AddonStore,
) {
    var items by mutableStateOf<List<MetaPreview>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var ended by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    suspend fun loadMore() {
        if (loading || ended) return
        loading = true
        val page = if (items.isEmpty()) extras else extras + ("skip" to items.size.toString())
        runCatching { store.catalog(addon, catalog, page) }
            .onSuccess { list ->
                val known = items.mapTo(HashSet()) { it.id }
                val fresh = list.filter { it.id !in known }
                if (fresh.isEmpty() || !catalog.supports("skip")) ended = true
                if (fresh.isNotEmpty()) items = items + fresh
            }
            .onFailure {
                if (items.isEmpty()) failed = true
                ended = true
            }
        loading = false
    }
}

/** A catalog that can be browsed with at most a genre chosen: nothing else has to be typed in. */
data class BrowseSource(val addon: Addon, val catalog: AddonCatalog) {
    val key: String get() = "${addon.id}/${catalog.type}/${catalog.id}"
    val genres: List<String> get() = catalog.options("genre")
    val genreRequired: Boolean get() = catalog.extras.any { it.name == "genre" && it.required }

    companion object {
        fun all(store: AddonStore): List<BrowseSource> = of(store.addons)

        fun of(addons: List<Addon>): List<BrowseSource> = addons.flatMap { addon ->
            addon.catalogs
                .filter { c -> c.extras.none { it.required && it.name != "genre" } }
                .map { BrowseSource(addon, it) }
                .filter { !it.genreRequired || it.genres.isNotEmpty() }
        }

        /** Movies and series first, then the other types in the add-ons' order. */
        fun types(sources: List<BrowseSource>): List<String> {
            val order = listOf("movie", "series")
            return sources.map { it.catalog.type }.distinct()
                .sortedBy { t -> order.indexOf(t).let { if (it < 0) order.size else it } }
        }
    }
}

/** The Discover tab: a type, a catalog and a genre, and the titles they give. Kept while other tabs are open. */
class DiscoverModel(
    private val scope: CoroutineScope,
    private val store: () -> AddonStore,
    private val tmdb: () -> TmdbStore,
) {
    var type by mutableStateOf<String?>(null)
        private set
    var source by mutableStateOf<BrowseSource?>(null)
        private set
    var genre by mutableStateOf<String?>(null)
        private set
    var year by mutableStateOf<String?>(null)
        private set
    var pager by mutableStateOf<CatalogPager?>(null)
        private set
    private var revision = ""

    /** The add-ons' catalogs, then TMDB's lists when a key is saved. */
    val sources: List<BrowseSource>
        get() = BrowseSource.all(store()) + tmdb().let { if (it.connected) BrowseSource.of(listOf(it.source)) else emptyList() }

    /** Keeps the choices valid for the installed add-ons and loads the first page. */
    fun ensure() = apply(type, source?.key, genre, year)

    fun chooseType(newType: String) = apply(newType, null, null, null)

    fun chooseSource(key: String) = apply(type, key, null, null)

    fun chooseGenre(newGenre: String?) = apply(type, source?.key, newGenre, year)

    fun chooseYear(newYear: String?) = apply(type, source?.key, genre, newYear)

    private fun apply(wantedType: String?, wantedSource: String?, wantedGenre: String?, wantedYear: String?) {
        val addons = store()
        val all = sources
        if (all.isEmpty()) {
            type = null
            source = null
            genre = null
            year = null
            pager = null
            return
        }
        val t = wantedType?.takeIf { w -> all.any { it.catalog.type == w } } ?: BrowseSource.types(all).first()
        val src = all.firstOrNull { it.key == wantedSource && it.catalog.type == t } ?: all.first { it.catalog.type == t }
        val g = wantedGenre?.takeIf { it in src.genres } ?: if (src.genreRequired) src.genres.first() else null
        val y = wantedYear?.takeIf { it in src.catalog.options("year") }
        val now = "${addons.revision}/${tmdb().revision}"
        val same = pager != null && source?.key == src.key && genre == g && year == y && revision == now
        type = t
        source = src
        genre = g
        year = y
        if (same) return
        revision = now
        val extras = buildMap {
            if (g != null) put("genre", g)
            if (y != null) put("year", y)
        }
        val next = CatalogPager(src.addon, src.catalog, extras, addons)
        pager = next
        scope.launch { next.loadMore() }
    }
}

/** One row on the Movies or Series tab: a catalog, or a catalog narrowed to one genre. */
class BrowseRow(val source: BrowseSource, val title: String?, val pager: CatalogPager) {
    val key: String get() = source.key + pager.extras.entries.joinToString("") { "/${it.key}=${it.value}" }
}

/**
 * The Movies and Series tabs: first a row for every catalog of the type, then one row per genre
 * from the first catalog that offers genres. Rows load when they come into view and are kept.
 */
class BrowseModel(private val store: () -> AddonStore) {
    private val cache = HashMap<String, Pair<Int, List<BrowseRow>>>()

    fun rows(type: String): List<BrowseRow> {
        val addons = store()
        cache[type]?.let { (revision, rows) -> if (revision == addons.revision) return rows }
        val sources = BrowseSource.all(addons).filter { it.catalog.type == type }
        fun pager(s: BrowseSource, genre: String?) =
            CatalogPager(s.addon, s.catalog, if (genre != null) mapOf("genre" to genre) else emptyMap(), addons)
        val rows = buildList {
            sources.forEach { s -> add(BrowseRow(s, null, pager(s, if (s.genreRequired) s.genres.first() else null))) }
            sources.firstOrNull { !it.genreRequired && it.genres.isNotEmpty() }?.let { s ->
                s.genres.forEach { g -> add(BrowseRow(s, g, pager(s, g))) }
            }
        }
        cache[type] = addons.revision to rows
        return rows
    }
}
