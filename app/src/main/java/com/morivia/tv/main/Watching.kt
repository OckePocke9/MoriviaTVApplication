package com.morivia.tv.main

import com.morivia.tv.design.focusMotion
import com.morivia.tv.design.focusZoom
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed as rowItemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.WatchEntry
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.LocalMoriviaTheme
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SelectChip
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A thin bar showing how far a video has been watched. */
@Composable
internal fun WatchBar(fraction: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.6f))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(LocalMoriviaTheme.current.accent))
    }
}

/** A small dark label on artwork, such as "S2, E6" or "Watched". */
@Composable
internal fun ArtBadge(text: String, modifier: Modifier = Modifier) {
    BasicText(
        text,
        modifier = modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.72f)).padding(horizontal = 10.dp, vertical = 4.dp),
        style = MoriviaText.Small.copy(color = Color.White),
    )
}

/** Home's first row: titles in progress and next episodes. */
@Composable
internal fun ContinueRow(entries: List<WatchEntry>, restoreKey: String, onFocused: (String) -> Unit) {
    Column {
        BasicText(
            stringResource(R.string.continue_title),
            modifier = Modifier.padding(start = 48.dp, bottom = 10.dp),
            style = MoriviaText.RowTitle.copy(color = Color.White),
        )
        // A removed card takes the focus with it; its neighbour gets it once the menu has closed.
        val requesters = remember { mutableMapOf<String, FocusRequester>() }
        var neighbour by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(neighbour) {
            val id = neighbour ?: return@LaunchedEffect
            delay(120)
            runCatching { requesters[id]?.requestFocus() }
            neighbour = null
        }
        // Coming back from the player the title just watched has moved to the front, while the row keeps its old
        // scroll place: bring the card that had focus into view so it can take focus again.
        val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
        LaunchedEffect(restoreKey) {
            val i = entries.indexOfFirst { "continue|${it.title.id}" == restoreKey }
            if (i < 0) return@LaunchedEffect
            androidx.compose.runtime.withFrameNanos { }
            if (rowState.layoutInfo.visibleItemsInfo.none { it.index == i }) rowState.scrollToItem(i)
            androidx.compose.runtime.withFrameNanos { }
            runCatching { requesters[entries[i].title.id]?.requestFocus() }
        }
        val first = remember { FocusRequester() }
        val scope = rememberCoroutineScope()
        LazyRow(
            state = rowState,
            modifier = Modifier.firstOnEnter(rowState, first, scope, entries.firstOrNull()?.title?.id),
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            // Ten in the row (Oscar, 2026-12-16); See all at its end shows every one.
            rowItemsIndexed(entries.take(CONTINUE_ROW), key = { _, it -> it.title.id }) { index, entry ->
                val key = "continue|${entry.title.id}"
                val requester = if (index == 0) first else remember(entry.title.id) { requesters.getOrPut(entry.title.id) { FocusRequester() } }
                if (index == 0) requesters[entry.title.id] = first
                if (key == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                ContinueCard(
                    entry,
                    Modifier.focusRequester(requester).onFocusChanged { if (it.isFocused) onFocused(key) },
                    onRemove = {
                        val i = entries.indexOfFirst { it.title.id == entry.title.id }
                        val next = (entries.getOrNull(i + 1) ?: entries.getOrNull(i - 1))?.title?.id
                        AppGraph.removeFromContinue(entry.title.id)
                        neighbour = next
                    },
                )
            }
            item("continue_all") {
                val key = "continue|see_all"
                val requester = remember { FocusRequester() }
                if (key == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                SeeAllCard(
                    modifier = Modifier.focusRequester(requester),
                    height = 146.dp,
                    onFocused = { onFocused(key) },
                    onClick = { AppGraph.continueAll = true },
                )
            }
        }
    }
}

private const val CONTINUE_ROW = 10

/** Every title in progress and every next episode, as the row's landscape cards, in a grid. */
@Composable
internal fun ContinueAllScreen() {
    androidx.activity.compose.BackHandler { AppGraph.continueAll = false }
    val entries = AppGraph.history.continueWatching()
    var focusKey by rememberSaveable { mutableStateOf("") }
    var restoreKey by remember { mutableStateOf(focusKey) }
    val returns = com.morivia.tv.design.LocalReturns.current
    LaunchedEffect(returns) { if (returns > 0) restoreKey = focusKey }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (entries.none { it.title.id == restoreKey }) runCatching { first.requestFocus() } }
    Column(Modifier.fillMaxSize()) {
        BasicText(
            stringResource(R.string.continue_title),
            modifier = Modifier.padding(start = 48.dp, top = 36.dp, end = 48.dp),
            style = MoriviaText.Display.copy(color = Color.White),
        )
        Spacer(Modifier.height(12.dp))
        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
            columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(3),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 48.dp, end = 48.dp, top = 12.dp, bottom = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            items(entries.size, key = { entries[it].title.id }) { i ->
                val entry = entries[i]
                val requester = if (i == 0) first else remember { FocusRequester() }
                if (entry.title.id == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                ContinueCard(
                    entry,
                    Modifier.focusRequester(requester).onFocusChanged { if (it.isFocused) { focusKey = entry.title.id; restoreKey = FOCUS_RESTORED } },
                    fill = true,
                    onRemove = { AppGraph.removeFromContinue(entry.title.id) },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueCard(entry: WatchEntry, modifier: Modifier, fill: Boolean = false, onRemove: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(focusZoom(focused, 1.06f), focusMotion(), label = "continueScale")
    val shape = RoundedCornerShape(12.dp)
    var menu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val number = if (entry.season != null && entry.episode != null) {
        stringResource(R.string.continue_episode, entry.season, entry.episode)
    } else {
        null
    }
    Column(if (fill) Modifier.fillMaxWidth() else Modifier.width(260.dp)) {
        Box(
            modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                // Focus sits outside the zoom, so the page scrolls to the card's resting size and does not move with it.
                .combinedClickable(
                    interactionSource = interaction,
                    indication = null,
                    onLongClick = { menu = true },
                    onClick = { AppGraph.playEntry(entry) },
                )
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(shape)
                .background(LocalMoriviaSurfaces.current.cardRest)
                .border(2.dp, if (focused) Color.White else Color.Transparent, shape),
        ) {
            val art = entry.title.background ?: entry.title.poster
            if (art != null) AsyncImage(model = art, contentDescription = entry.title.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            val badge = listOfNotNull(number, if (entry.isNextUp) stringResource(nextUpLabel(entry)) else null).joinToString("  ·  ")
            if (badge.isNotEmpty()) ArtBadge(badge, Modifier.align(Alignment.TopStart).padding(8.dp))
            if (!entry.isNextUp) WatchBar(entry.fraction, Modifier.align(Alignment.BottomCenter).padding(8.dp))
        }
        Spacer(Modifier.height(10.dp))
        BasicText(
            entry.title.name,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MoriviaText.Body.copy(color = if (focused) Color.White else MoriviaColors.TextSecondary),
        )
        BasicText(
            entry.videoTitle?.takeIf { number != null } ?: " ",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary),
        )
    }
    if (menu) {
        ChoiceDialog(
            entry.title.name,
            listOf(
                Choice("manual", stringResource(R.string.continue_manual)),
                Choice("details", stringResource(R.string.continue_details)),
                Choice("restart", stringResource(R.string.continue_restart)),
                Choice("watched", stringResource(R.string.watched_mark)),
                Choice("remove", stringResource(R.string.continue_remove)),
            ),
            "",
            onPick = { picked ->
                menu = false
                when (picked) {
                    "manual" -> AppGraph.playEntry(entry, manual = true)
                    "details" -> openTitle(entry.title)
                    "restart" -> {
                        AppGraph.history.forgetProgress(entry.videoId)
                        AppGraph.playEntry(entry)
                    }
                    "watched" -> scope.launch { AppGraph.history.markEntryWatched(entry) }
                    "remove" -> onRemove()
                }
            },
            onDismiss = { menu = false },
        )
    }
}

/** What to say about the episode that is next: new, on its way, or simply next. */
private fun nextUpLabel(entry: WatchEntry): Int {
    val released = entry.released ?: return R.string.continue_next
    val format = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
    fun day(offset: Int) = format.format(java.util.Date(System.currentTimeMillis() + offset * 86_400_000L))
    return when {
        released == day(0) -> R.string.continue_airs_today
        released == day(1) -> R.string.continue_airs_tomorrow
        released > day(1) -> R.string.continue_upcoming
        released >= day(-14) -> if (entry.episode == 1 && (entry.season ?: 0) > 1) R.string.continue_new_season else R.string.continue_new_episode
        else -> R.string.continue_next
    }
}

internal enum class LibrarySort(val labelRes: Int) {
    Added(R.string.library_newest),
    Name(R.string.library_name),
    NameBack(R.string.library_name_back),
    Year(R.string.library_by_year),
    Rating(R.string.library_by_rating),
}

internal enum class LibraryType(val type: String?, val labelRes: Int) {
    All(null, R.string.streams_all),
    Movies("movie", R.string.type_movies),
    Series("series", R.string.type_series),
}

/** The name of Morivia's own library, beside the tracking services' ones; a name, so it is not translated. */
internal const val MORIVIA_LIBRARY = "Morivia"

/** The Library tab: everything the profile has saved, by type, newest or A–Z. */
@Composable
internal fun LibraryScreen() {
    val history = AppGraph.history
    var type by rememberSaveable { mutableStateOf(LibraryType.All) }
    var sort by rememberSaveable { mutableStateOf(LibrarySort.Added) }
    var genre by rememberSaveable { mutableStateOf("") }
    var year by rememberSaveable { mutableStateOf("") }
    var seen by rememberSaveable { mutableStateOf("") }
    var choosing by remember { mutableStateOf("") }
    val services = AppGraph.trackSources
    // There is no switching between libraries on the page (Oscar, 2026-12-16): it shows the profile's Library Source
    // (Settings → Tracking → Sources) while that is connected, else the first connected tracking service, else
    // Morivia's own.
    val service = when (AppGraph.sources.library) {
        com.morivia.tv.data.TrackingSources.TRAKT -> AppGraph.trakt
        com.morivia.tv.data.TrackingSources.SIMKL -> AppGraph.simkl
        com.morivia.tv.data.TrackingSources.MDBLIST -> AppGraph.mdblist
        else -> null
    }?.takeIf { it in services } ?: services.firstOrNull()
    var focusKey by rememberSaveable { mutableStateOf("") }
    var restoreKey by remember { mutableStateOf(focusKey) }
    // Back from a title shows this page as it was left; focus goes back to the card that had it.
    val returns = com.morivia.tv.design.LocalReturns.current
    // Opening the page from the side menu always lands on the first title, top left (Oscar, 2026-12-17); only Back
    // from a title goes back to the card that had focus. With no titles it lands on the first filter.
    val opened = AppGraph.mainTab == MainTab.LIBRARY.name
    var landFirst by remember { mutableStateOf(false) }
    LaunchedEffect(opened) { landFirst = opened }
    LaunchedEffect(returns) { if (returns > 0 && !landFirst) restoreKey = focusKey }
    val firstChip = remember { FocusRequester() }
    val firstTitle = remember { FocusRequester() }
    val grid = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val ofType = history.library.filter { type.type == null || it.title.type == type.type }
    val genres = ofType.flatMap { it.title.genres }.distinct().sorted()
    val years = ofType.mapNotNull { it.title.releaseInfo?.take(4)?.takeIf { y -> y.toIntOrNull() != null } }.distinct().sortedDescending()
    val items = ofType
        .filter { genre.isEmpty() || genre in it.title.genres }
        .filter { year.isEmpty() || it.title.releaseInfo?.startsWith(year) == true }
        .filter { seen.isEmpty() || history.isWatched(it.title.id) == (seen == "yes") }
        .let { list ->
            when (sort) {
                LibrarySort.Added -> list.sortedByDescending { it.addedAt }
                LibrarySort.Name -> list.sortedBy { it.title.name.lowercase() }
                LibrarySort.NameBack -> list.sortedByDescending { it.title.name.lowercase() }
                LibrarySort.Year -> list.sortedByDescending { it.title.releaseInfo?.take(4) ?: "" }
                LibrarySort.Rating -> list.sortedByDescending { it.title.imdbRating?.toFloatOrNull() ?: 0f }
            }
        }
        .map { it.title }

    LaunchedEffect(landFirst) {
        if (!landFirst) return@LaunchedEffect
        restoreKey = FOCUS_RESTORED
        if (items.isNotEmpty()) grid.scrollToItem(0)
        repeat(2) { androidx.compose.runtime.withFrameNanos { } }
        runCatching { if (items.isNotEmpty()) firstTitle.requestFocus() else firstChip.requestFocus() }
        // Past the moment the screen around gives the page its focus back, then Back from a title restores again.
        repeat(LAND_FIRST_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
        landFirst = false
    }

    // A card removed from its own menu takes the focus with it; the card now in its place gets it.
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    var pageFocused by remember { mutableStateOf(false) }
    var shownIds by remember { mutableStateOf(items.map { it.id }) }
    LaunchedEffect(items) {
        val ids = items.map { it.id }
        val gone = shownIds.indexOf(focusKey).takeIf { it >= 0 && focusKey !in ids }
        shownIds = ids
        if (gone == null) return@LaunchedEffect
        delay(150)
        if (pageFocused) return@LaunchedEffect
        val next = ids.getOrNull(gone.coerceAtMost(ids.lastIndex))
        runCatching { if (next != null) requesters.getValue(next).requestFocus() else firstChip.requestFocus() }
    }

    Column(Modifier.fillMaxSize().onFocusChanged { pageFocused = it.hasFocus }) {
        BasicText(
            stringResource(R.string.tab_library),
            modifier = Modifier.padding(start = 48.dp, top = 36.dp),
            style = MoriviaText.Display.copy(color = Color.White),
        )
        Spacer(Modifier.height(16.dp))
        if (service != null) {
            ServiceLists(service, sourceName = service.label)
            return@Column
        }
        Row(Modifier.padding(start = 48.dp).enterAtStart(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SourceLabel(MORIVIA_LIBRARY)
            LibraryType.entries.forEach { t ->
                SelectChip(
                    stringResource(t.labelRes),
                    selected = t == type,
                    onClick = { type = t },
                    modifier = if (t == LibraryType.All) Modifier.focusRequester(firstChip) else Modifier,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.padding(start = 48.dp).enterAtStart(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SelectChip(stringResource(sort.labelRes), selected = false, onClick = { choosing = "sort" })
            SelectChip(genre.ifEmpty { stringResource(R.string.discover_all_genres) }, selected = genre.isNotEmpty(), onClick = { choosing = "genre" })
            SelectChip(year.ifEmpty { stringResource(R.string.discover_all_years) }, selected = year.isNotEmpty(), onClick = { choosing = "year" })
            SelectChip(
                stringResource(when (seen) { "yes" -> R.string.watched_badge; "no" -> R.string.library_unwatched; else -> R.string.library_any_watched }),
                selected = seen.isNotEmpty(),
                onClick = { seen = when (seen) { "" -> "yes"; "yes" -> "no"; else -> "" } },
            )
        }
        if (choosing.isNotEmpty()) {
            val all = when (choosing) {
                "genre" -> stringResource(R.string.discover_all_genres)
                else -> stringResource(R.string.discover_all_years)
            }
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
        if (items.isEmpty()) {
            BasicText(
                stringResource(R.string.library_empty),
                modifier = Modifier.padding(start = 48.dp, top = 28.dp),
                style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary),
            )
        } else {
            LazyVerticalGrid(
                state = grid,
                columns = GridCells.Fixed(PosterColumns),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 48.dp, end = 48.dp, top = 20.dp, bottom = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                    val requester = remember(item.id) { requesters.getOrPut(item.id) { FocusRequester() } }
                    val first = if (index == 0) Modifier.focusRequester(firstTitle) else Modifier
                    if (item.id == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                    PosterCard(item, modifier = first.focusRequester(requester), onFocused = { focusKey = item.id; restoreKey = FOCUS_RESTORED })
                }
            }
        }
    }
}

/** Frames after opening the Library during which a return of focus from the screen around is not followed. */
internal const val LAND_FIRST_FRAMES = 12


/**
 * Whose library the page shows, in the place and look of the old source chooser, but only a label: it cannot be
 * focused or chosen (Oscar, 2026-12-16).
 */
@Composable
internal fun SourceLabel(name: String) {
    val theme = LocalMoriviaTheme.current
    Box(
        Modifier
            .height(44.dp)
            .clip(RoundedCornerShape(50))
            .background(theme.accent)
            .padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(name, maxLines = 1, style = MoriviaText.Body.copy(color = if (theme.isLight) MoriviaColors.InkDark else Color.White))
    }
}
