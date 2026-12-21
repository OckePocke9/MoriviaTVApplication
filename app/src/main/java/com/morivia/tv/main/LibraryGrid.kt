package com.morivia.tv.main

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.BrowseSource
import com.morivia.tv.data.MetaPreview
import com.morivia.tv.data.TmdbStore
import com.morivia.tv.data.TrackList
import com.morivia.tv.data.TrackSource
import com.morivia.tv.data.WATCHLIST
import com.morivia.tv.data.toggled
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.FilterChip
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaIcons
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SelectChip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withPermit

/** The Library's three filters that are ticked in lists, as Discover's: empty means all. */
internal data class LibraryFilters(val types: Set<String> = emptySet(), val genres: Set<String> = emptySet(), val years: Set<String> = emptySet())

/** The two kinds of title the Library's Type list offers; All is its last row. */
internal val LIBRARY_TYPES = listOf("movie", "series")

/** True when [types] lets every kind through: none ticked, or all of them. */
internal fun allTypes(types: Set<String>): Boolean = types.isEmpty() || types.containsAll(LIBRARY_TYPES)

/** The titles of the kinds ticked in [types], in their own order. */
internal fun ofLibraryTypes(items: List<MetaPreview>, types: Set<String>): List<MetaPreview> =
    if (allTypes(types)) items else items.filter { it.type in types }

/**
 * What the Library shows: [items] in the order the library keeps them, filtered and sorted. [addedAt] is when each
 * was saved (Morivia's own library), for Recently added; a service's list is newest first already, so without it
 * Recently added keeps the order. The genres and years ticked are joined: a title with any one of them is kept.
 */
internal fun libraryShown(
    items: List<MetaPreview>,
    addedAt: Map<String, Long>?,
    filters: LibraryFilters,
    seen: String,
    sort: LibrarySort,
    isWatched: (String) -> Boolean,
): List<MetaPreview> {
    val list = ofLibraryTypes(items, filters.types)
        .filter { filters.genres.isEmpty() || it.genres.any { g -> g in filters.genres } }
        .filter { filters.years.isEmpty() || filters.years.any { y -> it.releaseInfo?.startsWith(y) == true } }
        .filter { seen.isEmpty() || isWatched(it.id) == (seen == "yes") }
    return when (sort) {
        LibrarySort.Added -> if (addedAt == null) list else list.sortedByDescending { addedAt[it.id] ?: 0L }
        LibrarySort.Name -> list.sortedBy { it.name.lowercase() }
        LibrarySort.NameBack -> list.sortedByDescending { it.name.lowercase() }
        LibrarySort.Year -> list.sortedByDescending { it.releaseInfo?.take(4) ?: "" }
        LibrarySort.Rating -> list.sortedByDescending { it.imdbRating?.toFloatOrNull() ?: 0f }
    }
}

/** What the page is set to: the ticked filters, the sort and Watched or not. */
internal data class LibraryView(val filters: LibraryFilters, val sort: LibrarySort, val seen: String)

/** The kinds of title the library has, in the Type list's order. */
internal fun libraryKinds(items: List<MetaPreview>): List<String> = LIBRARY_TYPES.filter { k -> items.any { it.type == k } }

/** [f] without the kinds, genres and years none of [items] has. */
internal fun pruneFilters(items: List<MetaPreview>, f: LibraryFilters): LibraryFilters {
    val types = f.types.filterTo(LinkedHashSet()) { k -> items.any { it.type == k } }
    val genres = libraryGenres(items, types).toSet()
    val years = libraryYears(items, types).toSet()
    return LibraryFilters(types, f.genres.filterTo(LinkedHashSet()) { it in genres }, f.years.filterTo(LinkedHashSet()) { it in years })
}

/** The genres the titles of the ticked kinds have, A–Z. */
internal fun libraryGenres(items: List<MetaPreview>, types: Set<String>): List<String> =
    ofLibraryTypes(items, types).flatMap { it.genres }.distinct().sorted()

/** The years the titles of the ticked kinds came out, newest first. */
internal fun libraryYears(items: List<MetaPreview>, types: Set<String>): List<String> =
    ofLibraryTypes(items, types).mapNotNull { it.releaseInfo?.take(4)?.takeIf { y -> y.toIntOrNull() != null } }.distinct().sortedDescending()

private enum class LibraryPicker { TYPE, GENRE, YEAR }

private val SetSaver = androidx.compose.runtime.saveable.listSaver<Set<String>, String>({ it.toList() }, { it.toSet() })

/**
 * The Library page under its name, for Morivia's own library and a tracking service's list alike: three lines of
 * chips (whose library and which list; Type, Genre and Year; how sorted, watched or not and the rest), then the titles
 * as a grid that moves as Show all does. Type, Genre and Year are Discover's own lists, where any number are ticked:
 * the grid holds still while a list is open and fades over to the new titles once it has closed. Every opening of
 * the page from the side menu shows All types from the top, with focus on the first poster.
 */
