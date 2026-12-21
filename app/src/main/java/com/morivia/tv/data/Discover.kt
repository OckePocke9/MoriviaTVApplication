package com.morivia.tv.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first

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
 * The Discover tab's titles: every catalog of the chosen types, genres and years at once, read page by page. Each
 * round reads the next page of at most [DISCOVER_PARALLEL] catalogs that have more, the least read first, and adds
 * their new titles in turn, one from each, leaving out titles already shown. Titles already on screen keep their
 * place. Catalogs already read for an earlier choice are used as they are, so their titles show at once.
 */
class DiscoverPager(private val parts: List<CatalogPager>, private val keep: List<Set<String>?> = parts.map { null }) {
    var items by mutableStateOf<List<MetaPreview>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var ended by mutableStateOf(parts.isEmpty())
        private set
    var failed by mutableStateOf(false)
        private set
    private val taken = IntArray(parts.size)
    private val rounds = IntArray(parts.size)
    private val seen = HashSet<String>()
    private val reading = kotlinx.coroutines.sync.Mutex()

    init {
        // What these catalogs already hold is shown at once, with no wait.
        if (parts.any { it.items.isNotEmpty() }) {
            parts.forEachIndexed { i, part -> if (part.items.isNotEmpty()) rounds[i] = 1 }
            take(parts.indices.toList())
            ended = parts.all { it.ended }
        }
    }

    /** True once every catalog has had its first page read (or has none): the grid shows the whole first screen. */
    val started: Boolean get() = parts.indices.all { rounds[it] > 0 || parts[it].ended }

    suspend fun loadMore() {
        // Asked from more than one place (and thread) at once, it reads once.
        if (loading || ended || !reading.tryLock()) return
        loading = true
        try {
            readOn()
        } finally {
            reading.unlock()
            // However the read ends (even cancelled), the grid may ask again.
            ended = parts.all { it.ended }
            failed = items.isEmpty() && parts.all { it.failed }
            loading = false
        }
    }

    private suspend fun readOn() {
        // A round whose titles are all left out (kept by genre) reads on, a few rounds at most, so the grid never waits
        // for a page that never comes.
        for (round in 0 until DISCOVER_ROUNDS) {
            val next = nextRound(parts.indices.filter { !parts[it].ended }, rounds, DISCOVER_PARALLEL)
            if (next.isEmpty()) break
            // A catalog already being read (for the Type list, before it was ticked) is waited for, not asked again.
            coroutineScope {
                next.map { i ->
                    async {
                        val part = parts[i]
                        if (part.loading) snapshotFlow { part.loading }.first { !it } else part.loadMore()
                    }
                }.awaitAll()
            }
            next.forEach { rounds[it]++ }
            if (take(next) > 0 || parts.all { it.ended }) break
        }
    }

    private fun take(indices: List<Int>): Int {
        val fresh = indices.sorted().map { i ->
            parts[i].items.drop(taken[i]).also { taken[i] = parts[i].items.size }
                .filter { m -> keep[i]?.let { k -> m.genres.any { it in k } } ?: true }
        }
        val added = buildList {
            for (j in 0 until (fresh.maxOfOrNull { it.size } ?: 0)) {
                fresh.forEach { list -> list.getOrNull(j)?.let { if (seen.add(it.id)) add(it) } }
            }
        }
        if (added.isNotEmpty()) items = items + added
        return added.size
    }
}

private const val KEPT_READS = 240

/** At most this many rounds are read for one more page when every title of a round is left out. */
internal const val DISCOVER_ROUNDS = 3

/** At most this many catalogs are read at the same time, however many choices are ticked. */
internal const val DISCOVER_PARALLEL = 8

/** The catalogs to read in the next round: the least read first, then in their own order, at most [max]. */
internal fun nextRound(open: List<Int>, rounds: IntArray, max: Int): List<Int> =
    open.sortedWith(compareBy({ rounds[it] }, { it })).take(max)

