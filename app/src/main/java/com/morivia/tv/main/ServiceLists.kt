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
import com.morivia.tv.data.MetaPreview
import com.morivia.tv.data.TrackList
import com.morivia.tv.data.TrackSource
import com.morivia.tv.data.WATCHLIST
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SelectChip
import kotlinx.coroutines.CancellationException

/** A tracking service's lists in the Library: the lists as chips and the chosen one's titles below. */
@Composable
internal fun ServiceLists(service: TrackSource) {
    var lists by remember(service) { mutableStateOf<List<TrackList>>(emptyList()) }
    var chosen by rememberSaveable(service.label) { mutableStateOf("") }
    var titles by remember(service) { mutableStateOf<List<MetaPreview>?>(null) }
    var failed by remember(service) { mutableStateOf(false) }
    var focusKey by rememberSaveable(service.label) { mutableStateOf("") }
    var restoreKey by remember(service) { mutableStateOf(focusKey) }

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

    LazyRow(
        contentPadding = PaddingValues(horizontal = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(visible, key = { it.id }) { list -> SelectChip(list.name, selected = list == current, onClick = { chosen = list.id }) }
        item("manage") {
            Row {
                Spacer(Modifier.width(16.dp))
                SelectChip(stringResource(R.string.lists_manage), selected = false, onClick = { managing = true })
            }
        }
    }
    if (managing) ManageListsDialog(service, onChanged = { revision++ }) { managing = false }
    val shown = titles
    val note = Modifier.padding(start = 48.dp, top = 28.dp)
    when {
        failed -> BasicText(stringResource(R.string.tracking_sync_failed), modifier = note, style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        shown == null -> MoriviaSpinner(note, size = 28.dp)
        shown.isEmpty() -> BasicText(stringResource(R.string.library_list_empty), modifier = note, style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        else -> LazyVerticalGrid(
            columns = GridCells.Fixed(PosterColumns),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 48.dp, end = 48.dp, top = 20.dp, bottom = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            itemsIndexed(shown, key = { _, item -> item.id }) { _, item ->
                val requester = remember { FocusRequester() }
                if (item.id == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                PosterCard(item, modifier = Modifier.focusRequester(requester), onFocused = { focusKey = item.id; restoreKey = FOCUS_RESTORED })
            }
        }
    }
}