@Composable
internal fun LibraryBody(
    /** Changes when another list is shown: the genres and years picked for the last one start over. */
    listKey: String,
    titles: List<MetaPreview>?,
    addedAt: Map<String, Long>?,
    failed: Boolean,
    emptyText: Int,
    /** Whose library: [TrackingSources] key, for its mark under the title. */
    source: String,
    sourceName: String,
    /** A title taken out of the library while it had focus hands focus to the one now in its place. */
    followRemoval: Boolean,
    /** The service's list chooser, beside the mark; none for Morivia's own library. */
    listChip: (@Composable (Modifier) -> Unit)?,
    /** OK on the source mark opens the list of libraries; null when there is only Morivia's own. */
    onSwitch: (() -> Unit)?,
    /** Manage lists, beside the list chooser, where the service has it. */
    manageChip: (@Composable (Modifier) -> Unit)?,
    /** Raised when a list of the library's own (which list, Manage lists) has closed: focus goes back to [refocusChip]. */
    refocus: Int = 0,
    refocusChip: String = "",
) {
    val history = AppGraph.history
    val scope = rememberCoroutineScope()
    var types by remember { mutableStateOf<Set<String>>(emptySet()) }
    var genres by rememberSaveable(stateSaver = SetSaver) { mutableStateOf(emptySet()) }
    var years by rememberSaveable(stateSaver = SetSaver) { mutableStateOf(emptySet()) }
    var sort by rememberSaveable { mutableStateOf(LibrarySort.Added) }
    var seen by rememberSaveable { mutableStateOf("") }
    var choosing by remember { mutableStateOf("") }
    var picker by remember { mutableStateOf<LibraryPicker?>(null) }
    var focusKey by rememberSaveable { mutableStateOf("") }
    var restoreKey by remember { mutableStateOf(focusKey) }
    val returns = com.morivia.tv.design.LocalReturns.current
    var landFirst by remember { mutableStateOf(false) }
    // How many times the page was opened from the side menu (see below).
    var openings by remember { mutableIntStateOf(0) }
    LaunchedEffect(returns) { if (returns > 0 && !landFirst) restoreKey = focusKey }
    val grid = rememberLazyGridState()
    val requesters = remember { HashMap<String, FocusRequester>() }
    // Where an opening from the side menu puts focus: the library's card, or Type where the card cannot be chosen.
    fun openingTarget(): FocusRequester? = requesters["chip_source"] ?: requesters["chip_type"]

    // What the grid shows, worked out away from the main thread whenever the titles or the watched marks change. The
    // filters, the sort and Watched or not change it only through [swapTo]: the grid fades over to the new titles.
    fun view() = LibraryView(LibraryFilters(types, genres, years), sort, seen)
    fun work(list: List<MetaPreview>, v: LibraryView) = libraryShown(list, addedAt, v.filters, v.seen, v.sort) { history.isWatched(it) }
    var shown by remember { mutableStateOf(titles?.let { work(it, view().copy(filters = pruneFilters(it, view().filters))) }) }
    var swapping by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // Where a change on its way will leave the page, so a second press counts on from it.
    var target by remember { mutableStateOf<LibraryView?>(null) }
    val shade = remember { androidx.compose.animation.core.Animatable(if (shown == null) 0f else 1f) }
    // Which list the shown titles are of: another list held still until its titles came, then fades over.
    var shownKey by remember { mutableStateOf(listKey) }
    LaunchedEffect(titles) {
        val list = titles ?: run { shown = null; return@LaunchedEffect }
        // Ticks for kinds, genres or years the titles here do not have are dropped.
        val kept = pruneFilters(list, LibraryFilters(types, genres, years))
        if (shown != null && shownKey != listKey) {
            swapping?.cancel()
            target = null
            val next = view().copy(filters = kept)
            val ready = withContext(kotlinx.coroutines.Dispatchers.Default) { work(list, next) }
            repeat(QUIET_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
            shade.animateTo(0f, androidx.compose.animation.core.tween(com.morivia.tv.design.PAGE_FADE_MS))
            types = kept.types
            genres = kept.genres
            years = kept.years
            shown = ready
            shownKey = listKey
            runCatching { grid.scrollToItem(0) }
            repeat(QUIET_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
            shade.animateTo(1f, androidx.compose.animation.core.tween(com.morivia.tv.design.PAGE_FADE_MS))
        }
        shownKey = listKey
        types = kept.types
        genres = kept.genres
        years = kept.years
        snapshotFlow { work(list, androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { view() }) }
            .flowOn(kotlinx.coroutines.Dispatchers.Default)
            .collect { if (swapping?.isActive != true) shown = it }
    }
    val kinds = remember(titles) { libraryKinds(titles.orEmpty()) }
    val offeredGenres = remember(titles, types) { libraryGenres(titles.orEmpty(), types) }
    val offeredYears = remember(titles, types) { libraryYears(titles.orEmpty(), types) }

    // The titles fade in once when they first come (a service's list is read while its spinner shows), and fade over
    // after a filter list closes. Drawn only, per poster, with no layer of its own.
    LaunchedEffect(shown == null) {
        if (shown == null) shade.snapTo(0f) else if (shade.value < 1f && swapping?.isActive != true) {
            shade.animateTo(1f, androidx.compose.animation.core.tween(com.morivia.tv.design.PAGE_FADE_MS))
        }
    }
    fun swapTo(next: LibraryView) {
        val list = titles ?: return
        if (next == (target ?: view())) return
        target = next
        swapping?.cancel()
        swapping = scope.launch {
            try {
                val ready = withContext(kotlinx.coroutines.Dispatchers.Default) { work(list, next) }
                repeat(QUIET_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
                shade.animateTo(0f, androidx.compose.animation.core.tween(com.morivia.tv.design.PAGE_FADE_MS))
                types = next.filters.types
                genres = next.filters.genres
                years = next.filters.years
                sort = next.sort
                seen = next.seen
                shown = ready
                runCatching { grid.scrollToItem(0) }
                repeat(QUIET_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
                shade.animateTo(1f, androidx.compose.animation.core.tween(com.morivia.tv.design.PAGE_FADE_MS))
            } finally {
                if (target == next) target = null
            }
        }
    }

    // Every opening from the side menu: All types, from the top, focus on the first poster (the Type chip when there
    // is none). It happens while the page is still built unseen under the picture of the page left.
    // The page is set back in the same frame the side menu names it, before it is first seen, so it is drawn once:
    // never as it was left and then again from the top. Coming back from a title is no opening.
    LaunchedEffect(Unit) {
        var before: String? = null
        snapshotFlow { AppGraph.mainTab }.collect { now ->
            if (now == MainTab.LIBRARY.name && before != now) {
                landFirst = true
                restoreKey = FOCUS_RESTORED
                if (types.isNotEmpty()) {
                    swapping?.cancel()
                    target = null
                    types = emptySet()
                    titles?.let { list -> shown = work(list, view()) }
                    shade.snapTo(1f)
                }
                runCatching { grid.scrollToItem(0) }
                // Focus on the library's card (Type where it cannot be chosen) at once, so no other light is seen.
                openingTarget()?.let { runCatching { it.requestFocus() } }
                openings++
            }
            before = now
        }
    }
    val ready = shown != null
    LaunchedEffect(openings, ready) {
        if (!landFirst || !ready) return@LaunchedEffect
        if (grid.firstVisibleItemIndex != 0 || grid.firstVisibleItemScrollOffset != 0) runCatching { grid.scrollToItem(0) }
        androidx.compose.runtime.withFrameNanos { }
        val first = openingTarget()
        runCatching { first?.requestFocus() }
        // Past the moment the screen around gives the page its focus back, then Back from a title restores again.
        repeat(LAND_FIRST_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
        landFirst = false
    }

    // A card removed from its own menu takes the focus with it; the card now in its place gets it.
    var pageFocused by remember { mutableStateOf(false) }
    var shownIds by remember { mutableStateOf(shown.orEmpty().map { it.id }) }
    if (followRemoval) LaunchedEffect(shown) {
        val ids = shown.orEmpty().map { it.id }
        val gone = shownIds.indexOf(focusKey.removePrefix("title|")).takeIf { it >= 0 && focusKey.removePrefix("title|") !in ids }
        shownIds = ids
        if (gone == null) return@LaunchedEffect
        delay(150)
        if (pageFocused) return@LaunchedEffect
        val next = ids.getOrNull(gone.coerceAtMost(ids.lastIndex))
        runCatching { (if (next != null) requesters["title|$next"] else requesters["chip_type"])?.requestFocus() }
    }

    // What each chip shows, as in Discover: every name when they fit, else how many are ticked.
    val fits = rememberChipFit()
    val allLabel = stringResource(R.string.streams_all)
    val typeNames = LIBRARY_TYPES.associateWith { typeLabel(it) }
    val typeValue = if (allTypes(types)) allLabel else LIBRARY_TYPES.filter { it in types }.joinToString(", ") { typeNames.getValue(it) }
    val pickedGenres = offeredGenres.filter { it in genres }
    val genreValue = when {
        isAll(genres, offeredGenres) || pickedGenres.isEmpty() -> stringResource(R.string.discover_all_genres)
        else -> pickedGenres.joinToString(", ").takeIf(fits)
            ?: androidx.compose.ui.res.pluralStringResource(R.plurals.discover_genres_count, pickedGenres.size, pickedGenres.size)
    }
    val pickedYears = offeredYears.filter { it in years }
    val yearValue = when {
        isAll(years, offeredYears) || pickedYears.isEmpty() -> stringResource(R.string.discover_all_years)
        else -> com.morivia.tv.data.yearSpans(pickedYears).joinToString(", ").takeIf(fits)
            ?: androidx.compose.ui.res.pluralStringResource(R.plurals.discover_years_count, pickedYears.size, pickedYears.size)
    }

    // A held key moves at the same even pace as in Show all; Up and Down keep the column (see Discover).
    val lastStep = remember { longArrayOf(0L, 0L) }
    val pending = remember { intArrayOf(-1) }
    var catchUp by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val onFocused: (String) -> Unit = { focusKey = it; restoreKey = FOCUS_RESTORED }
    LazyVerticalGrid(
        columns = GridCells.Fixed(PosterColumns),
        state = grid,
        modifier = Modifier.fillMaxSize()
            .onFocusChanged { pageFocused = it.hasFocus }
            // Closing the side menu without choosing a page brings focus back to the very poster or chip it left.
            .focusProperties {
                onEnter = {
                    // Opened from the side menu: focus comes straight to the first poster, never first to the chip
                    // or poster it was on when the page was left.
                    val first = if (landFirst) openingTarget() else null
                    if (first != null) {
                        if (runCatching { first.requestFocus() }.getOrDefault(false)) cancelFocusChange()
                    } else if (requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Right) {
                        val back = requesters[focusKey]
                        if (back != null && runCatching { back.requestFocus() }.getOrDefault(false)) cancelFocusChange()
                    }
                }
            }
            .onPreviewKeyEvent { e ->
                val k = e.nativeKeyEvent
                if (k.action != android.view.KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                val (slot, gap) = when (k.keyCode) {
                    android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> 0 to ROW_STEP_MS
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> 1 to CARD_STEP_MS
                    else -> return@onPreviewKeyEvent false
                }
                if (k.repeatCount > 0) {
                    if (k.eventTime - lastStep[slot] < gap) return@onPreviewKeyEvent true
                    lastStep[slot] = k.eventTime
                }
                if (slot != 0) {
                    pending[0] = -1
                    return@onPreviewKeyEvent false
                }
                val items = shown ?: return@onPreviewKeyEvent false
                val waiting = pending[0].takeIf { it in items.indices }
                if (waiting == null && !focusKey.startsWith("title|")) return@onPreviewKeyEvent false
                val at = waiting ?: items.indexOfFirst { "title|" + it.id == focusKey }
                if (at < 0) return@onPreviewKeyEvent false
                val down = k.keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN
                val target = com.morivia.tv.data.gridStep(at, items.size, PosterColumns, down)
                    ?: return@onPreviewKeyEvent (down || waiting != null)
                val key = "title|" + items[target].id
                if (runCatching { requesters[key]?.requestFocus() == true }.getOrDefault(false)) {
                    pending[0] = -1
                    return@onPreviewKeyEvent true
                }
                // Not laid out yet: the grid glides to the poster, then it takes focus. Keys that come meanwhile count on.
                pending[0] = target
                catchUp?.cancel()
                catchUp = scope.launch {
                    repeat(CATCH_UP_TRIES) {
                        val want = pending[0].takeIf { it in items.indices } ?: return@launch
                        val wantKey = "title|" + items[want].id
                        val seenNow = grid.layoutInfo.visibleItemsInfo.any { it.index - 1 == want }
                        if (seenNow && runCatching { requesters[wantKey]?.requestFocus() == true }.getOrDefault(false)) {
                            pending[0] = -1
                            return@launch
                        }
                        grid.animateScrollToItem((want + 1 - PosterColumns).coerceAtLeast(1))
                    }
                    pending[0] = -1
                }
                true
            },
        contentPadding = PaddingValues(start = 48.dp, end = 48.dp, top = 36.dp, bottom = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
            Column {
                BasicText(stringResource(R.string.tab_library), style = MoriviaText.Display.copy(color = Color.White))
                Spacer(Modifier.height(16.dp))
                // Whose library, and beside it which of its lists and Manage lists, where the library has them.
                Row(Modifier.enterAtStart(), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (onSwitch == null) LibrarySourceMark(source, sourceName, Modifier)
                    else Chip("chip_source", restoreKey, 0, requesters, onFocused) { m -> LibrarySourceMark(source, sourceName, m, onSwitch) }
                    if (listChip != null) Chip("chip_list", restoreKey, 0, requesters, onFocused) { m -> listChip(m) }
                    if (manageChip != null) Chip("chip_manage", restoreKey, 0, requesters, onFocused) { m -> manageChip(m) }
                }
                Spacer(Modifier.height(14.dp))
                // Type, Genre and Year as in Discover, then the sort and Watched or not: one line, which
                // moves sideways if a language makes it longer than the screen.
                val chipsRow = androidx.compose.foundation.lazy.rememberLazyListState()
                LazyRow(
                    state = chipsRow,
                    modifier = Modifier.enterAtStart(chipsRow),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val grow = androidx.compose.animation.core.tween<androidx.compose.ui.unit.IntSize>(com.morivia.tv.design.FOCUS_MS)
                    item("type") {
                        Chip("chip_type", restoreKey, 0, requesters, onFocused) { m ->
                            FilterChip(stringResource(R.string.discover_type), typeValue, { picker = LibraryPicker.TYPE }, m.animateContentSize(grow))
                        }
                    }
                    item("genre") {
                        Chip("chip_genre", restoreKey, 0, requesters, onFocused) { m ->
                            FilterChip(stringResource(R.string.discover_genre), genreValue, { picker = LibraryPicker.GENRE }, m.animateContentSize(grow))
                        }
                    }
                    item("year") {
                        Chip("chip_year", restoreKey, 0, requesters, onFocused) { m ->
                            FilterChip(stringResource(R.string.discover_year), yearValue, { picker = LibraryPicker.YEAR }, m.animateContentSize(grow))
                        }
                    }
                    item("sort") {
                        Chip("chip_sort", restoreKey, 0, requesters, onFocused) { m ->
                            SelectChip(stringResource(sort.labelRes), selected = false, onClick = { choosing = "sort" }, modifier = m)
                        }
                    }
                    item("seen") {
                        Chip("chip_seen", restoreKey, 0, requesters, onFocused) { m ->
                            SelectChip(
                                stringResource(when (seen) { "yes" -> R.string.watched_badge; "no" -> R.string.library_unwatched; else -> R.string.library_any_watched }),
                                selected = seen.isNotEmpty(),
                                onClick = {
                                    val now = (target ?: view()).seen
                                    swapTo((target ?: view()).copy(seen = when (now) { "" -> "yes"; "yes" -> "no"; else -> "" }))
                                },
                                modifier = m,
                            )
                        }
                    }
                }
            }
        }
        val list = shown
        when {
            failed -> item(key = "note", span = { GridItemSpan(maxLineSpan) }) {
                BasicText(stringResource(R.string.tracking_sync_failed), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
            }
            list == null -> item(key = "loading", span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(top = 120.dp), contentAlignment = Alignment.Center) { MoriviaSpinner(size = 28.dp) }
            }
            list.isEmpty() -> item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                BasicText(stringResource(emptyText), modifier = Modifier.padding(top = 8.dp), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
            }
            else -> items(list, key = { it.id }, contentType = { "poster" }) { item ->
                val key = "title|" + item.id
                val requester = remember(item.id) { requesters.getOrPut(key) { FocusRequester() } }
                if (key == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                PosterCard(
                    item,
                    modifier = Modifier
                        .graphicsLayer { alpha = shade.value; compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha }
                        .focusRequester(requester),
                    onFocused = { onFocused(key) },
                )
            }
        }
    }

    if (choosing == "sort") {
        ChoiceDialog(
            stringResource(R.string.library_sort),
            LibrarySort.entries.map { Choice(it.name, stringResource(it.labelRes)) },
            sort.name,
            onPick = {
                choosing = ""
                swapTo((target ?: view()).copy(sort = LibrarySort.valueOf(it)))
            },
            onDismiss = { choosing = "" },
        )
    }
    // Type, Genre and Year: the grid holds still while the list is open; once it has closed the grid fades over.
    val draft = remember { arrayOfNulls<Set<String>>(3) }
    fun close() {
        val base = target ?: view()
        val next = base.copy(filters = LibraryFilters(draft[0] ?: base.filters.types, draft[1] ?: base.filters.genres, draft[2] ?: base.filters.years))
        draft.fill(null)
        picker = null
        swapTo(next)
    }
    when (picker) {
        LibraryPicker.TYPE -> LibraryChoices(
            title = stringResource(R.string.discover_type),
            choices = kinds.map { Choice(it, typeNames.getValue(it)) } + Choice(ALL_CHOICE, allLabel),
            start = types,
            isTicked = { chosen, t -> if (t == ALL_CHOICE) chosen.isEmpty() || chosen.containsAll(kinds) else t in chosen },
            toggle = { chosen, t -> if (t == ALL_CHOICE) emptySet() else com.morivia.tv.data.toggled(chosen, t, keepOne = false) },
            onChange = { draft[0] = it },
            onDismiss = ::close,
        )
        LibraryPicker.GENRE -> LibraryChoices(
            title = stringResource(R.string.discover_genre),
            choices = listOf(Choice(ALL_CHOICE, stringResource(R.string.discover_all_genres))) + offeredGenres.map { Choice(it, it) },
            start = genres,
            isTicked = { chosen, g -> if (g == ALL_CHOICE) isAll(chosen, offeredGenres) else g in chosen },
            toggle = { chosen, g -> if (g == ALL_CHOICE) emptySet() else com.morivia.tv.data.toggled(chosen, g, keepOne = false) },
            onChange = { draft[1] = it },
            onDismiss = ::close,
        )
        LibraryPicker.YEAR -> LibraryChoices(
            title = stringResource(R.string.discover_year),
            choices = listOf(Choice(ALL_CHOICE, stringResource(R.string.discover_all_years))) + offeredYears.map { Choice(it, it) },
            start = years,
            isTicked = { chosen, y -> if (y == ALL_CHOICE) isAll(chosen, offeredYears) else y in chosen },
            toggle = { chosen, y -> if (y == ALL_CHOICE) emptySet() else com.morivia.tv.data.toggled(chosen, y, keepOne = false) },
            onChange = { draft[2] = it },
            onDismiss = ::close,
        )
        null -> Unit
    }
    LaunchedEffect(refocus) { if (refocus > 0) runCatching { requesters[refocusChip]?.requestFocus() } }
    // A closed list gives focus back to its own chip.
    var lastPicker by remember { mutableStateOf<LibraryPicker?>(null) }
    LaunchedEffect(picker) {
        val was = lastPicker
        lastPicker = picker
        if (picker == null && was != null) {
            val chip = when (was) { LibraryPicker.TYPE -> "chip_type"; LibraryPicker.GENRE -> "chip_genre"; LibraryPicker.YEAR -> "chip_year" }
            runCatching { requesters[chip]?.requestFocus() }
        }
    }
}

private const val ALL_CHOICE = "\u0000all"

/** Frames left quiet after a list's window goes and after the new titles are built, before a fade moves. */
private const val QUIET_FRAMES = 2

/** How often the grid glides on to reach a poster asked for by keys faster than it moves. */
private const val CATCH_UP_TRIES = 4

/**
 * Whose library the page shows: a card the size of a chip with the service's own logo, as its maker gives it, and its
 * name, in the service's own colours (never Morivia's theme). With [onSwitch] it can be focused (a white edge and a
 * small lift, never a change to the logo) and OK opens the list of libraries; else it is only a mark.
 */
@Composable
internal fun LibrarySourceMark(source: String, name: String, modifier: Modifier, onSwitch: (() -> Unit)? = null) {
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val light = com.morivia.tv.design.focusLight(focused && onSwitch != null)
    LibrarySourceCard(
        source,
        name,
        modifier
            .graphicsLayer {
                val s = 1f + 0.05f * light
                scaleX = s
                scaleY = s
            }
            .then(if (onSwitch != null) Modifier.clickable(interactionSource = interaction, indication = null, onClick = onSwitch) else Modifier),
        light = light,
        opens = onSwitch != null,
    )
}

/** A library's card: its logo and name on its own colour, the height of a chip. [light] is how much focus shows. */
@Composable
internal fun LibrarySourceCard(source: String, name: String, modifier: Modifier = Modifier, light: Float = 0f, opens: Boolean = false) {
    val look = libraryLook(source)
    val shape = RoundedCornerShape(50)
    Row(
        modifier
            .height(44.dp)
            .clip(shape)
            .then(Modifier.background(look.fill))
            .then(if (look.edge != null) Modifier.border(1.dp, look.edge, shape) else Modifier)
            .drawWithContent {
                drawContent()
                if (light > 0f) drawRoundRect(Color.White, alpha = light, style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx()), cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2))
            }
            .padding(start = 8.dp, end = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val logo = libraryLogo(source)
        if (logo != null) {
            LibraryBadge(logo, tile = if (source == com.morivia.tv.data.TrackingSources.MORIVIA) MoriviaMark.tile else null)
            Spacer(Modifier.width(12.dp))
        } else Spacer(Modifier.width(14.dp))
        BasicText(name, maxLines = 1, style = MoriviaText.Body.copy(color = Color.White))
        if (opens) {
            Spacer(Modifier.width(8.dp))
            Image(MoriviaIcons.ChevronDown, contentDescription = null, modifier = Modifier.size(20.dp), colorFilter = ColorFilter.tint(Color.White))
        }
    }
}

/**
 * A service's logo at the start of its card, drawn as Settings → Tracking draws it: on a rounded square of its own,
 * smoothed when made smaller from the full picture, at a whole number of pixels and with no layer that scales it.
 */
@Composable
private fun LibraryBadge(@androidx.annotation.DrawableRes logo: Int, tile: Color?) {
    val picture = androidx.compose.ui.graphics.ImageBitmap.imageResource(logo)
    val painter = remember(picture) {
        androidx.compose.ui.graphics.painter.BitmapPainter(picture, filterQuality = androidx.compose.ui.graphics.FilterQuality.High)
    }
    val shape = RoundedCornerShape(8.dp)
    val side = with(androidx.compose.ui.platform.LocalDensity.current) { BADGE_PX.toDp() }
    if (tile == null) {
        androidx.compose.foundation.Image(painter, null, Modifier.size(side).clip(shape))
    } else {
        val inner = with(androidx.compose.ui.platform.LocalDensity.current) { (BADGE_PX * 3 / 4).toDp() }
        Box(Modifier.size(side).clip(shape).background(tile, shape), contentAlignment = Alignment.Center) {
            androidx.compose.foundation.Image(painter, null, Modifier.size(inner))
        }
    }
}

/** The logo's side in screen pixels: 32 dp on a 1080p screen, always whole. */
private val BADGE_PX: Int
    @Composable get() = with(androidx.compose.ui.platform.LocalDensity.current) { 32.dp.roundToPx() }

/** A library card's colours: the ones its service uses for its own logo (as Settings → Tracking shows them). */
private class LibraryLook(val fill: Color, val edge: Color?)

private fun libraryLook(source: String): LibraryLook = when (source) {
    com.morivia.tv.data.TrackingSources.TRAKT -> LibraryLook(TraktMark.color, null)
    // Simkl's own colour is near black: a soft light edge keeps the card in sight on the dark page.
    com.morivia.tv.data.TrackingSources.SIMKL -> LibraryLook(Color(0xFF0C0F11), Color(0x33FFFFFF))
    com.morivia.tv.data.TrackingSources.MDBLIST -> LibraryLook(MdblistMark.color, null)
    else -> LibraryLook(MoriviaMark.tile ?: Color(0xFF0D1024), MoriviaMark.color)
}

/** A library's own logo as the app has it from its maker, or null while only its name is shown. */
internal fun libraryLogo(source: String): Int? = when (source) {
    com.morivia.tv.data.TrackingSources.MORIVIA -> R.drawable.morivia_mark
    com.morivia.tv.data.TrackingSources.TRAKT -> R.drawable.logo_trakt
    com.morivia.tv.data.TrackingSources.SIMKL -> R.drawable.logo_simkl
    com.morivia.tv.data.TrackingSources.MDBLIST -> R.drawable.logo_mdblist
    else -> null
}

/** The libraries that can be switched between, always in this order: the connected services, then Morivia's own. */
internal val LIBRARY_ORDER = listOf(
    com.morivia.tv.data.TrackingSources.TRAKT,
    com.morivia.tv.data.TrackingSources.SIMKL,
    com.morivia.tv.data.TrackingSources.MDBLIST,
    com.morivia.tv.data.TrackingSources.MORIVIA,
)

/** The libraries offered: the connected services in [LIBRARY_ORDER], and Morivia's own last. */
internal fun libraryChoices(connected: Set<String>): List<String> =
    LIBRARY_ORDER.filter { it == com.morivia.tv.data.TrackingSources.MORIVIA || it in connected }

/** The library shown for [chosen]: itself while it is connected, else the next connected one after it, else Morivia's. */
internal fun libraryShownSource(chosen: String, connected: Set<String>): String {
    val choices = libraryChoices(connected)
    if (chosen in choices) return chosen
    val from = LIBRARY_ORDER.indexOf(chosen).coerceAtLeast(0)
    return LIBRARY_ORDER.drop(from + 1).firstOrNull { it in choices } ?: com.morivia.tv.data.TrackingSources.MORIVIA
}


/** A veil of the page's own colour over the Library while it switches library; drawn, so nothing gets a layer. */
@Composable
internal fun LibraryVeil(modifier: Modifier, color: Color, amount: () -> Float) {
    Box(modifier.drawBehind { val a = amount(); if (a > 0f) drawRect(color, alpha = a) })
}

private fun isAll(chosen: Set<String>, offered: List<String>): Boolean = chosen.isEmpty() || chosen.containsAll(offered)

/**
 * The Library's own list of choices where any number can be ticked, made as Discover's where any number can be ticked: OK ticks or unticks and the list stays open, Back
 * closes it. Focus starts on the first ticked choice. The order never changes while it is open. A tick changes only
 * its own row (and "All"); nothing behind the list moves. A tick that is refused (the last type) gives a soft nudge.
 */
@Composable
internal fun LibraryChoices(
    title: String,
    choices: List<Choice>,
    start: Set<String>,
    isTicked: (Set<String>, String) -> Boolean,
    toggle: (Set<String>, String) -> Set<String>?,
    onChange: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
    onTick: () -> Unit = {},
    onClosing: () -> Unit = {},
    /** One choice only: a pick closes the list (the Library's source). */
    closeOnPick: Boolean = false,
    /** A logo at the start of a row, by its key. */
    logos: Map<String, Int> = emptyMap(),
    /** Draws a row's own card in place of its name (the libraries). */
    card: (@Composable (String) -> Unit)? = null,
) {
    val shown = remember { choices }
    val chosen = remember { arrayOf(start) }
    // One small state per row: a tick writes only the rows whose mark changes, so only they are drawn again.
    val marks = remember { shown.associate { it.key to mutableStateOf(isTicked(start, it.key)) } }
    val first = remember { shown.indexOfFirst { isTicked(start, it.key) }.coerceAtLeast(0) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = (first - 2).coerceAtLeast(0))
    val requester = remember { FocusRequester() }
    com.morivia.tv.design.MoriviaDialog(onDismiss = onDismiss, width = 560.dp, dim = com.morivia.tv.design.DialogDim.Soft, onClosing = onClosing) {
        LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
        val closeNow = com.morivia.tv.design.LocalDialogClose.current
        BasicText(title, style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(18.dp))
        androidx.compose.foundation.lazy.LazyColumn(
            state = list,
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 372.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(shown, key = { _, c -> c.key }) { index, choice ->
                val mark = marks.getValue(choice.key)
                LibraryTickRow(
                    choice.label,
                    ticked = mark,
                    logo = logos[choice.key],
                    card = card?.let { draw -> { draw(choice.key) } },
                    modifier = if (index == first) Modifier.focusRequester(requester) else Modifier,
                    onToggle = remember(choice.key) {
                        {
                            onTick()
                            val next = toggle(chosen[0], choice.key)
                            if (next != null && next != chosen[0]) {
                                chosen[0] = next
                                marks.forEach { (key, state) -> isTicked(next, key).let { if (state.value != it) state.value = it } }
                                onChange(next)
                            }
                            if (closeOnPick && next != null) closeNow(onDismiss)
                            next != null
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun LibraryTickRow(label: String, ticked: androidx.compose.runtime.State<Boolean>, modifier: Modifier, logo: Int? = null, card: (@Composable () -> Unit)? = null, onToggle: () -> Boolean) {
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val light = com.morivia.tv.design.focusLight(focused)
    val ink = androidx.compose.ui.graphics.lerp(Color.White, MoriviaColors.InkDark, light)
    val tick by androidx.compose.animation.core.animateFloatAsState(if (ticked.value) 1f else 0f, com.morivia.tv.design.focusMotion(), label = "tick")
    val nudge = remember { androidx.compose.animation.core.Animatable(0f) }
    val scope = rememberCoroutineScope()
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(16.dp))
            .drawBehind { drawRect(Color.White, alpha = light) }
            .clickable(interactionSource = interaction, indication = null) {
                if (!onToggle()) scope.launch {
                    nudge.animateTo(1f, com.morivia.tv.design.focusMotion(NUDGE_MS))
                    nudge.animateTo(0f, com.morivia.tv.design.focusMotion(NUDGE_MS))
                }
            }
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (logo != null) {
            Image(androidx.compose.ui.res.painterResource(logo), contentDescription = null, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(14.dp))
        }
        if (card != null) Box(Modifier.weight(1f)) { card() }
        else BasicText(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Body.copy(color = ink), modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        // The mark's place is always kept, so the name never moves as it comes and goes. Its motion is drawn only.
        Image(
            MoriviaIcons.Check,
            contentDescription = null,
            modifier = Modifier.size(22.dp).graphicsLayer {
                alpha = tick
                val s = (0.6f + 0.4f * tick) * (1f - 0.18f * nudge.value)
                scaleX = s
                scaleY = s
            },
            colorFilter = ColorFilter.tint(ink),
        )
    }
}

/** Half of the soft nudge a refused tick gives. */
private const val NUDGE_MS = 130

/** Gives a filter chip its focus key, so the page can put focus back on it. */
@Composable
private fun Chip(key: String, restoreKey: String, opening: Int, requesters: HashMap<String, FocusRequester>, onFocused: (String) -> Unit, content: @Composable (Modifier) -> Unit) {
    val requester = remember { FocusRequester() }
    requesters[key] = requester
    // Asked again at each opening of Discover, even when focus was last on this same chip.
    if (key == restoreKey) LaunchedEffect(opening) { runCatching { requester.requestFocus() } }
    content(Modifier.focusRequester(requester).onFocusChanged { if (it.isFocused) onFocused(key) })
}

/** True when a chip's names fit its width; else the chip shows how many are ticked. */
@Composable
private fun rememberChipFit(): (String) -> Boolean {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val max = with(androidx.compose.ui.platform.LocalDensity.current) { CHIP_TEXT_MAX.roundToPx() }
    return { text -> measurer.measure(text, MoriviaText.Body, maxLines = 1).size.width <= max }
}

/** The widest a chip's value may be before it shows a count instead. */
private val CHIP_TEXT_MAX = 380.dp
