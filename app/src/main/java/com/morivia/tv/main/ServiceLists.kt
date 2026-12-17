package com.morivia.tv.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.data.MetaPreview
import com.morivia.tv.data.TrackList
import com.morivia.tv.data.TrackSource
import com.morivia.tv.data.WATCHLIST
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SelectChip
import kotlinx.coroutines.CancellationException

/**
 * A tracking service's lists in the Library: the lists as chips, then the same choices as Morivia's own library
 * (type, order, genre, year, watched or not), worked out here on the list's titles, and the titles below.
 */
@Composable
internal fun ServiceLists(service: TrackSource, sourceName: String) {
    var lists by remember(service) { mutableStateOf<List<TrackList>>(emptyList()) }
    var chosen by rememberSaveable(service.label) { mutableStateOf("") }
    var titles by remember(service) { mutableStateOf<List<MetaPreview>?>(null) }
    var failed by remember(service) { mutableStateOf(false) }
    var focusKey by rememberSaveable(service.label) { mutableStateOf("") }
    var restoreKey by remember(service) { mutableStateOf(focusKey) }
    // Back from a title shows this page as it was left; focus goes back to the card that had it.
    val returns = com.morivia.tv.design.LocalReturns.current
    // Opening the page from the side menu always lands on the first title, top left (Oscar, 2026-12-17); only Back
    // from a title goes back to the card that had focus.
    val opened = AppGraph.mainTab == MainTab.LIBRARY.name
    var landFirst by remember { mutableStateOf(false) }
    LaunchedEffect(opened) { landFirst = opened }
    LaunchedEffect(returns) { if (returns > 0 && !landFirst) restoreKey = focusKey }
    val grid = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val firstTitle = remember { FocusRequester() }

    var type by rememberSaveable { mutableStateOf(LibraryType.All) }
    var sort by rememberSaveable { mutableStateOf(LibrarySort.Added) }
    var genre by rememberSaveable { mutableStateOf("") }
    var year by rememberSaveable { mutableStateOf("") }
    var seen by rememberSaveable { mutableStateOf("") }
    var choosing by remember { mutableStateOf("") }
    var filteredFor by rememberSaveable { mutableStateOf("") }

    var managing by remember(service) { mutableStateOf(false) }
    var revision by remember(service) { mutableIntStateOf(0) }
    LaunchedEffect(service, revision) {
        lists = try {
            service.lists()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The list of lists did not answer; the watchlist may still.
            listOf(TrackList(WATCHLIST, AppGraph.text(R.string.list_watchlist)))
        }
    }
    val visible = lists.filter { it.id == WATCHLIST || listKey(service, it) !in AppGraph.settings.hiddenServiceLists }
    val current = visible.firstOrNull { it.id == chosen } ?: visible.firstOrNull()
    LaunchedEffect(service, current?.id) {
        val list = current ?: return@LaunchedEffect
        // Another list or service: a genre or year picked for the last one may not exist here, so they start over.
        val shown = service.label + "/" + list.id
        if (filteredFor.isNotEmpty() && filteredFor != shown) { genre = ""; year = "" }
        filteredFor = shown
        titles = null
        failed = false
        try {
            titles = service.items(list.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
        }
    }

    // Laid out as Morivia's own library: which list and the kind of title on the first line; how
    // the titles are sorted and filtered on the second, with managing the lists last.
    val entry101 = androidx.compose.foundation.lazy.rememberLazyListState()
    LazyRow(
        state = entry101,
        modifier = Modifier.enterAtStart(entry101),
        contentPadding = PaddingValues(horizontal = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item("source") { SourceLabel(sourceName) }
        if (current != null) {
            item("list") {
                SelectChip(current.name, selected = false, onClick = { choosing = "list" }, opensList = true)
            }
        }
        items(LibraryType.entries, key = { "type/" + it.name }) { t ->
            SelectChip(stringResource(t.labelRes), selected = t == type, onClick = { type = t })
        }
    }
    if (managing) ManageListsDialog(service, onChanged = { revision++ }) { managing = false }
    val history = AppGraph.history
    val ofType = titles?.filter { type.type == null || it.type == type.type }
    val genres = ofType.orEmpty().flatMap { it.genres }.distinct().sorted()
    val years = ofType.orEmpty().mapNotNull { it.releaseInfo?.take(4)?.takeIf { y -> y.toIntOrNull() != null } }.distinct().sortedDescending()
    Spacer(Modifier.height(10.dp))
    val entry120 = androidx.compose.foundation.lazy.rememberLazyListState()
    LazyRow(
        state = entry120,
        modifier = Modifier.enterAtStart(entry120),
        contentPadding = PaddingValues(horizontal = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item("sort") { SelectChip(stringResource(sort.labelRes), selected = false, onClick = { choosing = "sort" }) }
        item("genre") {
            SelectChip(genre.ifEmpty { stringResource(R.string.discover_all_genres) }, selected = genre.isNotEmpty(), onClick = { choosing = "genre" })
        }
        item("year") {
            SelectChip(year.ifEmpty { stringResource(R.string.discover_all_years) }, selected = year.isNotEmpty(), onClick = { choosing = "year" })
        }
        item("seen") {
            SelectChip(
                stringResource(when (seen) { "yes" -> R.string.watched_badge; "no" -> R.string.library_unwatched; else -> R.string.library_any_watched }),
                selected = seen.isNotEmpty(),
                onClick = { seen = when (seen) { "" -> "yes"; "yes" -> "no"; else -> "" } },
            )
        }
        item("manage") { SelectChip(stringResource(R.string.lists_manage), selected = false, onClick = { managing = true }) }
    }
    if (choosing == "list") {
        ChoiceDialog(
            stringResource(R.string.library_choose_list),
            visible.map { Choice(it.id, it.name) },
            current?.id.orEmpty(),
            onPick = {
                chosen = it
                choosing = ""
            },
            onDismiss = { choosing = "" },
        )
    } else if (choosing.isNotEmpty()) {
        val all = stringResource(if (choosing == "genre") R.string.discover_all_genres else R.string.discover_all_years)
        val choices = when (choosing) {
            "sort" -> LibrarySort.entries.map { Choice(it.name, stringResource(it.labelRes)) }
            "genre" -> listOf(Choice("", all)) + genres.map { Choice(it, it) }
            else -> listOf(Choice("", all)) + years.map { Choice(it, it) }
        }
        ChoiceDialog(
            stringResource(when (choosing) { "sort" -> R.string.library_sort; "genre" -> R.string.discover_genre; else -> R.string.discover_year }),
            choices,
            when (choosing) { "sort" -> sort.name; "genre" -> genre; else -> year },
            onPick = {
                when (choosing) { "sort" -> sort = LibrarySort.valueOf(it); "genre" -> genre = it; else -> year = it }
                choosing = ""
            },
            onDismiss = { choosing = "" },
        )
    }
    // The service gives its list newest first, so "Newest" keeps its order; the rest are sorted here.
    val shown = ofType
        ?.filter { genre.isEmpty() || genre in it.genres }
        ?.filter { year.isEmpty() || it.releaseInfo?.startsWith(year) == true }
        ?.filter { seen.isEmpty() || history.isWatched(it.id) == (seen == "yes") }
        ?.let { list ->
            when (sort) {
                LibrarySort.Added -> list
                LibrarySort.Name -> list.sortedBy { it.name.lowercase() }
                LibrarySort.NameBack -> list.sortedByDescending { it.name.lowercase() }
                LibrarySort.Year -> list.sortedByDescending { it.releaseInfo?.take(4) ?: "" }
                LibrarySort.Rating -> list.sortedByDescending { it.imdbRating?.toFloatOrNull() ?: 0f }
            }
        }
    val ready = !shown.isNullOrEmpty()
    LaunchedEffect(landFirst, ready) {
        if (!landFirst || !ready) return@LaunchedEffect
        restoreKey = FOCUS_RESTORED
        grid.scrollToItem(0)
        repeat(2) { androidx.compose.runtime.withFrameNanos { } }
        runCatching { firstTitle.requestFocus() }
        // Past the moment the screen around gives the page its focus back, then Back from a title restores again.
        repeat(LAND_FIRST_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
        landFirst = false
    }
    val note = Modifier.padding(start = 48.dp, top = 28.dp)
    when {
        failed -> BasicText(stringResource(R.string.tracking_sync_failed), modifier = note, style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        shown == null -> MoriviaSpinner(note, size = 28.dp)
        shown.isEmpty() -> BasicText(stringResource(R.string.library_list_empty), modifier = note, style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        else -> LazyVerticalGrid(
            state = grid,
            columns = GridCells.Fixed(PosterColumns),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 48.dp, end = 48.dp, top = 20.dp, bottom = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            itemsIndexed(shown, key = { _, item -> item.id }) { index, item ->
                val requester = if (index == 0) firstTitle else remember { FocusRequester() }
                if (item.id == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                PosterCard(item, modifier = Modifier.focusRequester(requester), onFocused = { focusKey = item.id; restoreKey = FOCUS_RESTORED })
            }
        }
    }
}
