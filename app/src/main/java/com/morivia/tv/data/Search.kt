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

/** One row of results: the titles of one kind (Movies, Series…) found by a search. */
data class SearchGroup(val type: String, val items: List<MetaPreview>)

sealed interface SearchResult {
    /** Nothing typed yet. */
    data object Idle : SearchResult

    /** No installed add-on has a catalog that can search. */
    data object NoSources : SearchResult

    data class Done(
        val query: String,
        /** The best known titles of the name, up to five. */
        val top: List<MetaPreview>,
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

    /** Takes one search out of the recent searches. */
    fun forgetRecent(q: String) {
        val prefs = historyPrefs() ?: return
        prefs.edit { putString(KEY_RECENT, recent().filter { it != q }.joinToString("\n")) }
        historyVersion++
    }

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

    /** Starts over with an empty field, as when another profile is picked. */
    fun reset() {
        job?.cancel()
        query = ""
        loading = false
        result = SearchResult.Idle
    }

    fun type(text: String) {
        // While letters are being deleted no search runs in between: the results it would show made the keyboard
        // stop deleting every few letters. The search runs once deleting has paused a while.
        val deleting = text.length < query.length && query.startsWith(text)
        query = text
        start(if (deleting) DELETING_PAUSE_MS else TYPING_PAUSE_MS)
    }

    /** Words heard so far while the viewer talks: shown at once and searched after a very short pause. */
    fun hear(text: String) {
        if (text == query) return
        query = text
        start(SPEAKING_PAUSE_MS)
    }

    fun submit() {
        val done = result as? SearchResult.Done
        if (done != null && done.query == query.trim() && !loading) return
        start(0)
    }

    private fun start(wait: Long) {
        job?.cancel()
        val q = query.trim()
        // Only commas, dots or other marks (one keyboard press too many) is no search, and finds nothing to report.
        if (q.none { it.isLetterOrDigit() }) {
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
            val people = async { database?.searchPeople(q).orEmpty() }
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
            // Every person matching the search, not only the few the mixed search gives.
            val morePeople = people.await()
            if (morePeople.isNotEmpty()) byType[TmdbStore.PERSON] = allPeople(byType[TmdbStore.PERSON].orEmpty(), morePeople).toMutableList()
            val order = listOf("movie", "series")
            val votes = known.await().associate { (item, n) -> sameTitle(item) to n }
            // Names written a little differently at TMDB and in the add-on (an apostrophe, a year range) still match.
            val votesByName = known.await().groupBy({ (item, _) -> "${item.type}/${core(item.name)}" }, { it.second }).mapValues { it.value.max() }
            fun votesOf(item: MetaPreview) = votes[sameTitle(item)] ?: votesByName["${item.type}/${core(item.name)}"] ?: 0
            val all = byType.values.flatten()
            // Of the titles named exactly so, the best known: TMDB lists its search by popularity,
            // so its order decides (the series "Dexter" wins over a little-known film of the same name);
            // without TMDB, one with a poster and the highest rating.
            val popular = fromDatabase.await().mapIndexed { i, item -> sameTitle(item) to i }.toMap()
            // A title named exactly so: the newest one that is out ("Batman" gives the latest Batman film).
            // Of those out, the best known: most votes at TMDB (the series Silo over a little-known 2024 film SILO;
            // "Batman" still gives The Batman); without TMDB, the newest.
            val named = all.filter { it.type in order && core(it.name) == core(q) }
            val out = named.filter { released(it) }
            // A far better known title that begins with the words ("Frieren" gives Frieren: Beyond Journey's End,
            // not a little-known 1996 film named just Frieren without a poster).
            val exactBest = out.maxOfOrNull { votesOf(it) } ?: 0
            val begins = all.filter { it.type in order && released(it) && core(it.name).startsWith(core(q) + " ") }
            val longer = begins.maxByOrNull { votesOf(it) }
                ?.takeIf { votesOf(it).let { n -> n >= 100 && n > exactBest * 20 } }
            val top = longer
                ?: out.filter { (votes[sameTitle(it)] ?: 0) > 0 }.maxByOrNull { votes.getValue(sameTitle(it)) }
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
            // Top results: the best known titles of the name, movies and series together, up to MAX_TOP. The one picked
            // above leads; then the famous ones with every word searched for, by TMDB's vote count.
            val most = all.maxOfOrNull { votesOf(it) } ?: 0
            // A person named just so ("adam sandler") leads the top results with their photo.
            // The owner, 2026-12-20: Top results are movies and series only; people have their own row.
            val tops = (listOfNotNull(top?.takeIf { it.type in order }) + all
                .filter { it.type in order && matchesWords(q, it) && votesOf(it).let { n -> n >= FAMOUS_VOTES && n * 20 >= most } }
                .sortedByDescending { votesOf(it) } +
                // The owner, 2026-12-20: always up to five. The row is filled with the next movies and series that have
                // every word searched for, best known first by TMDB's vote count, then the rest in the add-ons' order.
                all.filter { it.type in order && it.type != TmdbStore.PERSON && matchesWords(q, it) }.sortedByDescending { votesOf(it) } +
                all.filter { it.type in order && it.type != TmdbStore.PERSON })
                .distinct()
                .take(MAX_TOP)
            // Then one row per kind (Movies, Series, …), without the top results, in the order the add-ons gave them.
            val groups = byType.entries
                .sortedBy { (type, _) -> order.indexOf(type).let { if (it < 0) order.size else it } }
                // A person among the top results stays in People too, under Series.
                .mapNotNull { (type, items) -> searchRow(type, items.filterNot { it in tops && it.type != TmdbStore.PERSON }) }
            Diag.log { "search '$q' top=${tops.joinToString(" | ") { "${it.name} (${year(it)})" }}" }
            groups.forEach { g -> Diag.log { "search '$q' row ${g.type}: " + g.items.joinToString(" | ") { "${it.name} (${year(it)})" } } }
            result = SearchResult.Done(q, tops, groups)
            loading = false
            if (groups.isNotEmpty() && q.length >= MIN_REMEMBERED) remember(q.replace('\n', ' '))
        }
    }

    /** Out by now, as far as the year tells; a title with no year counts as not out. */
    private fun released(item: MetaPreview): Boolean = year(item) in 1..java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)