/**
 * One catalog read for Discover: the catalog's index, what is asked of it and, where the catalog cannot narrow by
 * genre itself, the genres its titles are kept by (any of them).
 */
internal data class DiscoverRead(val index: Int, val extras: Map<String, String>, val keep: Set<String>? = null)

/**
 * The catalog reads for a choice of types, genres and years (any of each). For every catalog of a chosen type, each
 * chosen genre it offers and each chosen year it offers make one read; with none chosen it is read as it is.
 */
internal fun discoverReads(
    catalogs: List<AddonCatalog>,
    types: Set<String>,
    genres: Set<String>,
    years: Set<String>,
): List<DiscoverRead> = catalogs.indices.flatMap { index ->
    val c = catalogs[index]
    if (c.type !in types) return@flatMap emptyList()
    val offered = c.options("genre")
    val offeredYears = c.options("year")
    val required = c.extras.any { it.name == "genre" && it.required }
    val gs: List<String?> = if (genres.isEmpty()) listOf(null) else genres.filter { it in offered }
    buildList {
        // With a genre or a year chosen, only the catalogs that offer it take part. Without a genre, a catalog that
        // needs one takes no part, as it would show one genre among all.
        if (years.isEmpty()) {
            for (g in gs) {
                if (g != null) add(DiscoverRead(index, mapOf("genre" to g))) else if (!required) add(DiscoverRead(index, emptyMap()))
            }
            return@buildList
        }
        for (y in years) {
            when (y) {
                in offeredYears -> for (g in gs) {
                    if (g != null) add(DiscoverRead(index, mapOf("year" to y, "genre" to g)))
                    else if (!required) add(DiscoverRead(index, mapOf("year" to y)))
                }
                // A catalog that lists years as its genres (Cinemeta's "by year") is read with the year as its genre;
                // with genres chosen too, its titles are kept by their own genres.
                in offered -> add(DiscoverRead(index, mapOf("genre" to y), genres.ifEmpty { null }))
            }
        }
    }.distinct()
}

/** A tick turned on or off. Where one must stay ([keepOne]), the last one cannot be turned off: null then. */
internal fun toggled(chosen: Set<String>, key: String, keepOne: Boolean): Set<String>? = when {
    key !in chosen -> chosen + key
    keepOne && chosen.size == 1 -> null
    else -> chosen - key
}

/** Every one of the offered choices ticked means the same as none: all of them, read as a whole. */
internal fun asAll(chosen: Set<String>, offered: List<String>): Set<String> =
    if (offered.isNotEmpty() && chosen.containsAll(offered)) emptySet() else chosen

/**
 * Ticked years as they are read on a chip: years that follow each other become one span ("2019–2022"), oldest
 * first within it; the spans keep the list's own order. Anything that is not a plain year stays as it is.
 */
internal fun yearSpans(years: List<String>): List<String> {
    val out = ArrayList<String>()
    var run = ArrayList<Int>()
    fun close() {
        if (run.isNotEmpty()) out += if (run.size == 1) run[0].toString() else "${run.min()}–${run.max()}"
        run = ArrayList()
    }
    for (y in years) {
        val n = y.trim().takeIf { Regex("""\d{4}""").matches(it) }?.toInt()
        if (n == null) { close(); out += y; continue }
        if (run.isNotEmpty() && kotlin.math.abs(run.last() - n) != 1) close()
        run += n
    }
    close()
    return out
}

/**
 * Where up or down goes in a grid of [size] cards with [columns] a line: the same column a line away; a shorter
 * last line gives its last card. Null at the edge: above the first line, or below the last.
 */
internal fun gridStep(at: Int, size: Int, columns: Int, down: Boolean): Int? = if (down) {
    when {
        at + columns < size -> at + columns
        at / columns < (size - 1) / columns -> size - 1
        else -> null
    }
} else {
    (at - columns).takeIf { it >= 0 }
}

/**
 * The Discover tab: any number of types and, when the catalogs offer them, of genres and years. It shows the titles
 * of every installed catalog of the chosen types together. Kept while other tabs are open.
 */
