package com.morivia.tv.main

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.togetherWith
import com.morivia.tv.design.PictureCrossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.transformations
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.toArgb
import com.morivia.tv.design.joinFacts
import com.morivia.tv.AppGraph
import com.morivia.tv.HomeRow
import com.morivia.tv.HomeState
import com.morivia.tv.R
import com.morivia.tv.data.MetaPreview
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.IconCapsule
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaIcons
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import kotlinx.coroutines.delay

private const val HERO_KEY = "hero"

/**
 * What a page's restore key becomes once focus has landed: the card it named got focus back once, and
 * must not take it again when it scrolls out of view and back in.
 */
internal const val FOCUS_RESTORED = "\u0000restored"

private const val HERO_INTERVAL_MS = 9000L
private const val HERO_TRAILER_WAIT_MS = 3000L

/** Home: a rotating hero of featured titles, then one row per add-on catalog. */
@Composable
fun HomeScreen() {
    val graph = AppGraph
    // Installing, removing or moving an add-on rebuilds Home.
    LaunchedEffect(graph.addons.revision, graph.settings.catalogArrangement, graph.collections.signature) { graph.loadHome() }
    when (val state = graph.home) {
        HomeState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { MoriviaSpinner() }
        HomeState.Failed -> HomeMessage(stringResource(R.string.home_load_failed), stringResource(R.string.retry)) { graph.retryHome() }
        HomeState.NoAddons -> HomeMessage(stringResource(R.string.home_no_addons), stringResource(R.string.home_open_addons)) {
            graph.settingsSection = "CONTENT"
            graph.settingsIntoPane = true
            graph.mainTab = MainTab.SETTINGS.name
        }
        // New content (an add-on was added, removed or moved) starts again from the top.
        is HomeState.Ready -> key(state.revision) { HomeContent(state) }
    }
}

