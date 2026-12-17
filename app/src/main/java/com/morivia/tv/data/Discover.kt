package com.morivia.tv.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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

    /** After a first page that could not be read (a slow or busy add-on), lets the next [loadMore] ask again. */
    fun retry() {
        if (failed && !loading) {
            failed = false
            ended = false
        }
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

/**
 * The Discover tab's titles: every catalog of the chosen type at once, read page by page. Each round reads the next
 * page of every catalog that has more and adds their new titles in turn, one from each, leaving out titles already
 * shown. Titles already on screen keep their place.
 */
class DiscoverPager(private val parts: List<CatalogPager>) {
    var items by mutableStateOf<List<MetaPreview>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var ended by mutableStateOf(parts.isEmpty())
        private set
    var failed by mutableStateOf(false)
        private set
    private val taken = IntArray(parts.size)
    private val seen = HashSet<String>()

    suspend fun loadMore() {
        if (loading || ended) return
        loading = true
        coroutineScope { parts.filter { !it.ended }.map { async { it.loadMore() } }.awaitAll() }
        val fresh = parts.mapIndexed { i, part -> part.items.drop(taken[i]).also { taken[i] = part.items.size } }
        val added = buildList {
            for (j in 0 until (fresh.maxOfOrNull { it.size } ?: 0)) {
                fresh.forEach { list -> list.getOrNull(j)?.let { if (seen.add(it.id)) add(it) } }
            }
        }
        if (added.isNotEmpty()) items = items + added
        ended = parts.all { it.ended }
        failed = items.isEmpty() && parts.all { it.failed }
        loading = false
    }
}

/**
 * The Discover tab: a type and, when the catalogs offer them, a genre and a year. It shows the titles of every
 * installed catalog of that type together. Kept while other tabs are open.
 */
class DiscoverModel(
    private val scope: CoroutineScope,
    private val store: () -> AddonStore,
    private val tmdb: () -> TmdbStore,
) {
    var type by mutableStateOf<String?>(null)
        private set
    var genre by mutableStateOf<String?>(null)
        private set
    var year by mutableStateOf<String?>(null)
        private set
    var pager by mutableStateOf<DiscoverPager?>(null)
        private set
    private var shownKey = ""

    /** The add-ons' catalogs, then TMDB's lists when a key is saved. */
    val sources: List<BrowseSource>
        get() = BrowseSource.all(store()) + tmdb().let { if (it.connected) BrowseSource.of(listOf(it.source)) else emptyList() }

    /** The genres the chosen type's catalogs offer, in the order they first appear; years and decades some add-ons list as genres are left out. */
    fun genres(all: List<BrowseSource>): List<String> =
        all.filter { it.catalog.type == type }.flatMap { it.genres }.filterNot(::isYearOrEra).distinct()

    /**
     * The years the chosen type's catalogs offer, newest first: a catalog's own year choice, and the years some
     * add-ons list as genres (Cinemeta's "by year" catalog), which the genre list leaves out.
     */
    fun years(all: List<BrowseSource>): List<String> =
        all.filter { it.catalog.type == type }.flatMap { s -> s.catalog.options("year") + s.genres.filter(::isYearOrEra) }.distinct()
            .sortedByDescending { y -> Regex("""\d+""").find(y)?.value?.toIntOrNull() ?: Int.MIN_VALUE }

    /** Keeps the choices valid for the installed add-ons and loads the first page. */
    fun ensure() = apply(type, genre, year)

    fun chooseType(newType: String) = apply(newType, null, null)

    fun chooseGenre(newGenre: String?) = apply(type, newGenre, year)

    fun chooseYear(newYear: String?) = apply(type, genre, newYear)

    private fun apply(wantedType: String?, wantedGenre: String?, wantedYear: String?) {
        val addons = store()
        val all = sources
        if (all.isEmpty()) {
            type = null
            genre = null
            year = null
            pager = null
            return
        }
        val t = wantedType?.takeIf { w -> all.any { it.catalog.type == w } } ?: BrowseSource.types(all).first()
        val ofType = all.filter { it.catalog.type == t }
        val g = wantedGenre?.takeIf { w -> ofType.any { w in it.genres } }
        val y = wantedYear?.takeIf { w -> ofType.any { w in it.catalog.options("year") || w in it.genres } }
        // With a genre or a year chosen, only the catalogs that offer it take part. Without a genre, a catalog that
        // needs one takes no part, as it would show one genre among all. A catalog that lists years as its genres
        // (Cinemeta's "by year") is read with the year as its genre, and only while no other genre is chosen.
        val used = ofType.mapNotNull { s ->
            val extras = HashMap<String, String>()
            when {
                y != null && y in s.catalog.options("year") -> {
                    extras["year"] = y
                    if (g != null) { if (g in s.genres) extras["genre"] = g else return@mapNotNull null }
                    else if (s.genreRequired) return@mapNotNull null
                }
                y != null && y in s.genres -> {
                    if (g != null) return@mapNotNull null
                    extras["genre"] = y
                }
                y != null -> return@mapNotNull null
                g != null -> if (g in s.genres) extras["genre"] = g else return@mapNotNull null
                s.genreRequired -> return@mapNotNull null
            }
            s to extras.toMap()
        }
        val key = "${addons.revision}/${tmdb().revision}|$t|$g|$y|" + used.joinToString(",") { it.first.key }
        type = t
        genre = g
        year = y
        if (pager != null && key == shownKey) return
        shownKey = key
        val next = DiscoverPager(used.map { (s, extras) -> CatalogPager(s.addon, s.catalog, extras, addons) })
        pager = next
        scope.launch { next.loadMore() }
    }
}

/** One row on the Movies or Series tab: a catalog, or a catalog narrowed to one genre. */
class BrowseRow(val source: BrowseSource, val title: String?, val pager: CatalogPager) {
    val key: String get() = source.key + pager.extras.entries.joinToString("") { "/${it.key}=${it.value}" }
}

/**
 * The Movies and Series tabs: every row of that type that Home shows, with the same names and in the same order
 * (Morivia's own catalogs too, not only the add-ons'). Rows load when they come into view and are kept.
 */
class BrowseModel(
    private val store: () -> AddonStore,
    /** Home's catalogs, arranged and with the hidden ones left out. */
    private val homeSources: () -> List<Pair<Addon, AddonCatalog>>,
) {
    private val cache = HashMap<String, Pair<String, List<BrowseRow>>>()

    fun rows(type: String): List<BrowseRow> {
        val addons = store()
        val sources = homeSources()
            .filter { (_, catalog) -> catalog.type == type }
            .map { (addon, catalog) -> BrowseSource(addon, catalog) }
        val signature = addons.revision.toString() + "#" + sources.joinToString(",") { it.key }
        cache[type]?.let { (seen, rows) -> if (seen == signature) return rows }
        fun pager(s: BrowseSource, genre: String?) =
            CatalogPager(s.addon, s.catalog, if (genre != null) mapOf("genre" to genre) else emptyMap(), addons)
        // A catalog that needs a genre gets its first one, the way Home shows it (the add-on store fills it in).
        val rows = sources.map { s -> BrowseRow(s, null, pager(s, null)) }
        cache[type] = signature to rows
        return rows
    }
}

/** How many titles a catalog row shows; the rest are one click away under "Show all". */
const val ROW_TITLES = 30

/** The most pages read to fill a row, so a catalog that gives a few titles a page cannot keep the row loading. */
private const val ROW_FILL_PAGES = 4

/**
 * The titles for one catalog row: the catalog's first page, and while that holds fewer than [ROW_TITLES] and the
 * add-on can give more ("skip"), the pages after it. A catalog that really has fewer shows what it has.
 */
suspend fun AddonStore.rowTitles(addon: Addon, catalog: AddonCatalog, extras: Map<String, String> = emptyMap()): List<MetaPreview> {
    var items = catalog(addon, catalog, extras)
    if (!catalog.supports("skip")) return items
    repeat(ROW_FILL_PAGES - 1) {
        if (items.size >= ROW_TITLES) return items
        val more = runCatching { catalog(addon, catalog, extras + ("skip" to items.size.toString())) }.getOrNull().orEmpty()
        val known = items.mapTo(HashSet()) { it.id }
        val fresh = more.filter { it.id !in known }
        if (fresh.isEmpty()) return items
        items = items + fresh
    }
    return items
}

/** A year, a decade or a span of years ("2024", "1990s", "90s", "2010-2019") rather than a genre. */
internal fun isYearOrEra(name: String): Boolean = YEAR_OR_ERA.matches(name.trim())

private val YEAR_OR_ERA = Regex("""(?i)(\d{4}|\d{2})'?s?(\s*[-–]\s*(\d{4}|\d{2})'?s?)?""")
