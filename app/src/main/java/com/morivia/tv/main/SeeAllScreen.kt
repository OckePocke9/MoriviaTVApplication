package com.morivia.tv.main

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.HomeRow
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText

/** A whole catalog as a grid. More titles load as you scroll down, when the add-on allows paging. */
@Composable
fun SeeAllScreen(row: HomeRow) {
    val graph = AppGraph
    BackHandler { com.morivia.tv.design.ScreenLeave.run(cross = true) { graph.seeAll = row.parent } }
    // Built and drawn unseen for its first heavy frames, then faded in, so opening never catches.
    val shown = remember(row.key) { Animatable(if (graph.settings.reduceMotion || com.morivia.tv.design.ScreenLeave.crossing) 1f else 0f) }
    LaunchedEffect(row.key) {
        if (shown.value >= 1f) return@LaunchedEffect
        repeat(SETTLE_FRAMES) { withFrameNanos { } }
        shown.animateTo(1f, tween(OPEN_FADE_MS, easing = FastOutSlowInEasing))
    }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = shown.value }) {
        // A collection opens in the view chosen for it.
        if (row.collectionId != null) CollectionScreen(row) else CatalogPage(row)
    }
}

@Composable
private fun CatalogPage(row: HomeRow) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 48.dp, top = 36.dp, end = 48.dp), verticalAlignment = Alignment.Bottom) {
            BasicText(row.name, style = MoriviaText.Display.copy(color = Color.White))
            Spacer(Modifier.width(14.dp))
            BasicText(
                typeLabel(row.catalog.type) + "  ·  " + row.addon.name,
                style = MoriviaText.Body.copy(color = MoriviaColors.TextTertiary),
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        CatalogGrid(row)
    }
}

/** A catalog's titles as a grid, loading more at the end. A row with a fixed list ([fixed]) just shows it. */
@Composable
internal fun CatalogGrid(row: HomeRow, fixed: Boolean = false, takeFocus: Boolean = true) {
    val graph = AppGraph
    var items by remember(row.key) { mutableStateOf(row.items) }
    var loading by remember(row.key) { mutableStateOf(false) }
    var ended by remember(row.key) { mutableStateOf(fixed || !row.catalog.supports("skip")) }
    val grid = rememberLazyGridState()
    val first = remember { FocusRequester() }
    // Back from a title's page lands on that title again; otherwise the grid starts at the first one.
    var focusKey by rememberSaveable(row.key) { mutableStateOf("") }
    var restoreKey by remember { mutableStateOf(focusKey) }
    val returns = com.morivia.tv.design.LocalReturns.current
    LaunchedEffect(returns) { if (returns > 0) restoreKey = focusKey }
    LaunchedEffect(row.key) { if (takeFocus && items.none { it.id == restoreKey }) runCatching { first.requestFocus() } }

    // Ask for the next page when the last visible title is near the end of what we have.
    LaunchedEffect(row.key) {
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
            if (!ended && !loading && last >= items.size - PosterColumns * PRELOAD_LINES) {
                loading = true
                val more = runCatching {
                    graph.addons.catalog(row.addon, row.catalog, row.extras + ("skip" to items.size.toString()))
                }.getOrNull()
                val known = items.map { it.id }.toSet()
                val fresh = more.orEmpty().filter { it.id !in known }
                if (fresh.isEmpty()) ended = true else items = items + fresh
                loading = false
            }
        }
    }

    // A held key moves at the same even pace as on Home: one line, or one card, per step.
    val lastStep = remember { longArrayOf(0L, 0L) }
    val requesters = remember(row.key) { HashMap<String, FocusRequester>() }
    LazyVerticalGrid(
        columns = GridCells.Fixed(PosterColumns),
        state = grid,
        modifier = Modifier.fillMaxSize()
            // Back from the side menu, focus comes back to the very card it left, never the one nearest the menu.
            .focusProperties {
                onEnter = {
                    if (requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Right) {
                        val back = requesters[focusKey]
                        if (back != null && runCatching { back.requestFocus() }.getOrDefault(false)) cancelFocusChange()
                    }
                }
            }
            .onPreviewKeyEvent { e ->
            val k = e.nativeKeyEvent
            if (k.action != android.view.KeyEvent.ACTION_DOWN || k.repeatCount == 0) return@onPreviewKeyEvent false
            val (slot, gap) = when (k.keyCode) {
                android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> 0 to ROW_STEP_MS
                android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> 1 to CARD_STEP_MS
                else -> return@onPreviewKeyEvent false
            }
            if (k.eventTime - lastStep[slot] < gap) true else { lastStep[slot] = k.eventTime; false }
        },
        contentPadding = PaddingValues(start = 48.dp, end = 48.dp, top = 12.dp, bottom = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
            val requester = if (index == 0) first else remember { FocusRequester() }
            requesters[item.id] = requester
            if (item.id == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
            PosterCard(item, modifier = Modifier.focusRequester(requester), onFocused = { focusKey = item.id; restoreKey = FOCUS_RESTORED })
        }
    }
}

private const val SETTLE_FRAMES = 3
/** More titles are asked for this many lines before the end, so they are there long before the focus reaches them. */
private const val PRELOAD_LINES = 6
private const val OPEN_FADE_MS = 260