@Composable
private fun HomeMessage(text: String, button: String, onClick: () -> Unit) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
    Column(Modifier.fillMaxSize().padding(48.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        BasicText(text, style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        Spacer(Modifier.height(18.dp))
        CapsuleButton(button, onClick = onClick, modifier = Modifier.focusRequester(requester))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeContent(state: HomeState.Ready) {
    val listState = rememberLazyListState()
    val hero = if (AppGraph.settings.showHero) state.hero else emptyList()
    var heroIndex by rememberSaveable { mutableIntStateOf(0) }
    // A new set of featured titles (another hero source, other add-ons) starts again from its first title.
    var heroSeed by rememberSaveable { mutableStateOf("") }
    val heroSignature = hero.joinToString(",") { it.id }
    if (heroSignature != heroSeed) {
        heroSeed = heroSignature
        heroIndex = 0
    }
    val current = hero.getOrNull(heroIndex % hero.size.coerceAtLeast(1))

    // Focus comes back to the card (or hero) that had it when this page was last shown.
    var focusKey by rememberSaveable { mutableStateOf(HERO_KEY) }
    var restoreKey by remember { mutableStateOf(focusKey) }
    val heroRequester = remember { FocusRequester() }
    val firstCardKey = state.rows.firstOrNull()?.let { row -> "${row.key}|${row.items.firstOrNull()?.id ?: folderIds(row).firstOrNull()}" }
    var hasFocus by remember { mutableStateOf(false) }
    var heroFocused by remember { mutableStateOf(false) }
    val rowSpec = LocalBringIntoViewSpec.current
    val listSpec = remember(listState) { HomeScrollSpec(listState) { heroFocused } }
    LaunchedEffect(Unit) {
        delay(300)
        if (!hasFocus && hero.isNotEmpty()) runCatching { heroRequester.requestFocus() }
    }

    // The followed series' episode dates, for the New episodes row.
    LaunchedEffect(Unit) { if (AppGraph.settings.showNewEpisodes) runCatching { AppGraph.calendar.refresh() } }

    // With background trailers on, resting on the hero for a moment plays the title's trailer behind it, and the
    // hero stays on that title until the trailer ends.
    var heroTrailer by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(current?.id, heroFocused, AppGraph.settings.heroTrailers) {
        heroTrailer = null
        val item = current ?: return@LaunchedEffect
        if (!AppGraph.settings.heroTrailers || !heroFocused) return@LaunchedEffect
        delay(HERO_TRAILER_WAIT_MS)
        heroTrailer = runCatching { AppGraph.addons.meta(item.type, item.id)?.trailers?.firstOrNull() }.getOrNull()
    }

    LaunchedEffect(heroIndex, hero.size, heroTrailer) {
        if (hero.size > 1 && heroTrailer == null) {
            delay(HERO_INTERVAL_MS)
            heroIndex = (heroIndex + 1) % hero.size
        }
    }

    val backdropAlpha by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 0f
            else 1f - (listState.firstVisibleItemScrollOffset / 1100f).coerceIn(0f, 1f)
        }
    }

    val backdropShown by remember { derivedStateOf { backdropAlpha > 0f } }

    Box(Modifier.fillMaxSize().onFocusChanged { hasFocus = it.hasFocus }) {
        if (current != null) {
            // Fading by a cover of the page colour looks the same as lowering the alpha,
            // but needs no offscreen layer for the whole screen.
            if (backdropShown) {
                HeroBackdrop(
                    current, Modifier,
                    trailer = heroTrailer.takeIf { backdropAlpha >= 1f },
                    onTrailerEnd = { ended ->
                        heroTrailer = null
                        if (ended && hero.size > 1) heroIndex = (heroIndex + 1) % hero.size
                    },
                )
                val page = LocalMoriviaSurfaces.current.background
                Box(Modifier.matchParentSize().drawBehind { if (backdropAlpha < 1f) drawRect(page.copy(alpha = 1f - backdropAlpha)) })
            }
        }
        CompositionLocalProvider(LocalBringIntoViewSpec provides listSpec) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = if (hero.isEmpty()) 36.dp else 0.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(26.dp),
        ) {
            if (current != null) {
                item(HERO_KEY) {
                    HeroPanel(
                        item = current,
                        index = heroIndex % hero.size,
                        count = hero.size,
                        requester = heroRequester,
                        restore = restoreKey == HERO_KEY,
                        onFocusChange = { focused ->
                            heroFocused = focused
                            if (focused) { focusKey = HERO_KEY; restoreKey = FOCUS_RESTORED }
                        },
                        onNext = { heroIndex = (heroIndex + 1) % hero.size },
                    )
                }
            }
            val watching = if (AppGraph.settings.showContinue) AppGraph.history.continueWatching() else emptyList()
            if (watching.isNotEmpty()) {
                item("continue") {
                    CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                        ContinueRow(watching, restoreKey, onFocused = { focusKey = it; restoreKey = FOCUS_RESTORED })
                    }
                }
            }
            // A series already in Continue Watching is not shown twice.
            val watchingIds = watching.mapTo(HashSet()) { it.title.id }
            val fresh = if (AppGraph.settings.showNewEpisodes) AppGraph.calendar.newEpisodes().filter { it.series.id !in watchingIds } else emptyList()
            if (fresh.isNotEmpty()) {
                item("new_episodes") {
                    CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                        NewEpisodesRow(fresh, restoreKey, onFocused = { focusKey = it; restoreKey = FOCUS_RESTORED })
                    }
                }
            }
            // Favourite live channels, when the profile has live sources.
            if (AppGraph.settings.showLiveRow && AppGraph.live.sources.isNotEmpty()) {
                item("live_channels") {
                    CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) { LiveChannelsRow() }
                }
            }
            items(state.rows, key = { it.key }) { row ->
                val restore = if (hero.isEmpty() && restoreKey == HERO_KEY) firstCardKey else restoreKey
                // Rows scroll sideways the usual way.
                CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                    if (folderIds(row).isNotEmpty()) {
                        FolderRow(row, restore.orEmpty(), onFocused = { focusKey = it; restoreKey = FOCUS_RESTORED })
                    } else {
                        CatalogRow(row, restore.orEmpty(), onFocused = { focusKey = it; restoreKey = FOCUS_RESTORED })
                    }
                }
            }
        }
        }
    }
}

/**
 * How Home scrolls to the focused item: the hero always shows whole (the list goes back to the top),
 * and a focused row sits a little above the middle of the screen.
 */
