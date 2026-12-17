package com.morivia.tv.main

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import com.morivia.tv.design.PAGE_FADE_MS
import com.morivia.tv.design.pageFade
import coil3.compose.AsyncImage
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.CatalogPager
import com.morivia.tv.data.EntityPage
import com.morivia.tv.data.TmdbPersonPage
import com.morivia.tv.design.joinFacts
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaDialog
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SelectChip
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Locale


/** A person's page, or a company's or network's titles. */
@Composable
fun EntityScreen(page: EntityPage) {
    BackHandler { com.morivia.tv.design.ScreenLeave.run { AppGraph.trail.back() } }
    Box(Modifier.fillMaxSize().background(LocalMoriviaSurfaces.current.background)) {
        when (page) {
            is EntityPage.Person -> PersonScreen(page)
            is EntityPage.Company -> CompanyScreen(page)
        }
    }
}

/** What was fetched stays for the way back. */
private val people = HashMap<Pair<Int, Int>, TmdbPersonPage>()

@Composable
private fun PersonScreen(page: EntityPage.Person) {
    val key = page.id to AppGraph.tmdb.revision
    var person by remember(key) { mutableStateOf(people[key]) }
    var failed by remember(key) { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    // Films and series apart, when the person has both.
    var kind by rememberSaveable { mutableStateOf("") }
    val focusKey = rememberSaveable { mutableStateOf("") }
    val memory = remember { FocusMemory(focusKey, focusKey.value) }
    val first = remember { FocusRequester() }
    val grid = rememberLazyGridState()
    // While the name, picture or the films/series choice has focus, the page shows from its very top.
    var topFocused by remember { mutableStateOf(memory.restore.isEmpty()) }
    val spec = remember(grid) { TopScrollSpec(grid) { topFocused } }

    LaunchedEffect(key) {
        if (person != null) return@LaunchedEffect
        val found = AppGraph.tmdb.personPage(page.id)
        if (found == null) {
            failed = true
        } else {
            people[key] = found
            person = found
        }
    }
    val shown = person
    // What is fetched after the page has opened comes up gently instead of appearing all at once.
    val reveal = remember(key) { Animatable(if (person != null) 1f else 0f) }
    LaunchedEffect(shown != null || failed) {
        if ((shown != null || failed) && reveal.value < 1f) {
            if (AppGraph.settings.reduceMotion) reveal.snapTo(1f)
            else reveal.animateTo(1f, tween(PAGE_FADE_MS, easing = FastOutSlowInEasing))
        }
    }
    LaunchedEffect(shown != null, failed) { if (memory.restore.isEmpty()) runCatching { first.requestFocus() } }
    val titles = shown?.titles?.filter { kind.isEmpty() || it.type == kind }.orEmpty()

    CompositionLocalProvider(LocalBringIntoViewSpec provides spec) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(PosterColumns),
        state = grid,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 64.dp, end = 64.dp, top = 40.dp, bottom = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item(key = "header", span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.onFocusChanged { if (it.hasFocus) topFocused = true }) {
                // While loading, the picture's place is kept, so the name does not move when it arrives.
                if (shown?.photo != null || (shown == null && !failed)) {
                    Box(
                        Modifier.size(width = 170.dp, height = 255.dp).clip(RoundedCornerShape(14.dp))
                            .background(LocalMoriviaSurfaces.current.cardRest),
                    ) {
                        if (shown?.photo != null) {
                            AsyncImage(
                                model = shown.photo,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize().pageFade(reveal),
                            )
                        }
                    }
                    Spacer(Modifier.width(28.dp))
                }
                Column(Modifier.width(640.dp)) {
                    BasicText(shown?.name?.ifEmpty { page.name } ?: page.name, style = MoriviaText.Display.copy(color = Color.White))
                    Column(Modifier.pageFade(reveal)) {
                    val facts = listOfNotNull(shown?.born?.let(::day), shown?.birthplace)
                    if (facts.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        BasicText(joinFacts(facts), style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
                    }
                    shown?.biography?.let {
                        Spacer(Modifier.height(12.dp))
                        BasicText(
                            it,
                            maxLines = 6,
                            overflow = TextOverflow.Ellipsis,
                            style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary, lineHeight = 20.sp),
                        )
                    }
                    if (failed) {
                        Spacer(Modifier.height(12.dp))
                        BasicText(stringResource(R.string.entity_failed), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
                    }
                    Spacer(Modifier.height(16.dp))
                    if (shown?.biography != null) {
                        CapsuleButton(stringResource(R.string.detail_more), onClick = { reading = true }, modifier = Modifier.focusRequester(first))
                    } else if (failed) {
                        CapsuleButton(stringResource(R.string.entity_back), onClick = { AppGraph.trail.back() }, modifier = Modifier.focusRequester(first))
                    }
                    }
                }
            }
        }
        if (shown == null && !failed) {
            item(key = "loading", span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { MoriviaSpinner(size = 30.dp) }
            }
        }
        val kinds = shown?.titles?.map { it.type }?.distinct().orEmpty()
        if (kinds.containsAll(listOf("movie", "series"))) {
            item(key = "kinds", span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    Modifier.pageFade(reveal).onFocusChanged { if (it.hasFocus) topFocused = true }.enterAtStart(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SelectChip(stringResource(R.string.streams_all), kind.isEmpty(), { kind = "" })
                    SelectChip(typeLabel("movie"), kind == "movie", { kind = "movie" })
                    SelectChip(typeLabel("series"), kind == "series", { kind = "series" })
                }
            }
        }
        if (shown != null) {
            items(titles, key = { "${it.type}/${it.id}" }) { title ->
                val modifier = Modifier.remembered("title|${title.type}/${title.id}", memory)
                    .onFocusChanged { if (it.hasFocus) topFocused = false }
                // Without a biography the first title takes focus.
                val start = if (shown.biography == null && title === titles.first()) modifier.focusRequester(first) else modifier
                PosterCard(title, modifier = start.pageFade(reveal))
            }
        }
    }
    }

    if (reading && shown?.biography != null) {
        val close = remember { FocusRequester() }
        MoriviaDialog(onDismiss = { reading = false }, width = 680.dp) {
            LaunchedEffect(Unit) { runCatching { close.requestFocus() } }
            BasicText(shown.name, style = MoriviaText.Title.copy(color = Color.White))
            Spacer(Modifier.height(14.dp))
            Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                BasicText(shown.biography, style = MoriviaText.Content.copy(color = MoriviaColors.TextSecondary, lineHeight = 21.sp))
            }
            Spacer(Modifier.height(22.dp))
            CapsuleButton(stringResource(R.string.addons_close), onClick = { reading = false }, modifier = Modifier.focusRequester(close))
        }
    }
}