class DiscoverModel(
    private val scope: CoroutineScope,
    private val store: () -> AddonStore,
    private val tmdb: () -> TmdbStore,
) {
    var types by mutableStateOf<Set<String>>(emptySet())
        private set
    var genres by mutableStateOf<Set<String>>(emptySet())
        private set
    var years by mutableStateOf<Set<String>>(emptySet())
        private set
    var pager by mutableStateOf<DiscoverPager?>(null)
        private set
    @Volatile private var shownKey = ""
    /** Every catalog read so far, by what is asked of it, so a change of choice shows what is already there at once. */
    private val reads = HashMap<String, CatalogPager>()
    /** Choices readied while a list was open, by their plan, the newest last. */
    private val readied = LinkedHashMap<String, DiscoverPager>()

    /** The add-ons' catalogs, then TMDB's lists when a key is saved. */
    val sources: List<BrowseSource>
        get() = BrowseSource.all(store()) + tmdb().let { if (it.connected) BrowseSource.of(listOf(it.source)) else emptyList() }

    /** The genres the chosen types' catalogs offer, by name, in the order they first appear; years and decades some add-ons list as genres are left out. */
    fun genreChoices(all: List<BrowseSource>): List<String> =
        all.filter { it.catalog.type in types }.flatMap { it.genres }.filterNot(::isYearOrEra).distinct()

    /**
     * The years the chosen types' catalogs offer, newest first: a catalog's own year choice, and the years some
     * add-ons list as genres (Cinemeta's "by year" catalog), which the genre list leaves out.
     */
    fun yearChoices(all: List<BrowseSource>): List<String> =
        all.filter { it.catalog.type in types }.flatMap { s -> s.catalog.options("year") + s.genres.filter(::isYearOrEra) }.distinct()
            .sortedByDescending { y -> Regex("""\d+""").find(y)?.value?.toIntOrNull() ?: Int.MIN_VALUE }

    /** Keeps the choices valid for the installed add-ons and loads the first page. */
    fun ensure() = show(choose(types, genres, years))

    /**
     * The next page, read in the model's own scope and off the main thread: a read is never cut off halfway by the
     * page that asked for it, as a catalog cut off would count as ended and is kept for later choices.
     */
    fun more(p: DiscoverPager) {
        scope.launch(Dispatchers.Default) { p.loadMore() }
    }

    /**
     * Discover opened from the side menu: always Movies alone. The genres and years ticked before stay where Movies
     * has them too; the others go.
     */
    fun openOnMovies() = show(choose(setOf(DISCOVER_OPENS_ON), genres, years))

    /** True when this choice is the one on screen. */
    fun isShown(choice: DiscoverChoice): Boolean = pager != null && choice.key == shownKey

    /**
     * Readies a choice while its list is still open, off the main thread: its catalogs start reading and its titles
     * are put together, while nothing on screen changes. The same choice asked for again is the one readied.
     */
    suspend fun prepare(wantedTypes: Set<String>, wantedGenres: Set<String>, wantedYears: Set<String>): DiscoverChoice =
        withContext(Dispatchers.Default) { choose(wantedTypes, wantedGenres, wantedYears) }

    /** Puts a choice on screen: the filters and the titles change together, in one step. */
    fun show(choice: DiscoverChoice) {
        types = choice.types
        genres = choice.genres
        years = choice.years
        if (pager != null && choice.key == shownKey) return
        shownKey = choice.key
        pager = choice.pager
    }

    /** The Type list is open: each type's first page alone is read now, so ticking one finds its titles ready. */
    fun prepareTypes() {
        scope.launch(Dispatchers.Default) {
            val all = sources
            BrowseSource.types(all).filter { it !in types }.forEach { t ->
                val (g, y) = valid(all, setOf(t), genres, years)
                discoverReads(all.map { it.catalog }, setOf(t), g, y).take(DISCOVER_PARALLEL).forEach { want ->
                    val part = read(all[want.index], want.extras)
                    if (part.items.isEmpty() && !part.loading && !part.ended) launch { part.loadMore() }
                }
            }
        }
    }

    private fun valid(all: List<BrowseSource>, ts: Set<String>, gs: Set<String>, ys: Set<String>): Pair<Set<String>, Set<String>> {
        val ofTypes = all.filter { it.catalog.type in ts }
        val offeredGenres = ofTypes.flatMap { it.genres }.filterNot(::isYearOrEra).distinct()
        val offeredYears = ofTypes.flatMap { s -> s.catalog.options("year") + s.genres.filter(::isYearOrEra) }.distinct()
        return gs.filterTo(LinkedHashSet()) { it in offeredGenres } to ys.filterTo(LinkedHashSet()) { it in offeredYears }
    }

    private fun read(source: BrowseSource, extras: Map<String, String>): CatalogPager {
        val key = "${store().revision}/${source.key}?" + extras.toSortedMap().entries.joinToString("&") { "${it.key}=${it.value}" }
        return synchronized(reads) { reads.getOrPut(key) { CatalogPager(source.addon, source.catalog, extras, store()) } }
    }

    /** Plans a choice and readies its titles; the one readied last for the same choice is used again. */
    private fun choose(wantedTypes: Set<String>, wantedGenres: Set<String>, wantedYears: Set<String>): DiscoverChoice {
        val all = sources
        if (all.isEmpty()) return DiscoverChoice(emptySet(), emptySet(), emptySet(), "", null)
        val offeredTypes = BrowseSource.types(all)
        val ts = wantedTypes.filterTo(LinkedHashSet()) { it in offeredTypes }.ifEmpty { setOf(offeredTypes.first()) }
        val (gs, ys) = valid(all, ts, wantedGenres, wantedYears)
        val ofTypes = all.filter { it.catalog.type in ts }
        // Every genre or every year ticked is read as all of them: one read per catalog, not one per choice.
        val readGenres = asAll(gs, ofTypes.flatMap { it.genres }.filterNot(::isYearOrEra).distinct())
        val readYears = asAll(ys, ofTypes.flatMap { s -> s.catalog.options("year") + s.genres.filter(::isYearOrEra) }.distinct())
        val planned = discoverReads(all.map { it.catalog }, ts, readGenres, readYears)
        val key = "${store().revision}/${tmdb().revision}|" + planned.joinToString(",") { all[it.index].key + it.extras + it.keep }
        synchronized(readied) {
            if (key == shownKey) pager?.let { return DiscoverChoice(ts, gs, ys, key, it) }
            readied[key]?.let { return DiscoverChoice(ts, gs, ys, key, it) }
        }
        val parts = planned.map { read(all[it.index], it.extras) }
        val next = DiscoverPager(parts, planned.map { it.keep })
        synchronized(readied) {
            readied[key] = next
            while (readied.size > KEPT_CHOICES) readied.remove(readied.keys.first())
        }
        // Reads of earlier choices are kept to show them at once again, up to a limit; then only these stay.
        synchronized(reads) {
            if (reads.size > KEPT_READS) {
                val keep = parts.toSet()
                reads.values.retainAll { it in keep }
            }
        }
        if (!next.started || next.items.isEmpty()) scope.launch(Dispatchers.Default) { next.loadMore() }
        return DiscoverChoice(ts, gs, ys, key, next)
    }
}

/** A choice of types, genres and years, made valid, with the titles readied for it. */
class DiscoverChoice(val types: Set<String>, val genres: Set<String>, val years: Set<String>, val key: String, val pager: DiscoverPager?)

/** How many readied choices are kept, so going back to one shows the very same titles. */
private const val KEPT_CHOICES = 24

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

/** The type Discover shows each time it is opened. */
const val DISCOVER_OPENS_ON = "movie"

/**
 * Whether Discover is being opened: the page shown changes to it from another (or the app starts on it). Coming back
 * to it from a title or a filter list keeps the same page, so that is never an opening.
 */
internal fun isDiscoverOpening(before: String?, now: String, discover: String): Boolean = now == discover && before != discover
