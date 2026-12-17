package com.morivia.tv.main

import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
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
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.onSizeChanged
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
import com.morivia.tv.data.ROW_TITLES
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

@Composable
private fun HomeContent(state: HomeState.Ready) {
    val hero = if (AppGraph.settings.showHero) state.hero else emptyList()
    // Focus comes back to the card (or hero) that had it when this page was last shown.
    var focusKey by rememberSaveable { mutableStateOf(HERO_KEY) }
    var restoreKey by remember { mutableStateOf(focusKey) }
    // Back from a title shows Home as it was left; focus goes back to the card that had it.
    val returns = com.morivia.tv.design.LocalReturns.current
    LaunchedEffect(returns) { if (returns > 0) restoreKey = focusKey }
    val firstCardKey = state.rows.firstOrNull()?.let { row -> "${row.key}|${row.items.firstOrNull()?.id ?: folderIds(row).firstOrNull()}" }

    // The followed series' episode dates, for the New episodes row.
    LaunchedEffect(Unit) { if (AppGraph.settings.showNewEpisodes) runCatching { AppGraph.calendar.refresh() } }

    HeroPage(
        hero = hero,
        restoreHero = restoreKey == HERO_KEY,
        onHeroFocused = { focusKey = HERO_KEY; restoreKey = FOCUS_RESTORED },
    ) { rowSpec ->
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
        if (AppGraph.settings.liveTv && AppGraph.settings.showLiveRow && AppGraph.live.sources.isNotEmpty()) {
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

/**
 * A page that starts with the rotating hero of featured titles, as Home does, and goes on with [content]. The
 * Movies and Series pages use it too, so the hero looks and behaves the same everywhere and follows the same
 * settings. [content] gets the sideways scroll behaviour its rows should use.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HeroPage(
    hero: List<MetaPreview>,
    restoreHero: Boolean,
    onHeroFocused: () -> Unit,
    noHeroTop: androidx.compose.ui.unit.Dp = 36.dp,
    spacing: androidx.compose.ui.unit.Dp = 26.dp,
    content: LazyListScope.(rowSpec: BringIntoViewSpec) -> Unit,
) {
    val listState = rememberLazyListState()
    var heroIndex by rememberSaveable { mutableIntStateOf(0) }
    // A new set of featured titles (another hero source, other add-ons) starts again from its first title.
    var heroSeed by rememberSaveable { mutableStateOf("") }
    val heroSignature = hero.joinToString(",") { it.id }
    if (heroSignature != heroSeed) {
        heroSeed = heroSignature
        heroIndex = 0
    }
    val current = hero.getOrNull(heroIndex % hero.size.coerceAtLeast(1))

    val heroRequester = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    var heroFocused by remember { mutableStateOf(false) }
    val rowSpec = LocalBringIntoViewSpec.current
    val listSpec = remember(listState) { HomeScrollSpec(listState) { heroFocused } }
    LaunchedEffect(Unit) {
        delay(300)
        if (!hasFocus && hero.isNotEmpty()) runCatching { heroRequester.requestFocus() }
    }

    // With background trailers on, resting on the hero for a moment plays the title's trailer behind it, and the
    // hero stays on that title until the trailer ends.
    // Both wait while a page covers Home.
    val covered = com.morivia.tv.design.LocalCovered.current
    var heroTrailer by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(current?.id, heroFocused, AppGraph.settings.heroTrailers, covered) {
        heroTrailer = null
        val item = current ?: return@LaunchedEffect
        if (covered || !AppGraph.settings.heroTrailers || !heroFocused) return@LaunchedEffect
        delay(HERO_TRAILER_WAIT_MS)
        heroTrailer = runCatching { AppGraph.addons.meta(item.type, item.id)?.trailers?.firstOrNull() }.getOrNull()
    }

    LaunchedEffect(heroIndex, hero.size, heroTrailer, covered) {
        if (!covered && hero.size > 1 && heroTrailer == null) {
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
                    // The next title's picture is read and shaded ahead, so moving on to it does not wait for it.
                    next = hero.getOrNull((heroIndex + 1) % hero.size)?.takeIf { hero.size > 1 },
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
            // Room under the last row, so every row (the last ones too, and on a short page such as Movies) can come
            // to the same height on screen: moving from row to row is then one even step, never a hop up or down.
            contentPadding = PaddingValues(
                top = if (hero.isEmpty()) noHeroTop else 0.dp,
                bottom = with(androidx.compose.ui.platform.LocalDensity.current) { (androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height * ROW_ROOM).toDp() },
            ),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            if (current != null) {
                item(HERO_KEY) {
                    HeroPanel(
                        item = current,
                        index = heroIndex % hero.size,
                        count = hero.size,
                        requester = heroRequester,
                        restore = restoreHero,
                        onFocusChange = { focused ->
                            heroFocused = focused
                            if (focused) onHeroFocused()
                        },
                        onNext = { heroIndex = (heroIndex + 1) % hero.size },
                    )
                }
            }
            content(rowSpec)
        }
        }
    }
}

/**
 * How Home scrolls to the focused item: the hero always shows whole (the list goes back to the top),
 * and a focused row sits a little above the middle of the screen.
 */
/** The part of the screen left free under the last row; with [HomeScrollSpec] at 30 % every row can rest there. */
private const val ROW_ROOM = 0.45f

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
private fun HeroBackdrop(item: MetaPreview, modifier: Modifier, next: MetaPreview? = null, trailer: String? = null, onTrailerEnd: (ended: Boolean) -> Unit = {}) {
    val background = LocalMoriviaSurfaces.current.background
    val whole = AppGraph.settings.fullHero
    val context = LocalContext.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val shade = remember(background, whole, rtl) {
        HeroShade(background.toArgb(), bottomAlpha = if (whole) 0.85f else 1f, rtl = rtl)
    }
    // The picture is asked for at the hero's own size, both when it is read ahead and when it is shown, so the
    // one read ahead is the very one in the memory cache (same size, same shading) and no larger than needed.
    var box by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    LaunchedEffect(next?.background, shade, box) {
        val url = next?.background ?: return@LaunchedEffect
        if (box == androidx.compose.ui.unit.IntSize.Zero) return@LaunchedEffect
        coil3.SingletonImageLoader.get(context).enqueue(
            ImageRequest.Builder(context).data(url).size(box.width, box.height).transformations(shade).build(),
        )
    }
    Box(modifier.fillMaxWidth().then(if (whole) Modifier.fillMaxHeight() else Modifier.height(470.dp)).onSizeChanged { box = it }) {
        // The shading is painted into the picture itself (see HeroShade), so a frame
        // draws one full-screen layer here instead of three.
        PictureCrossfade(item.background, Modifier.fillMaxSize(), durationMs = 600) { url ->
            val request = remember(url, shade, box) {
                ImageRequest.Builder(context)
                    .data(url)
                    .apply { if (box != androidx.compose.ui.unit.IntSize.Zero) size(box.width, box.height) }
                    .transformations(shade)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                onSuccess = { com.morivia.tv.design.SharedStage.homePicture = true },
                onError = { com.morivia.tv.design.SharedStage.homePicture = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (trailer != null) {
            androidx.compose.runtime.key(trailer) { BackgroundTrailer(trailer, background, rtl, onTrailerEnd, muted = AppGraph.settings.heroTrailersMuted) }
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
    // A long name or description lets the hero grow instead of being cut off at the top, but it never shrinks back:
    // the rows under it stay where they are while the featured titles change, instead of moving up and down.
    val density = androidx.compose.ui.platform.LocalDensity.current
    var tallest by remember { mutableStateOf(392.dp) }
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = tallest)
            .onSizeChanged { with(density) { it.height.toDp() }.let { h -> if (h > tallest) tallest = h } }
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
                transitionSpec = { if (targetState == EnterExitState.Visible) tween(com.morivia.tv.design.RAIL_MS, delayMillis = 140, easing = androidx.compose.animation.core.FastOutSlowInEasing) else tween(140) },
                label = "heroTextAlpha",
            ) { if (it == EnterExitState.Visible) 1f else 0f }
            Box(Modifier.graphicsLayer { this.alpha = alpha; compositingStrategy = CompositingStrategy.ModulateAlpha }) {
                HeroText(shown)
            }
        }
        Spacer(Modifier.height(22.dp))
        Row(
            Modifier.onFocusChanged { onFocusChange(it.hasFocus) }.enterAtStart(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // The words change when the new title shows, not while the old one is still fading out.
            var labelType by remember { mutableStateOf(item.type) }
            LaunchedEffect(item.type) {
                kotlinx.coroutines.delay(140)
                labelType = item.type
            }
            val goTo = when (labelType) {
                "movie" -> stringResource(R.string.home_go_to_movie)
                "series" -> stringResource(R.string.home_go_to_series)
                else -> stringResource(R.string.home_go_to_title)
            }
            CapsuleButton(goTo, onClick = { openTitle(item) }, primary = true, modifier = Modifier.focusRequester(requester))
            // Sources opens the title's source list, for the episode its page's Play would start (Oscar, 2026-12-16).
            // Back from the list lands on Sources again.
            val sourcesScope = rememberCoroutineScope()
            val sourcesFocus = remember { FocusRequester() }
            var sourcesOpened by remember { mutableStateOf(false) }
            val listShown = AppGraph.streams.request != null
            LaunchedEffect(listShown) {
                if (listShown || !sourcesOpened) return@LaunchedEffect
                sourcesOpened = false
                for (tries in 0 until 20) {
                    delay(50)
                    if (runCatching { sourcesFocus.requestFocus() }.getOrDefault(false)) break
                }
            }
            IconCapsule(MoriviaIcons.Sources, stringResource(R.string.player_sources), modifier = Modifier.focusRequester(sourcesFocus), onClick = {
                sourcesOpened = true
                sourcesScope.launch {
                    val meta = AppGraph.detail.full(item)
                    AppGraph.streams.open(meta, heroTarget(meta))
                }
            })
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
            val width by animateDpAsState(if (i == index) 18.dp else 6.dp, com.morivia.tv.design.railMotion(), label = "heroDot")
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
    // The next screenful of cards is built, and its pictures asked for, while the row rests, so moving right never
    // waits for a new card to be laid out or decoded.
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    val rowState = rememberLazyListState(cacheWindow = androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow(aheadFraction = 1f, behindFraction = 0.5f))
    LaunchedEffect(row.key, row.items.size) {
        com.morivia.tv.data.Diag.log { "row '${row.title ?: row.catalog.name}' (${row.addon.name}): ${row.items.size} loaded, ${row.items.take(ROW_TITLES).size} shown + Show all" }
    }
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
        val first = remember { FocusRequester() }
        val scope = rememberCoroutineScope()
        LazyRow(
            state = rowState,
            modifier = Modifier.firstOnEnter(rowState, first, scope, row.items.firstOrNull()?.id),
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // A row shows at most [ROW_TITLES] titles; "Show all" at its end opens the whole catalog.
            itemsIndexed(row.items.take(ROW_TITLES), key = { _, it -> it.id }) { index, item ->
                val key = "${row.key}|${item.id}"
                val requester = if (index == 0) first else remember { FocusRequester() }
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

/**
 * Coming into a row from above or below lands on its first title, always (Oscar, 2026-12-16). A row left scrolled
 * along glides back to its start first, and focus follows when the first title is ready. When the row's titles
 * change while it does not have focus (Continue Watching after a title was watched, a catalog that loaded again),
 * the row shows its start again: a list keeps its old first card in place otherwise, with the new first one out of
 * view to the left. [firstKey] is the first title's key.
 */
internal fun Modifier.firstOnEnter(
    state: androidx.compose.foundation.lazy.LazyListState,
    first: FocusRequester,
    scope: kotlinx.coroutines.CoroutineScope,
    firstKey: Any? = null,
): Modifier = composed {
    var inRow by remember { mutableStateOf(false) }
    val shownFirst = rememberSaveable { mutableStateOf(firstKey?.toString()) }
    LaunchedEffect(firstKey) {
        val key = firstKey?.toString()
        if (key == shownFirst.value) return@LaunchedEffect
        shownFirst.value = key
        if (!inRow && (state.firstVisibleItemIndex != 0 || state.firstVisibleItemScrollOffset != 0)) state.scrollToItem(0)
    }
    onFocusChanged { inRow = it.hasFocus }.focusProperties {
        onEnter = {
            val dir = requestedFocusDirection
            if (dir == androidx.compose.ui.focus.FocusDirection.Down || dir == androidx.compose.ui.focus.FocusDirection.Up) {
                val ready = state.firstVisibleItemIndex == 0 && state.layoutInfo.visibleItemsInfo.any { it.index == 0 } &&
                    runCatching { first.requestFocus() }.getOrDefault(false)
                if (!ready) {
                    cancelFocusChange()
                    scope.launch {
                        if (state.firstVisibleItemIndex != 0 || state.firstVisibleItemScrollOffset != 0) state.animateScrollToItem(0)
                        // The first card may need a frame or two to be laid out before it can take focus.
                        for (tries in 0 until 10) {
                            if (runCatching { first.requestFocus() }.getOrDefault(false)) break
                            androidx.compose.runtime.withFrameNanos { }
                        }
                    }
                }
            }
        }
    }
}

/** The episode the title page's Play starts: the one in progress, else the first aired one not watched, else the first. */
private fun heroTarget(meta: com.morivia.tv.data.MetaDetail): com.morivia.tv.data.Video? {
    if (meta.type == "movie") return null
    val history = AppGraph.history
    val current = history.currentFor(meta.id)
    val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
    val regular = meta.videos.filter { (it.season ?: 1) > 0 && (it.released?.take(10)?.let { day -> day <= today } ?: true) }
    return meta.videos.firstOrNull { it.id == current?.videoId }
        ?: regular.firstOrNull { !history.isWatched(it.id) }
        ?: regular.firstOrNull()
        ?: meta.videos.firstOrNull()
}