private val pagers = HashMap<String, CatalogPager>()

@Composable
private fun CompanyScreen(page: EntityPage.Company) {
    var type by rememberSaveable { mutableStateOf(if (page.network) "series" else "movie") }
    var sort by rememberSaveable { mutableStateOf("popular") }
    val focusKey = rememberSaveable { mutableStateOf("") }
    val memory = remember { FocusMemory(focusKey, focusKey.value) }
    val first = remember { FocusRequester() }
    val grid = rememberLazyGridState()
    var topFocused by remember { mutableStateOf(memory.restore.isEmpty()) }
    val spec = remember(grid) { TopScrollSpec(grid) { topFocused } }
    val key = "${page.network}/${page.id}/$type/$sort/${AppGraph.tmdb.revision}"
    val pager = remember(key) {
        // A list that failed to load is asked for again instead of showing the failure for good.
        pagers[key]?.takeUnless { it.failed && it.items.isEmpty() } ?: run {
            val source = AppGraph.tmdb.source
            val catalog = source.catalogs.first { it.type == type && it.id == sort }
            CatalogPager(source, catalog, mapOf((if (page.network) "network" else "company") to page.id.toString()), AppGraph.addons)
                .also { pagers[key] = it }
        }
    }
    LaunchedEffect(Unit) { if (memory.restore.isEmpty()) runCatching { first.requestFocus() } }
    LaunchedEffect(pager) {
        if (pager.items.isEmpty()) pager.loadMore()
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
            if (!pager.ended && !pager.loading && pager.items.isNotEmpty() && last >= pager.items.size - PosterColumns * 2) pager.loadMore()
        }
    }

    CompositionLocalProvider(LocalBringIntoViewSpec provides spec) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(PosterColumns),
        state = grid,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 64.dp, end = 64.dp, top = 40.dp, bottom = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item(key = "header", span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.onFocusChanged { if (it.hasFocus) topFocused = true }) {
                BasicText(page.name, style = MoriviaText.Display.copy(color = Color.White))
                Spacer(Modifier.height(18.dp))
                Row(Modifier.enterAtStart(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // A network only broadcasts series.
                    if (!page.network) {
                        SelectChip(typeLabel("movie"), type == "movie", { type = "movie" }, Modifier.focusRequester(first))
                        SelectChip(typeLabel("series"), type == "series", { type = "series" })
                        Spacer(Modifier.width(24.dp))
                    }
                    SelectChip(
                        stringResource(R.string.entity_popular),
                        sort == "popular",
                        { sort = "popular" },
                        if (page.network) Modifier.focusRequester(first) else Modifier,
                    )
                    SelectChip(stringResource(R.string.entity_top), sort == "top_rated", { sort = "top_rated" })
                    SelectChip(stringResource(R.string.entity_recent), sort == "recent", { sort = "recent" })
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        items(pager.items, key = { it.id }) { title ->
            PosterCard(title, modifier = Modifier.remembered("title|${title.id}", memory).onFocusChanged { if (it.hasFocus) topFocused = false })
        }
        if (pager.loading) {
            item(key = "loading", span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { MoriviaSpinner(size = 30.dp) }
            }
        } else if (pager.items.isEmpty() && pager.ended) {
            item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                BasicText(
                    stringResource(if (pager.failed) R.string.entity_failed else R.string.discover_empty),
                    style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary),
                )
            }
        }
    }
    }
}

/**
 * How a person's or company's page scrolls to the focused item, the same way Home does: while the top has focus the page
 * shows from its very top, as it also does for titles that fit on the screen below the whole top; further down, a focused row
 * of titles sits a little above the middle of the screen.
 */
@OptIn(ExperimentalFoundationApi::class)
private class TopScrollSpec(private val grid: LazyGridState, private val topFocused: () -> Boolean) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val atTop = grid.firstVisibleItemIndex == 0
        if (topFocused()) {
            return if (atTop) -grid.firstVisibleItemScrollOffset.toFloat() else offset - containerSize
        }
        // A title that still fits on the screen with the whole top above it (the first rows) keeps the top in view.
        if (atTop && offset + grid.firstVisibleItemScrollOffset + size <= containerSize) return -grid.firstVisibleItemScrollOffset.toFloat()
        return offset - containerSize * 0.3f
    }
}

/** "1971-03-02" as the device's own medium date. */
private fun day(value: String): String? = runCatching {
    val parsed = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(value) ?: return null
    DateFormat.getDateInstance(DateFormat.MEDIUM).format(parsed)
}.getOrNull()
