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
internal fun ServiceLists(service: TrackSource, sourceName: String, onSwitch: (() -> Unit)?) {
    // What was read last is drawn at once, and read again quietly behind (see [ServiceListMemory]).
    val account = service.label + "|" + AppGraph.profiles.activeId.orEmpty()
    var lists by remember(service) { mutableStateOf(ServiceListMemory.lists[account].orEmpty()) }
    var chosen by rememberSaveable(service.label) { mutableStateOf("") }
    var titles by remember(service) { mutableStateOf<List<MetaPreview>?>(null) }
    var failed by remember(service) { mutableStateOf(false) }
    var managing by remember(service) { mutableStateOf(false) }
    var revision by remember(service) { mutableIntStateOf(0) }
    LaunchedEffect(service, revision) {
        val read = try {
            service.lists()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The list of lists did not answer; the watchlist may still.
            ServiceListMemory.lists[account] ?: listOf(TrackList(WATCHLIST, AppGraph.text(R.string.list_watchlist)))
        }
        ServiceListMemory.lists[account] = read
        if (read != lists) lists = read
    }
    val visible = lists.filter { it.id == WATCHLIST || listKey(service, it) !in AppGraph.settings.hiddenServiceLists }
    val current = visible.firstOrNull { it.id == chosen } ?: visible.firstOrNull()
    // The list whose titles are shown: another one picked keeps these in place until its own titles have come.
    var shownList by remember(service) { mutableStateOf<TrackList?>(null) }
    LaunchedEffect(service, current?.id) {
        val list = current ?: return@LaunchedEffect
        val kept = ServiceListMemory.titles[account + "|" + list.id]
        if (titles == null || failed) {
            shownList = list
            titles = kept
        }
        failed = false
        try {
            val read = service.items(list.id)
            ServiceListMemory.titles[account + "|" + list.id] = read
            shownList = list
            if (read != titles) titles = read
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            shownList = list
            // A list read before stays; only one never read shows that it could not be read.
            if (kept == null) {
                titles = null
                failed = true
            }
        }
    }
    var refocus by remember { mutableIntStateOf(0) }
    var refocusChip by remember { mutableStateOf("") }
    fun backTo(chip: String) {
        refocusChip = chip
        refocus++
    }

    var choosing by remember { mutableStateOf("") }
    if (managing) ManageListsDialog(service, onChanged = { revision++ }) {
        managing = false
        backTo("chip_manage")
    }
    if (choosing == "list") {
        // As Type's list: it opens and closes softly, one pick closes it, and the titles change once it has gone.
        var picked by remember { mutableStateOf<String?>(null) }
        LibraryChoices(
            title = stringResource(R.string.library_choose_list),
            choices = visible.map { Choice(it.id, it.name) },
            start = setOfNotNull(current?.id),
            isTicked = { set, key -> key in set },
            toggle = { _, key -> setOf(key) },
            onChange = { picked = it.firstOrNull() },
            onDismiss = {
                choosing = ""
                picked?.let { chosen = it }
                backTo("chip_list")
            },
            closeOnPick = true,
        )
    }
    // Laid out as Morivia's own library: whose library and which list on the first line, the filters below. A genre
    // or year picked for another list or service starts over (see listKey).
    LibraryBody(
        listKey = service.label + "/" + shownList?.id.orEmpty(),
        titles = titles,
        addedAt = null,
        failed = failed,
        emptyText = R.string.library_list_empty,
        source = when (service) {
            AppGraph.trakt -> com.morivia.tv.data.TrackingSources.TRAKT
            AppGraph.simkl -> com.morivia.tv.data.TrackingSources.SIMKL
            else -> com.morivia.tv.data.TrackingSources.MDBLIST
        },
        sourceName = sourceName,
        followRemoval = false,
        onSwitch = onSwitch,
        listChip = (shownList ?: current)?.let { list -> { m -> SelectChip(list.name, selected = false, onClick = { choosing = "list" }, modifier = m, opensList = true) } },
        manageChip = { m -> SelectChip(stringResource(R.string.lists_manage), selected = false, onClick = { managing = true }, modifier = m) },
        refocus = refocus,
        refocusChip = refocusChip,
    )
}

/**
 * The lists and titles of each service account as last read while the app runs, so the Library draws them at once
 * when its page is built again and reads them again behind. Kept in memory only, never stored or sent.
 */
private object ServiceListMemory {
    val lists = java.util.concurrent.ConcurrentHashMap<String, List<TrackList>>()
    val titles = java.util.concurrent.ConcurrentHashMap<String, List<MetaPreview>>()
}
