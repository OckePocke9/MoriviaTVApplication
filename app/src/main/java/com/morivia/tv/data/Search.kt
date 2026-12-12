package com.morivia.tv.data

import androidx.compose.runtime.getValue
import androidx.core.content.edit
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The titles of one type (Movies, Series…) found by a search. */
data class SearchGroup(val type: String, val items: List<MetaPreview>)

sealed interface SearchResult {
    /** Nothing typed yet. */
    data object Idle : SearchResult

    /** No installed add-on has a catalog that can search. */
    data object NoSources : SearchResult

    data class Done(
        val query: String,
        val top: MetaPreview?,
        val groups: List<SearchGroup>,
    ) : SearchResult
}

/**
 * Search across every installed add-on whose catalogs accept a search word.
 * Typing waits a moment before it searches; pressing Search on the keyboard searches at once.
 * Results are kept while the user visits other tabs.
 */
class SearchModel(
    private val scope: CoroutineScope,
    private val store: () -> AddonStore,
    private val tmdb: () -> TmdbStore,
    private val media: () -> MediaStore,
    /** The open profile's place for its recent searches; null when no profile is open. */
    private val historyPrefs: () -> android.content.SharedPreferences? = { null },
) {

    /** Bumped when the recent searches change, so the screen reads them again. */
    var historyVersion by androidx.compose.runtime.mutableIntStateOf(0)
        private set

    /** The open profile's recent searches, newest first. */
    fun recent(): List<String> =
        historyPrefs()?.getString(KEY_RECENT, null)?.split('\n')?.filter { it.isNotBlank() }.orEmpty()

    fun clearRecent() {
        historyPrefs()?.edit { remove(KEY_RECENT) }
        historyVersion++
    }

    /**
     * Keeps a search that found something. A search runs at each pause in typing, so the shorter
     * words typed on the way ("bre", "break") give way to the one landed on ("breaking bad").
     */
    private fun remember(q: String) {
        val prefs = historyPrefs() ?: return
        val kept = recent().filterNot { it.equals(q, ignoreCase = true) || q.startsWith(it, ignoreCase = true) }
        val list = (listOf(q) + kept).take(MAX_RECENT)
        prefs.edit { putString(KEY_RECENT, list.joinToString("\n")) }
        historyVersion++
    }

    /** Searches one of the recent searches again. */
    fun searchAgain(q: String) {
        query = q
        start(0)
    }

    var query by mutableStateOf("")
        private set
    var result by mutableStateOf<SearchResult>(SearchResult.Idle)
        private set
    var loading by mutableStateOf(false)
        private set
    private var job: Job? = null

    fun type(text: String) {
        query = text
        start(TYPING_PAUSE_MS)
    }

    fun submit() {
        val done = result as? SearchResult.Done
        if (done != null && done.query == query.trim() && !loading) return
        start(0)
    }

    private fun start(wait: Long) {
        job?.cancel()
        val q = query.trim()
        if (q.isEmpty()) {
            loading = false
            result = SearchResult.Idle
            return
        }
        job = scope.launch {
            delay(wait)
            loading = true
            val addons = store()
            val sources = (media().sources() + addons.addons).flatMap { addon ->
                addon.catalogs
                    .filter { c -> c.supports("search") && c.extras.none { it.required && it.name != "search" } }
                    .map { addon to it }
            }
            val database = tmdb().takeIf { it.connected }
            if (sources.isEmpty() && database == null) {
                result = SearchResult.NoSources
                loading = false
                return@launch
            }
            val known = async { database?.searchKnown(q).orEmpty() }
            val fromDatabase = async { known.await().map { it.first } }
            val lists = sources.map { (addon, catalog) ->
                async { runCatching { addons.catalog(addon, catalog, mapOf("search" to q)) }.getOrDefault(emptyList()) }
            }.awaitAll()

            // One group per type, each title once, in the add-ons' order. Movies and series come first.
            val seen = HashSet<String>()
            val byType = LinkedHashMap<String, MutableList<MetaPreview>>()
            lists.forEach { list ->
                list.forEach { item -> if (seen.add("${item.type}/${item.id}")) byType.getOrPut(item.type) { mutableListOf() }.add(item) }
            }
            // TMDB adds what the add-ons did not find (matched by name and year), and people.
            val names = byType.values.flatten().mapTo(HashSet()) { sameTitle(it) }
            fromDatabase.await().forEach { item ->
                if (item.type == TmdbStore.PERSON || names.add(sameTitle(item))) byType.getOrPut(item.type) { mutableListOf() }.add(item)
            }
            val order = listOf("movie", "series")
            val groups = byType.entries
                .sortedBy { (type, _) -> order.indexOf(type).let { if (it < 0) order.size else it } }
                .map { (type, items) -> SearchGroup(type, if (type in order) newestFirst(items, q) else items) }
            val all = groups.flatMap { it.items }
            // Of the titles named exactly so, the best known: TMDB lists its search by popularity,
            // so its order decides (the series "Dexter" wins over a little-known film of the same name);
            // without TMDB, one with a poster and the highest rating.
            val popular = fromDatabase.await().mapIndexed { i, item -> sameTitle(item) to i }.toMap()
            // A title named exactly so: the newest one that is out ("Batman" gives the latest Batman film).
            // Of those out, the best known: most votes at TMDB (the series Silo over a little-known 2024 film SILO;
            // "Batman" still gives The Batman); without TMDB, the newest.
            val named = all.filter { it.type in order && core(it.name) == core(q) }
            val out = named.filter { released(it) }
            val votes = known.await().associate { (item, n) -> sameTitle(item) to n }
            val top = out.filter { (votes[sameTitle(it)] ?: 0) > 0 }.maxByOrNull { votes.getValue(sameTitle(it)) }
                ?: out.maxByOrNull { year(it) }
                ?: named.maxByOrNull { year(it) }
                ?: all.filter { it.name.equals(q, ignoreCase = true) }
                .sortedWith(
                    compareBy<MetaPreview> { popular[sameTitle(it)] ?: Int.MAX_VALUE }
                        .thenByDescending { it.poster != null }
                        .thenByDescending { it.imdbRating?.toDoubleOrNull() ?: 0.0 },
                )
                .firstOrNull()
                ?: lists.firstOrNull { it.isNotEmpty() }?.first()
                ?: all.firstOrNull()
            result = SearchResult.Done(q, top, groups)
            loading = false
            if (groups.isNotEmpty() && q.length >= MIN_REMEMBERED) remember(q.replace('\n', ' '))
        }
    }

    /**
     * Movies or series with every word searched for in their name, newest out first and those not out yet after them;
     * the rest follow in the order they were found.
     */
    private fun newestFirst(items: List<MetaPreview>, q: String): List<MetaPreview> {
        val words = core(q).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return items
        val (named, rest) = items.partition { item -> core(item.name).split(' ').let { name -> words.all { it in name } } }
        val ordered = named.sortedWith(compareByDescending<MetaPreview> { released(it) }.thenByDescending { year(it) })
        return ordered + rest
    }

    /** The year a title came out, or 0 when not known. */
    private fun year(item: MetaPreview): Int = item.releaseInfo?.take(4)?.toIntOrNull() ?: 0

    /** Out by now, as far as the year tells; a title with no year counts as not out. */
    private fun released(item: MetaPreview): Boolean = year(item) in 1..java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)

    /** A name to compare: lower case, letters and digits only, without a leading "The", "A" or "An". */
    private fun core(name: String): String = name.lowercase()
        .replace(NOT_WORD, " ").trim()
        .removePrefix("the ").removePrefix("an ").removePrefix("a ")
        .trim()

    private fun sameTitle(item: MetaPreview) = "${item.type}/${item.name.lowercase()}/${item.releaseInfo?.take(4)}"

    private companion object {
        const val TYPING_PAUSE_MS = 700L
        const val KEY_RECENT = "recent"
        const val MAX_RECENT = 8
        const val MIN_REMEMBERED = 2
        val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
    }
}