@OptIn(ExperimentalFoundationApi::class)
internal class HomeScrollSpec(
    private val list: LazyListState,
    private val heroFocused: () -> Boolean,
) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        if (heroFocused()) {
            return if (list.firstVisibleItemIndex == 0) -list.firstVisibleItemScrollOffset.toFloat() else offset - containerSize
        }
        return offset - containerSize * 0.3f
    }
}

@Composable
private fun HeroBackdrop(item: MetaPreview, modifier: Modifier, trailer: String? = null, onTrailerEnd: (ended: Boolean) -> Unit = {}) {
    val background = LocalMoriviaSurfaces.current.background
    val whole = AppGraph.settings.fullHero
    val context = LocalContext.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val shade = remember(background, whole, rtl) {
        HeroShade(background.toArgb(), bottomAlpha = if (whole) 0.85f else 1f, rtl = rtl)
    }
    Box(modifier.fillMaxWidth().then(if (whole) Modifier.fillMaxHeight() else Modifier.height(470.dp))) {
        // The shading is painted into the picture itself (see HeroShade), so a frame
        // draws one full-screen layer here instead of three.
        PictureCrossfade(item.background, Modifier.fillMaxSize(), durationMs = 600) { url ->
            val request = remember(url, shade) {
                ImageRequest.Builder(context)
                    .data(url)
                    .transformations(shade)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (trailer != null) {
            androidx.compose.runtime.key(trailer) { BackgroundTrailer(trailer, background, rtl, onTrailerEnd) }
        }
    }
}

@Composable
private fun HeroPanel(
    item: MetaPreview,
    index: Int,
    count: Int,
    requester: FocusRequester,
    restore: Boolean,
    onFocusChange: (Boolean) -> Unit,
    onNext: () -> Unit,
) {
    if (restore) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
    Column(
        Modifier
            .fillMaxWidth()
            // A long name or description lets the hero grow instead of being cut off at the top.
            .heightIn(min = 392.dp)
            .padding(start = 48.dp, end = 48.dp, top = 28.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.Bottom,
    ) {
        // Both titles rest on the same bottom line while they cross, so a shorter one never jumps down afterwards.
        AnimatedContent(
            targetState = item,
            contentAlignment = Alignment.BottomStart,
            transitionSpec = { (EnterTransition.None togetherWith ExitTransition.None).using(SizeTransform(clip = false)) },
            label = "heroText",
        ) { shown ->
            // Faded while drawing (no offscreen layer): the Streamer's GPU cannot afford one per frame.
            val alpha by transition.animateFloat(
                transitionSpec = { if (targetState == EnterExitState.Visible) tween(240, delayMillis = 140) else tween(140) },
                label = "heroTextAlpha",
            ) { if (it == EnterExitState.Visible) 1f else 0f }
            Box(Modifier.graphicsLayer { this.alpha = alpha; compositingStrategy = CompositingStrategy.ModulateAlpha }) {
                HeroText(shown)
            }
        }
        Spacer(Modifier.height(22.dp))
        Row(
            Modifier.onFocusChanged { onFocusChange(it.hasFocus) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val goTo = when (item.type) {
                "movie" -> stringResource(R.string.home_go_to_movie)
                "series" -> stringResource(R.string.home_go_to_series)
                else -> stringResource(R.string.home_go_to_title)
            }
            CapsuleButton(goTo, onClick = { openTitle(item) }, primary = true, modifier = Modifier.focusRequester(requester))
            IconCapsule(MoriviaIcons.Info, stringResource(R.string.home_info), onClick = { openTitle(item) })
            if (count > 1) {
                IconCapsule(MoriviaIcons.ChevronRight, stringResource(R.string.home_next), onClick = onNext)
                Spacer(Modifier.width(10.dp))
                HeroDots(index, count)
            }
        }
    }
}

/** The rating sites for the big picture on Home, when Settings → Integrations → MDBList puts them there. */
@Composable
internal fun heroRatings(item: MetaPreview): List<com.morivia.tv.data.SiteRating> {
    val mdblist = AppGraph.mdblist
    val wanted = mdblist.showsRatings && mdblist.ratingsOnHome
    var found by remember(item.id) { mutableStateOf<List<com.morivia.tv.data.SiteRating>>(emptyList()) }
    LaunchedEffect(item.id, wanted) { found = if (wanted) mdblist.ratings(item.id, item.type == "movie") else emptyList() }
    return if (wanted) mdblist.shown(found) else emptyList()
}

@Composable
internal fun HeroRatingsLine(ratings: List<com.morivia.tv.data.SiteRating>) {
    if (ratings.isEmpty()) return
    Spacer(Modifier.height(6.dp))
    BasicText(
        ratings.joinToString("    ") { "${it.site} ${it.text}" },
        style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary),
    )
}

@Composable
private fun HeroText(item: MetaPreview) {
    Column {
        var logoFailed by remember(item.logo) { mutableStateOf(item.logo == null) }
        if (!logoFailed) {
            AsyncImage(
                model = item.logo,
                contentDescription = item.name,
                contentScale = ContentScale.Fit,
                alignment = Alignment.BottomStart,
                onError = { logoFailed = true },
                modifier = Modifier.size(width = 360.dp, height = 104.dp),
            )
        } else {
            BasicText(
                item.name,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(560.dp),
                style = MoriviaText.Display.copy(color = Color.White, fontSize = 36.sp, lineHeight = 42.sp),
            )
        }
        Spacer(Modifier.height(14.dp))
        val ratings = heroRatings(item)
        val parts = buildList {
            add(typeLabel(item.type, plural = false))
            if (item.genres.isNotEmpty()) add(item.genres.take(2).joinToString(", "))
            item.releaseInfo?.let(::add)
            // The sites' row below already says IMDb's; two numbers for it would disagree.
            if (ratings.none { it.id == "imdb" }) item.imdbRating?.let { add("★ $it") }
        }
        BasicText(joinFacts(parts), style = MoriviaText.Body.copy(color = Color.White.copy(alpha = 0.82f)))
        HeroRatingsLine(ratings)
        if (item.description != null) {
            Spacer(Modifier.height(10.dp))
            BasicText(
                item.description,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(520.dp),
                style = MoriviaText.Content.copy(color = MoriviaColors.TextSecondary, lineHeight = 20.sp),
            )
        }
    }
}

@Composable
private fun HeroDots(index: Int, count: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(count) { i ->
            val width by animateDpAsState(if (i == index) 18.dp else 6.dp, tween(200), label = "heroDot")
            Box(
                Modifier
                    .size(width = width, height = 6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (i == index) Color.White else Color.White.copy(alpha = 0.35f)),
            )
        }
    }
}

@Composable
internal fun CatalogRow(row: HomeRow, restoreKey: String, onFocused: (String) -> Unit, showType: Boolean = true) {
    val rowState = rememberLazyListState()
    Column {
        Row(Modifier.padding(start = 48.dp, bottom = 10.dp), verticalAlignment = Alignment.Bottom) {
            BasicText(row.name, style = MoriviaText.RowTitle.copy(color = Color.White))
            if (AppGraph.settings.showAddonName && row.collectionId == null) {
                Spacer(Modifier.width(10.dp))
                BasicText(row.addon.name, style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
            }
            Spacer(Modifier.width(10.dp))
            if (showType && row.collectionId == null && AppGraph.settings.showCatalogType) BasicText(typeLabel(row.catalog.type), style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
        }
        LazyRow(
            state = rowState,
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(row.items, key = { it.id }) { item ->
                val key = "${row.key}|${item.id}"
                val requester = remember { FocusRequester() }
                if (key == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                PosterCard(
                    item,
                    modifier = Modifier.focusRequester(requester),
                    height = RowCardHeight,
                    onFocused = { onFocused(key) },
                )
            }
            item("see_all") {
                val key = "${row.key}|see_all"
                val requester = remember { FocusRequester() }
                if (key == restoreKey) LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
                SeeAllCard(
                    modifier = Modifier.focusRequester(requester),
                    onFocused = { onFocused(key) },
                    onClick = { AppGraph.seeAll = row },
                )
            }
        }
    }
}
