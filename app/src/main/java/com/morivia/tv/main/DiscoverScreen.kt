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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.TmdbStore
import com.morivia.tv.data.BrowseSource
import com.morivia.tv.design.Choice
import com.morivia.tv.design.FilterChip
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaIcons
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.withPermit
import com.morivia.tv.data.toggled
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

    // Every opening of Discover from the side menu starts on Movies, from the top, with focus on Type. It happens
    // while the page is still built unseen under the picture of the page left, so the old choice is never seen.
    // Coming back from a title or a filter list is no opening: the page stays as it was left.
    var openings by remember { mutableIntStateOf(0) }
    // New titles fade in only while the page comes in after an opening, never on a later change.
    var fadeNew by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        var before: String? = null
        snapshotFlow { AppGraph.mainTab }.collect { now ->
            if (com.morivia.tv.data.isDiscoverOpening(before, now, MainTab.DISCOVER.name)) {
                fadeNew = true
                model.openOnMovies()
                runCatching { grid.scrollToItem(0) }
                focusKey = "chip_type"
                restoreKey = "chip_type"
                openings++
            }
            before = now
        }
    }
    LaunchedEffect(openings, pager?.items?.isNotEmpty()) {
        if (!fadeNew || pager?.items.isNullOrEmpty()) return@LaunchedEffect
        kotlinx.coroutines.delay(com.morivia.tv.design.PAGE_FADE_MS.toLong() * 2)
        fadeNew = false
    }
    val newIn = if (fadeNew) Modifier else null

    // After a list closes: the grid fades out, takes the new titles in one step, and fades back in. Their first
    // page and first posters are ready before it starts; the fade is drawn only, nothing is laid out again for it.
    val shade = remember { androidx.compose.animation.core.Animatable(1f) }
    var swapping by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    fun swapTo(choice: com.morivia.tv.data.DiscoverChoice) {
        if (model.isShown(choice)) {
            DiscoverFrames.mark("no-change")
            model.show(choice)
            return
        }
        swapping?.cancel()
        swapping = scope.launch {
            // The list's window has just gone: its last frames pass before anything here starts.
            repeat(QUIET_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
            val p = choice.pager
            if (p != null) {
                DiscoverFrames.mark("first-page")
                kotlinx.coroutines.withTimeoutOrNull(FIRST_PAGE_WAIT_MS) { snapshotFlow { p.items.isNotEmpty() || p.ended }.first { it } }
                val card = grid.layoutInfo.visibleItemsInfo.firstOrNull { (it.key as? String)?.let { k -> k != "header" && k != "loading" && k != "empty" } ?: false }?.size
                DiscoverFrames.mark("warm-up")
                if (card != null) kotlinx.coroutines.withTimeoutOrNull(PICTURES_WAIT_MS) { warmPosters(context, p.items.take(PosterColumns * WARM_LINES), card) }
            }
            DiscoverFrames.mark("fade-out")
            shade.animateTo(0f, androidx.compose.animation.core.tween(com.morivia.tv.design.PAGE_FADE_MS))
            DiscoverFrames.mark("swap")
            model.show(choice)
            runCatching { grid.scrollToItem(0) }
            // The new cells are built while nothing shows; the fade back starts on the frame after.
            repeat(QUIET_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
            DiscoverFrames.mark("fade-in")
            shade.animateTo(1f, androidx.compose.animation.core.tween(com.morivia.tv.design.PAGE_FADE_MS))
        }
    }

    // Ask for the next page well before the end, as Show all does, so moving down never waits for it.
    LaunchedEffect(pager) {
        val p = pager ?: return@LaunchedEffect
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
            if (!p.ended && !p.loading && p.items.isNotEmpty() && last >= p.items.size - PosterColumns * PRELOAD_LINES) model.more(p)
        }
    }

    val sources = remember(AppGraph.addons.revision, AppGraph.tmdb.revision) { model.sources }
    val types = model.types
    val genres = remember(sources, types) { model.genreChoices(sources) }
    val years = remember(sources, types) { model.yearChoices(sources) }
    val allGenres = stringResource(R.string.discover_all_genres)
    // Genres Morivia knows are shown in the app's language; any other genre is shown as the add-on names it.
    val genreNames = TmdbStore.GENRE_NAMES.mapValues { stringResource(it.value) }
    val genreLabel: (String) -> String = { g -> genreNames[g] ?: g }

    // What each chip shows: every name when they fit, else how many are ticked. Years in a row read as one span.
    val fits = rememberChipFit()
    val typeValue = BrowseSource.types(sources).filter { it in types }.map { typeLabel(it) }.joinToString(", ")
    val pickedGenres = genres.filter { it in model.genres }
    val genreValue = when {
        isAll(model.genres, genres) -> allGenres
        else -> pickedGenres.joinToString(", ") { genreLabel(it) }.takeIf(fits)
            ?: androidx.compose.ui.res.pluralStringResource(R.plurals.discover_genres_count, pickedGenres.size, pickedGenres.size)
    }
    val pickedYears = years.filter { it in model.years }
    val yearValue = when {
        isAll(model.years, years) -> stringResource(R.string.discover_all_years)
        else -> com.morivia.tv.data.yearSpans(pickedYears).joinToString(", ").takeIf(fits)
            ?: androidx.compose.ui.res.pluralStringResource(R.plurals.discover_years_count, pickedYears.size, pickedYears.size)
    }

    // A held key moves at the same even pace as on Home and in Show all: one line, or one card, per step.
    val lastStep = remember { longArrayOf(0L, 0L) }
    val requesters = remember { HashMap<String, FocusRequester>() }
    // A poster up or down that is not laid out yet, and the glide that brings it (see the key handling below).
    val pending = remember { intArrayOf(-1) }
    var catchUp by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val lineGapPx = with(androidx.compose.ui.platform.LocalDensity.current) { 22.dp.roundToPx() }
    LazyVerticalGrid(
        columns = GridCells.Fixed(PosterColumns),
        state = grid,
        modifier = Modifier.fillMaxSize()
            // Closing the side menu without choosing a page brings focus back to the very poster or filter it left.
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
                // Up and down stay in the same column, however fast the keys come; a shorter last line takes its
                // last poster. Up from the first line goes to the filters as before.
                DiscoverFrames.mark("grid-scroll")
                val p = pager ?: return@onPreviewKeyEvent false
                val waiting = pending[0].takeIf { it in p.items.indices }
                if (waiting == null && !focusKey.startsWith("title|")) return@onPreviewKeyEvent false
                val at = waiting ?: p.items.indexOfFirst { "title|" + it.id == focusKey }
                if (at < 0) return@onPreviewKeyEvent false
                val down = k.keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN
                // Below the titles read so far while more are coming: the poster a line down is waited for, never the
                // last one of a line that is only short for now.
                val target = (if (down && !p.ended && at + PosterColumns >= p.items.size) at + PosterColumns else null)
                    ?: com.morivia.tv.data.gridStep(at, p.items.size, PosterColumns, down)
                    ?: return@onPreviewKeyEvent (down || waiting != null)
                val key = p.items.getOrNull(target)?.let { "title|" + it.id }
                if (key != null && runCatching { requesters[key]?.requestFocus() == true }.getOrDefault(false)) {
                    pending[0] = -1
                    return@onPreviewKeyEvent true
                }
                // Not laid out yet (keys faster than the grid moves, or titles still coming): the grid glides to the
                // poster, then it takes focus. Keys that come meanwhile count on from it.
                pending[0] = target
                catchUp?.cancel()
                catchUp = scope.launch {
                    repeat(CATCH_UP_TRIES) {
                        var want = pending[0].takeIf { it >= 0 } ?: return@launch
                        if (want >= p.items.size) {
                            // Read apart from this glide, so a newer key that cancels the glide never cancels the read.
                            if (!p.ended && !p.loading) model.more(p)
                            kotlinx.coroutines.withTimeoutOrNull(MORE_WAIT_MS) { snapshotFlow { p.items.size > want || p.ended }.first { it } }
                            // The titles ended short of it: the last poster, as on a shorter last line.
                            if (want >= p.items.size) want = (p.items.size - 1).takeIf { it / PosterColumns > (want - PosterColumns) / PosterColumns } ?: run {
                                pending[0] = -1
                                return@launch
                            }
                            pending[0] = want
                        }
                        val wantKey = "title|" + p.items[want].id
                        val seen = grid.layoutInfo.visibleItemsInfo.any { it.index - 1 == want }
                        if (seen && runCatching { requesters[wantKey]?.requestFocus() == true }.getOrDefault(false)) {
                            pending[0] = -1
                            return@launch
                        }
                        // A newer key cancels this glide and starts its own; nothing here may outlive that. The line
                        // above the poster comes to the top, so the poster stands fully in view on the next one.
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
        item(key = "header", span = { GridItemSpan(maxLineSpan) }) {
            Column {
                BasicText(stringResource(R.string.tab_discover), style = MoriviaText.Display.copy(color = Color.White))
                Spacer(Modifier.height(18.dp))
                if (types.isNotEmpty()) {
                    Row(Modifier.enterAtStart(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        // A chip grows and shrinks softly as its value changes, so the chips beside it glide along.
                        val grow = androidx.compose.animation.core.tween<androidx.compose.ui.unit.IntSize>(com.morivia.tv.design.FOCUS_MS)
                        Chip("chip_type", restoreKey, openings, requesters, { focusKey = it; restoreKey = FOCUS_RESTORED }) { m ->
                            FilterChip(stringResource(R.string.discover_type), typeValue, { model.prepareTypes(); picker = Picker.TYPE }, m.animateContentSize(grow))
                        }
                        if (genres.isNotEmpty()) {
                            Chip("chip_genre", restoreKey, openings, requesters, { focusKey = it; restoreKey = FOCUS_RESTORED }) { m ->
                                FilterChip(stringResource(R.string.discover_genre), genreValue, { picker = Picker.GENRE }, m.animateContentSize(grow))
                            }
                        }
                        if (years.isNotEmpty()) {
                            Chip("chip_year", restoreKey, openings, requesters, { focusKey = it; restoreKey = FOCUS_RESTORED }) { m ->
                                FilterChip(stringResource(R.string.discover_year), yearValue, { picker = Picker.YEAR }, m.animateContentSize(grow))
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
            items(pager.items, key = { it.id }, contentType = { "poster" }) { item ->
                val key = "title|${item.id}"
                val requester = remember { FocusRequester() }
                requesters[key] = requester
                if (key == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                PosterCard(item, modifier = (if (newIn != null) Modifier.animateItem(fadeInSpec = androidx.compose.animation.core.tween(com.morivia.tv.design.PAGE_FADE_MS), placementSpec = null, fadeOutSpec = null) else Modifier).graphicsLayer { alpha = shade.value; compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha }.focusRequester(requester), onFocused = { focusKey = key; restoreKey = FOCUS_RESTORED; pending[0] = -1 })
            }
            if (pager.loading) {
                item(key = "loading", span = { GridItemSpan(maxLineSpan) }) {
                    Box((if (newIn != null) Modifier.animateItem(fadeInSpec = androidx.compose.animation.core.tween(com.morivia.tv.design.PAGE_FADE_MS), placementSpec = null, fadeOutSpec = null) else Modifier).graphicsLayer { alpha = shade.value; compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha }.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { MoriviaSpinner(size = 30.dp) }
                }
            } else if (pager.items.isEmpty()) {
                item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                    BasicText(
                        stringResource(if (pager.failed) R.string.discover_failed else R.string.discover_empty),
                        style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary),
                        modifier = Modifier.graphicsLayer { alpha = shade.value; compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha },
                    )
                }
            }
        }
    }

    // A list holds its own ticks while it is open; the grid behind holds still. Each tick readies the new titles off
    // the main thread. When the list has closed, the grid fades over to them in one step (see swapTo).
    val draft = remember { arrayOfNulls<Set<String>>(3) }
    fun ready() {
        val t = draft[0] ?: model.types
        val g = draft[1] ?: model.genres
        val y = draft[2] ?: model.years
        scope.launch { model.prepare(t, g, y) }
    }
    fun close() {
        val t = draft[0] ?: model.types
        val g = draft[1] ?: model.genres
        val y = draft[2] ?: model.years
        draft.fill(null)
        DiscoverFrames.mark("window-gone")
        picker = null
        scope.launch { swapTo(model.prepare(t, g, y)) }
    }
    when (picker) {
        Picker.TYPE -> DiscoverChoices(
            title = stringResource(R.string.discover_type),
            choices = BrowseSource.types(sources).map { Choice(it, typeLabel(it)) },
            start = model.types,
            isTicked = { chosen, t -> t in chosen },
            toggle = { chosen, t -> toggled(chosen, t, keepOne = true) },
            onChange = { draft[0] = it; ready() },
            onDismiss = ::close,
        )
        Picker.GENRE -> DiscoverChoices(
            title = stringResource(R.string.discover_genre),
            choices = buildList {
                add(Choice(ALL_GENRES, allGenres))
                genres.forEach { add(Choice(it, genreLabel(it))) }
            },
            start = model.genres,
            isTicked = { chosen, g -> if (g == ALL_GENRES) isAll(chosen, genres) else g in chosen },
            toggle = { chosen, g -> if (g == ALL_GENRES) emptySet() else toggled(chosen, g, keepOne = false) },
            onChange = { draft[1] = it; ready() },
            onDismiss = ::close,
        )
        Picker.YEAR -> DiscoverChoices(
            title = stringResource(R.string.discover_year),
            choices = buildList {
                add(Choice(ALL_GENRES, stringResource(R.string.discover_all_years)))
                years.forEach { add(Choice(it, it)) }
            },
            start = model.years,
            isTicked = { chosen, y -> if (y == ALL_GENRES) isAll(chosen, years) else y in chosen },
            toggle = { chosen, y -> if (y == ALL_GENRES) emptySet() else toggled(chosen, y, keepOne = false) },
            onChange = { draft[2] = it; ready() },
            onDismiss = ::close,
        )
        null -> Unit
    }
    // A closed list gives focus back to its own chip.
    var lastPicker by remember { mutableStateOf<Picker?>(null) }
    LaunchedEffect(picker) {
        val was = lastPicker
        lastPicker = picker
        if (picker != null) DiscoverFrames.mark("list-open")
        if (picker == null && was != null) {
            val chip = when (was) { Picker.TYPE -> "chip_type"; Picker.GENRE -> "chip_genre"; Picker.YEAR -> "chip_year" }
            runCatching { requesters[chip]?.requestFocus() }
        }
    }
}

private fun isAll(chosen: Set<String>, offered: List<String>): Boolean = chosen.isEmpty() || chosen.containsAll(offered)

/**
 * Brings the first lines' posters into memory at the very size the cards ask for, a few at a time, and hands them to
 * the graphics chip, so the grid that fades in draws them at once instead of one by one.
 */
private suspend fun warmPosters(context: android.content.Context, items: List<com.morivia.tv.data.MetaPreview>, card: androidx.compose.ui.unit.IntSize) =
    kotlinx.coroutines.coroutineScope {
        val loader = coil3.SingletonImageLoader.get(context)
        val gate = kotlinx.coroutines.sync.Semaphore(WARM_AT_ONCE)
        items.mapNotNull { AppGraph.settings.posterFor(it.id) ?: it.poster }.distinct().map { url ->
            async {
                gate.withPermit {
                    runCatching {
                        val result = loader.execute(coil3.request.ImageRequest.Builder(context).data(url).size(card.width, card.height).build())
                        ((result as? coil3.request.SuccessResult)?.image as? coil3.BitmapImage)?.bitmap?.prepareToDraw()
                    }
                }
            }
        }.awaitAll()
    }

/**
 * Discover's own list of choices where any number can be ticked: OK ticks or unticks and the list stays open, Back
 * closes it. Focus starts on the first ticked choice. The order never changes while it is open. A tick changes only
 * its own row (and "All"); nothing behind the list moves. A tick that is refused (the last type) gives a soft nudge.
 */
@Composable
private fun DiscoverChoices(
    title: String,
    choices: List<Choice>,
    start: Set<String>,
    isTicked: (Set<String>, String) -> Boolean,
    toggle: (Set<String>, String) -> Set<String>?,
    onChange: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val shown = remember { choices }
    val chosen = remember { arrayOf(start) }
    // One small state per row: a tick writes only the rows whose mark changes, so only they are drawn again.
    val marks = remember { shown.associate { it.key to mutableStateOf(isTicked(start, it.key)) } }
    val first = remember { shown.indexOfFirst { isTicked(start, it.key) }.coerceAtLeast(0) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = (first - 2).coerceAtLeast(0))
    val requester = remember { FocusRequester() }
    com.morivia.tv.design.MoriviaDialog(onDismiss = onDismiss, width = 560.dp, dim = com.morivia.tv.design.DialogDim.Soft, onClosing = { DiscoverFrames.mark("list-close") }) {
        LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
        BasicText(title, style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(18.dp))
        androidx.compose.foundation.lazy.LazyColumn(
            state = list,
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 372.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(shown, key = { _, c -> c.key }) { index, choice ->
                val mark = marks.getValue(choice.key)
                TickRow(
                    choice.label,
                    ticked = mark,
                    modifier = if (index == first) Modifier.focusRequester(requester) else Modifier,
                    onToggle = remember(choice.key) {
                        {
                            DiscoverFrames.mark("tick")
                            val next = toggle(chosen[0], choice.key)
                            if (next != null && next != chosen[0]) {
                                chosen[0] = next
                                marks.forEach { (key, state) -> isTicked(next, key).let { if (state.value != it) state.value = it } }
                                onChange(next)
                            }
                            next != null
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun TickRow(label: String, ticked: androidx.compose.runtime.State<Boolean>, modifier: Modifier, onToggle: () -> Boolean) {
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
        BasicText(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Body.copy(color = ink), modifier = Modifier.weight(1f))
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

/**
 * Value-free frame times for Discover, under one tag: only a state name, how many frames, how many were slow and the
 * slowest, in milliseconds. Never a title, a filter value or anything typed. Watches only for a moment after a mark.
 */
private object DiscoverFrames : android.view.Choreographer.FrameCallback {
    private var state: String? = null
    private var last = 0L
    private var frames = 0
    private var slow = 0
    private var worst = 0L
    private var until = 0L

    fun mark(name: String) {
        if (state != null && state != name) flush()
        if (state == null) {
            last = 0L
            android.view.Choreographer.getInstance().postFrameCallback(this)
        }
        state = name
        until = System.nanoTime() + WATCH_NS
    }

    override fun doFrame(now: Long) {
        if (state == null) return
        if (last != 0L) {
            val gap = now - last
            frames++
            if (gap > SLOW_FRAME_NS) slow++
            if (gap > worst) worst = gap
        }
        last = now
        if (now < until) android.view.Choreographer.getInstance().postFrameCallback(this) else {
            flush()
            state = null
        }
    }

    private fun flush() {
        if (frames > 0) android.util.Log.i("MoriviaFrames", "discover state=$state frames=$frames slow=$slow worstMs=${worst / 1_000_000}")
        frames = 0
        slow = 0
        worst = 0L
    }

    private const val WATCH_NS = 1_200_000_000L
    private const val SLOW_FRAME_NS = 25_000_000L
}

/** How long a new choice's first titles are waited for before the grid fades over anyway (it shows its spinner). */
private const val FIRST_PAGE_WAIT_MS = 2_500L

/** Frames left quiet after the list's window goes and after the new titles are built, before a fade moves. */
private const val QUIET_FRAMES = 2

/** How long the first lines' posters are waited for before the grid fades over. */
private const val PICTURES_WAIT_MS = 900L

/** How many lines of posters are brought into memory ahead of a fade. */
private const val WARM_LINES = 3

/** Posters read at once ahead of a fade: all at once they fill the graphics chip's queue. */
private const val WARM_AT_ONCE = 4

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

/** How often the grid glides on to reach a poster asked for by keys faster than it moves. */
private const val CATCH_UP_TRIES = 4

/** The longest a key below the titles read so far waits for the next ones. */
private const val MORE_WAIT_MS = 8_000L

/** More titles are asked for this many lines before the end, as in Show all. */
private const val PRELOAD_LINES = 6