    private fun sameTitle(item: MetaPreview) = "${item.type}/${item.name.lowercase()}/${item.releaseInfo?.take(4)}"

    private companion object {
        const val TYPING_PAUSE_MS = 700L
        const val DELETING_PAUSE_MS = 1500L
        const val SPEAKING_PAUSE_MS = 250L
        const val KEY_RECENT = "recent"
        const val MAX_RECENT = 8
        /** At least this many votes at TMDB, and a twentieth of the best known, makes a title famous. */
        const val FAMOUS_VOTES = 500
        const val MIN_REMEMBERED = 2
        /** At most this many top results. */
        const val MAX_TOP = 5
    }
}

/** The people of a search: those of TMDB's people search in its order, then any other the mixed search found, each once. */
internal fun allPeople(fromMixed: List<MetaPreview>, fromPeopleSearch: List<MetaPreview>): List<MetaPreview> =
    (fromPeopleSearch + fromMixed).distinctBy { it.id }

/** The row of one kind of title, in the add-ons' own order. None when empty. */
internal fun searchRow(type: String, items: List<MetaPreview>): SearchGroup? =
    if (items.isEmpty()) null else SearchGroup(type, items)

/** Every word searched for is in the title's name ("batman" is in "The Lego Batman Movie"). */
internal fun matchesWords(q: String, item: MetaPreview): Boolean {
    val name = core(item.name).split(' ')
    return core(q).split(' ').filter { it.isNotEmpty() }.all { it in name }
}

/** The year a title came out, or 0 when not known. */
internal fun year(item: MetaPreview): Int = item.releaseInfo?.take(4)?.toIntOrNull() ?: 0

/**
 * A name to compare: lower case, letters and digits only, accents dropped ("Amélie" is "amelie"), without a
 * leading "The", "A" or "An".
 */
internal fun core(name: String): String = java.text.Normalizer.normalize(name.lowercase(), java.text.Normalizer.Form.NFD)
    .replace(MARKS, "")
    .replace(NOT_WORD, " ").trim()
    .removePrefix("the ").removePrefix("an ").removePrefix("a ")
    .trim()

private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
private val MARKS = Regex("\\p{M}+")

/**
 * Words said through the keyboard's microphone (hold the remote's microphone button while the keyboard is up) come
 * into the field after what stands there, a word or more at once and after a space. Letters typed one by one never
 * come that way, nor does a space or a deleted letter. Returns the words said, or null when [now] is typing.
 */
internal fun spokenAfter(before: String, now: String): String? {
    if (before.isBlank() || !now.startsWith(before)) return null
    val added = now.substring(before.length)
    if (added.firstOrNull()?.isWhitespace() != true) return null
    return added.trim().takeIf { words -> words.count { it.isLetterOrDigit() } >= 2 }
}

/**
 * After the keyboard's microphone has started over [hidden] text: the words said so far, or null once the field no
 * longer holds that text at its start (it was deleted into), when the field is back to plain typing.
 */
internal fun saidOver(hidden: String, now: String): String? =
    if (now.startsWith(hidden)) now.substring(hidden.length).trim() else null

/** The remote's keys that can start the keyboard's or the system's voice input. */
internal fun isVoiceKey(keyCode: Int): Boolean = keyCode == 84 || keyCode == 219 || keyCode == 231 || keyCode == 319

/** What the keyboard does to the field, as far as telling speech from typing goes. */
internal enum class ImeEdit { Commit, Compose, FinishComposing }

/** A key on the remote this recently means the keyboard is being typed on, never spoken to. */
internal const val KEY_QUIET_MS = 700L
/** The keyboard tidies up right after it opens; that is never speech. */
internal const val OPEN_QUIET_MS = 800L
/** Nor is its answer to a change the app made to the field itself. */
internal const val APP_QUIET_MS = 1000L

/**
 * Whether the keyboard's own call is speech. Holding the remote's microphone while the keyboard is up starts the
 * keyboard's listening, which first closes any word in progress with no key pressed, and later puts the words said
 * in at once, also with no key pressed. Typing always comes with a key, a letter at a time.
 */
internal fun speechSign(
    edit: ImeEdit,
    length: Int,
    composing: Boolean,
    sinceKeyMs: Long,
    sinceOpenMs: Long,
    sinceAppEditMs: Long,
    /** Text in the field, the app in front and the keyboard up: a screen saver or another app coming over the page closes the word too. */
    fieldHasText: Boolean,
): Boolean {
    if (!fieldHasText || sinceKeyMs < KEY_QUIET_MS || sinceAppEditMs < APP_QUIET_MS) return false
    return when (edit) {
        ImeEdit.FinishComposing -> sinceOpenMs >= OPEN_QUIET_MS
        ImeEdit.Commit, ImeEdit.Compose -> !composing && length >= 2
    }
}
