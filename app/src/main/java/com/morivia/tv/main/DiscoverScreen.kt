package com.morivia.tv.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.TmdbStore
import com.morivia.tv.data.BrowseSource
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.FilterChip
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import kotlinx.coroutines.launch

private const val ALL_GENRES = "\u0000all"

private enum class Picker { TYPE, GENRE, YEAR }

/** The Discover tab: choose a type and a genre, and browse the titles of every catalog of that type as a grid. */
@Composable
fun DiscoverScreen() {
    val model = AppGraph.discover
    LaunchedEffect(AppGraph.addons.revision, AppGraph.tmdb.revision) { model.ensure() }

    var focusKey by rememberSaveable { mutableStateOf("chip_type") }
    var restoreKey by remember { mutableStateOf(focusKey) }
    // Back from a title shows this page as it was left; focus goes back to the card that had it.
    val returns = com.morivia.tv.design.LocalReturns.current
    LaunchedEffect(returns) { if (returns > 0) restoreKey = focusKey }
    var picker by remember { mutableStateOf<Picker?>(null) }
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val pager = model.pager

    // Ask for the next page when the last visible title is near the end of what is loaded.
    LaunchedEffect(pager) {
        val p = pager ?: return@LaunchedEffect
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
            if (!p.ended && !p.loading && p.items.isNotEmpty() && last >= p.items.size - PosterColumns * 2) p.loadMore()
        }
    }

    val sources = remember(AppGraph.addons.revision, AppGraph.tmdb.revision) { model.sources }
    val type = model.type
    val genres = remember(sources, type) { model.genres(sources) }
    val years = remember(sources, type) { model.years(sources) }
    val allGenres = stringResource(R.string.discover_all_genres)
    // Genres Morivia knows are shown in the app's language; any other genre is shown as the add-on names it.
    val genreNames = TmdbStore.GENRE_NAMES.mapValues { stringResource(it.value) }
    val genreLabel: (String) -> String = { g -> genreNames[g] ?: g }

    LazyVerticalGrid(
        columns = GridCells.Fixed(PosterColumns),
        state = grid,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 48.dp, end = 48.dp, top = 36.dp, bottom = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item(key = "header", span = { GridItemSpan(maxLineSpan) }) {
            Column {
                BasicText(stringResource(R.string.tab_discover), style = MoriviaText.Display.copy(color = Color.White))
                Spacer(Modifier.height(18.dp))
                if (type != null) {
                    Row(Modifier.enterAtStart(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Chip("chip_type", restoreKey, { focusKey = it; restoreKey = FOCUS_RESTORED }) { m ->
                            FilterChip(stringResource(R.string.discover_type), typeLabel(type), { picker = Picker.TYPE }, m)
                        }
                        if (genres.isNotEmpty()) {
                            Chip("chip_genre", restoreKey, { focusKey = it; restoreKey = FOCUS_RESTORED }) { m ->
                                FilterChip(stringResource(R.string.discover_genre), model.genre?.let(genreLabel) ?: allGenres, { picker = Picker.GENRE }, m)
                            }
                        }
                        if (years.isNotEmpty()) {
                            Chip("chip_year", restoreKey, { focusKey = it; restoreKey = FOCUS_RESTORED }) { m ->
                                FilterChip(
                                    stringResource(R.string.discover_year),
                                    model.year ?: stringResource(R.string.discover_all_years),
                                    { picker = Picker.YEAR },
                                    m,
                                )
                            }
                        }
                    }
                } else if (sources.isEmpty()) {
                    BasicText(stringResource(R.string.discover_no_sources), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        if (pager != null) {
            items(pager.items, key = { it.id }) { item ->
                val key = "title|${item.id}"
                val requester = remember { FocusRequester() }
                if (key == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                PosterCard(item, modifier = Modifier.focusRequester(requester), onFocused = { focusKey = key; restoreKey = FOCUS_RESTORED })
            }
            if (pager.loading) {
                item(key = "loading", span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { MoriviaSpinner(size = 30.dp) }
                }
            } else if (pager.items.isEmpty()) {
                item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                    BasicText(
                        stringResource(if (pager.failed) R.string.discover_failed else R.string.discover_empty),
                        style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary),
                    )
                }
            }
        }
    }

    when (picker) {
        Picker.TYPE -> ChoiceDialog(
            title = stringResource(R.string.discover_type),
            choices = BrowseSource.types(sources).map { Choice(it, typeLabel(it)) },
            selected = type,
            onPick = {
                picker = null
                scope.launch { grid.scrollToItem(0) }
                model.chooseType(it)
            },
            onDismiss = { picker = null },
        )
        Picker.GENRE -> ChoiceDialog(
            title = stringResource(R.string.discover_genre),
            choices = buildList {
                add(Choice(ALL_GENRES, allGenres))
                genres.forEach { add(Choice(it, genreLabel(it))) }
            },
            selected = model.genre ?: ALL_GENRES,
            onPick = {
                picker = null
                scope.launch { grid.scrollToItem(0) }
                model.chooseGenre(it.takeIf { g -> g != ALL_GENRES })
            },
            onDismiss = { picker = null },
        )
        Picker.YEAR -> ChoiceDialog(
            title = stringResource(R.string.discover_year),
            choices = buildList {
                add(Choice(ALL_GENRES, stringResource(R.string.discover_all_years)))
                years.forEach { add(Choice(it, it)) }
            },
            selected = model.year ?: ALL_GENRES,
            onPick = {
                picker = null
                scope.launch { grid.scrollToItem(0) }
                model.chooseYear(it.takeIf { y -> y != ALL_GENRES })
            },
            onDismiss = { picker = null },
        )
        null -> Unit
    }
}

/** Gives a filter chip its focus key, so the page can put focus back on it. */
@Composable
private fun Chip(key: String, restoreKey: String, onFocused: (String) -> Unit, content: @Composable (Modifier) -> Unit) {
    val requester = remember { FocusRequester() }
    if (key == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
    content(Modifier.focusRequester(requester).onFocusChanged { if (it.isFocused) onFocused(key) })
}
