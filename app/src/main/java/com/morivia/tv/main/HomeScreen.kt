package com.morivia.tv.main

import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.input.key.onPreviewKeyEvent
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
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.draw.drawWithContent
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
import com.morivia.tv.design.steadyTo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

private const val HERO_KEY = "hero"


/**
 * What a page's restore key becomes once focus has landed: the card it named got focus back once, and
 * must not take it again when it scrolls out of view and back in.
 */
internal const val FOCUS_RESTORED = "\u0000restored"

private const val HERO_INTERVAL_MS = 9000L
internal const val ROW_STEP_MS = 180L
internal const val CARD_STEP_MS = 110L
/** How long a row left up or down takes to glide back to its first card. */
private const val ROW_RETURN_MS = 520
/** Where a row's cards go out of sight on the left: the page's edge, less room for a focused card to grow. */
private val ROW_EDGE = 38.dp
private const val COVER_WORDS_OUT_MS = 90
private const val COVER_WORDS_IN_MS = 220
private const val COVER_WORDS_IN_DELAY_MS = 120
private const val HERO_TRAILER_WAIT_MS = 3000L

/** The wait for Home's rows shows its spinner after this long (395). */
private const val SPINNER_AFTER_MS = 300L

/** Hidden behind another page, Home is rebuilt once nothing has been drawn for this long (380)... */
private const val HIDDEN_HOME_STILL_MS = 250L
/** ...but never later than this. */
private const val HIDDEN_HOME_WAIT_MS = 3_000L
private const val HIDDEN_HOME_POLL_MS = 50L

/** Arriving, Home is built in this many pieces, one a frame (hero, Continue, New episodes, Live, then rows), then whole. */
private const val STAGED_PIECES = 6

/** Home: a rotating hero of featured titles, then one row per add-on catalog. */
@Composable
fun HomeScreen() {
    val graph = AppGraph
    // While Home is hidden behind another page (Settings: own add-ons, an add-on installed or moved), its rebuild
    // waits until that page has stood still for a moment, so Home's heavy frames never fall inside a toggle's, a
    // list's or a picture's fade there (380). Home shown, or gone back to meanwhile: at once, as before.
    val hiddenTab = graph.mainTab != MainTab.HOME.name
    val view = androidx.compose.ui.platform.LocalView.current
    val lastDraw = remember { longArrayOf(0L) }
    androidx.compose.runtime.DisposableEffect(view) {
        val listener = android.view.ViewTreeObserver.OnDrawListener { lastDraw[0] = android.os.SystemClock.uptimeMillis() }
        view.viewTreeObserver.addOnDrawListener(listener)
        onDispose { view.viewTreeObserver.removeOnDrawListener(listener) }
    }
    suspend fun awaitStill() {
        kotlinx.coroutines.withTimeoutOrNull(HIDDEN_HOME_WAIT_MS) {
            while (android.os.SystemClock.uptimeMillis() - lastDraw[0] < HIDDEN_HOME_STILL_MS) delay(HIDDEN_HOME_POLL_MS)
        }
    }
    // Installing, removing or moving an add-on rebuilds Home.
    LaunchedEffect(graph.addons.revision, graph.settings.catalogArrangement, graph.collections.signature, hiddenTab) {
        if (hiddenTab) awaitStill()
        graph.loadHome()
    }
    // While the app fades into Main, Home stays as it was built before the fade: new rows (a reload after the
    // profile's add-ons or account came in) wait until the fade has ended, so no rebuild falls inside it.
    val live = graph.home
    val entering = enteringHome()
    val kept = remember { arrayOfNulls<HomeState>(1) }
    // Hidden, new rows are taken in only once the page in front stands still (380).
    var quietHome by remember { mutableStateOf(live) }
    LaunchedEffect(live, hiddenTab) {
        if (hiddenTab && quietHome !== live) awaitStill()
        quietHome = live
    }
    val shownLive = if (hiddenTab) quietHome else live
    val home = kept[0]?.takeIf { entering } ?: shownLive.also { kept[0] = it }
    SoftStages(home, atOnce = hiddenTab) { state, waiting ->
        when (state) {
            HomeState.Loading -> HomeWait(waiting)
            // While the message fades away its button does nothing more.
            HomeState.Failed -> HomeMessage(stringResource(R.string.home_load_failed), stringResource(R.string.retry)) {
                if (graph.home == HomeState.Failed) graph.retryHome()
            }
            HomeState.NoAddons -> HomeMessage(stringResource(R.string.home_no_addons), stringResource(R.string.home_open_addons)) {
                graph.settingsSection = "CONTENT"
                graph.settingsIntoPane = true
                graph.mainTab = MainTab.SETTINGS.name
            }
            // New content (an add-on was added, removed or moved) starts again from the top.
            is HomeState.Ready -> key(state.revision) { HomeContent(state) }
        }
    }
}

/** What counts as the same stage of Home: rows that fill in stay on the page, anything else is a new page. */
private fun stageOf(state: HomeState): Any = if (state is HomeState.Ready) state.revision else state

/**
 * The wait, a message and the rows give way to each other softly (395): a cover of the page colour comes in over the old
 * one, the next is built under it, and the cover fades away, as the tabs do; Home itself never gets a layer of its own.
 * Rows that are ready when the page opens have no cover at all, and with [atOnce] (Home behind another page) nothing fades.
 */
@Composable
private fun SoftStages(state: HomeState, atOnce: Boolean, content: @Composable (HomeState, BooleanArray) -> Unit) {
    var shown by remember { mutableStateOf(state) }
    val latest by androidx.compose.runtime.rememberUpdatedState(state)
    // Whether the wait's spinner has come yet: before that the page is empty and there is nothing to fade out.
    val spinner = remember { booleanArrayOf(false) }
    val cover = remember { androidx.compose.animation.core.Animatable(0f) }
    val same = atOnce || stageOf(state) == stageOf(shown)
    val coverMs = if (AppGraph.settings.reduceMotion) 0 else com.morivia.tv.design.RAIL_MS
    LaunchedEffect(stageOf(state), atOnce) {
        if (!same) {
            if (shown == HomeState.Loading && !spinner[0]) cover.snapTo(1f) else cover.steadyTo(1f, coverMs)
            spinner[0] = false
            shown = latest
            // The next one's first frames are its heaviest: the cover moves once they come on time again, and then only
            // as fast as frames are drawn, so rows that came late never stand there from one frame to the next.
            com.morivia.tv.design.settle()
        } else {
            shown = latest
        }
        if (cover.value > 0f) if (atOnce) cover.snapTo(0f) else cover.steadyTo(0f, coverMs)
    }
    val page = com.morivia.tv.design.LocalMoriviaSurfaces.current.background
    Box(Modifier.fillMaxSize().drawWithContent { drawContent(); if (cover.value > 0f) drawRect(page, alpha = cover.value) }) {
        content(if (same) state else shown, spinner)
    }
}

/** The wait for Home's rows: a short one shows nothing, a longer one a spinner that comes in softly (395). */
@Composable
private fun HomeWait(shownYet: BooleanArray) {
    var spinning by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(SPINNER_AFTER_MS)
        spinning = true
        shownYet[0] = true
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        androidx.compose.animation.AnimatedVisibility(
            spinning,
            enter = androidx.compose.animation.fadeIn(com.morivia.tv.design.railMotion()),
            exit = androidx.compose.animation.fadeOut(com.morivia.tv.design.railMotion()),
        ) { MoriviaSpinner() }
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
    LaunchedEffect(returns) {
        if (returns <= 0) return@LaunchedEffect
        val key = focusKey
        restoreKey = key
        holdFocus(key, { focusKey }) { focusKey = it; restoreKey = it }
    }
    BackFromTrailer({ focusKey }) { focusKey = it; restoreKey = it }
    val firstCardKey = state.rows.firstOrNull()?.let { row -> "${row.key}|${row.items.firstOrNull()?.id ?: folderIds(row).firstOrNull()}" }

    // While the app fades into Home, Continue watching stays as it was when Home was built: what the account and the
    // services bring meanwhile shows once the fade has ended.
    // (The owner removed the New episodes row completely on 2026-12-20; its piece number 2 below is kept so the rows that
    // follow are built in the same frames as before.)
    val keptWatching = remember { arrayOfNulls<List<com.morivia.tv.data.WatchEntry>>(1) }
    // Arriving into Main (from the loading screen or Who's watching), Home is built unseen a piece a frame: the big
    // picture first, then one row more each frame, so no single frame builds the whole page before the fade starts.
    val arriving = remember { com.morivia.tv.design.RootFade.fading || com.morivia.tv.design.RootFade.shown != com.morivia.tv.Screen.Main }
    var built by remember { androidx.compose.runtime.mutableIntStateOf(if (arriving) 0 else Int.MAX_VALUE) }
    LaunchedEffect(Unit) {
        while (built < STAGED_PIECES) {
            androidx.compose.runtime.withFrameNanos { }
            built++
        }
        built = Int.MAX_VALUE
    }

    HeroPage(
        hero = hero,
        tab = MainTab.HOME.name,
        restoreHero = restoreKey == HERO_KEY,
        onHeroFocused = { focusKey = HERO_KEY; restoreKey = FOCUS_RESTORED },
    ) { rowSpec ->
        val entering = enteringHome()
        val liveWatching = if (AppGraph.settings.showContinue) AppGraph.history.continueWatching() else emptyList()
        val watching = keptWatching[0]?.takeIf { entering } ?: liveWatching.also { keptWatching[0] = it }
        if (watching.isNotEmpty() && built >= 1) {
            item("continue") {
                CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                    ContinueRow(watching, restoreKey, onFocused = { focusKey = it; restoreKey = FOCUS_RESTORED })
                }
            }
        }
        // Favourite live channels, when the profile has live sources.
        if (AppGraph.settings.liveTv && AppGraph.settings.showLiveRow && AppGraph.live.sources.isNotEmpty() && built >= 3) {
            item("live_channels") {
                CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) { LiveChannelsRow() }
            }
        }
        items(if (built >= STAGED_PIECES) state.rows else state.rows.take((built - 3).coerceAtLeast(0)), key = { it.key }) { row ->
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
    /** The featured titles are still on their way: their place is kept empty instead of showing others first. */
    heroComing: Boolean = false,
    /** The tab this page is ([MainTab] name): while another tab is shown, the hero goes back to its first title. */
    tab: String? = null,
    content: LazyListScope.(rowSpec: BringIntoViewSpec) -> Unit,
) {
    // The rows half a screen ahead and behind are kept built, so a step up or down never waits for a row to be laid out.
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    val listState = rememberLazyListState(cacheWindow = androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow(aheadFraction = 0.5f, behindFraction = 0.5f))
    // Every visit to the page starts on the first featured title.
    var heroIndex by remember { mutableIntStateOf(0) }
    // A new set of featured titles (another hero source, other add-ons) starts again from its first title.
    var heroSeed by rememberSaveable { mutableStateOf("") }
    val heroSignature = hero.joinToString(",") { it.id }
    if (heroSignature != heroSeed) {
        heroSeed = heroSignature
        heroIndex = 0
    }
    // A tab stays built while hidden; it goes back to its first title then, unseen, so coming back to the page shows
    // that title at once instead of the one it was left on, changing over as it appears.
    if (tab != null) LaunchedEffect(AppGraph.mainTab) { if (AppGraph.mainTab != tab) heroIndex = 0 }
    val current = hero.getOrNull(heroIndex % hero.size.coerceAtLeast(1))
    // Only the page in front reads, and only the title shown and the next one: reading every title on Home, Movies
    // and Series at once right after the app starts took the Streamer's time from the first swipes.
    LaunchedEffect(hero, heroIndex, AppGraph.mainTab) {
        if (hero.isEmpty() || (tab != null && AppGraph.mainTab != tab)) return@LaunchedEffect
        for (step in 0..1) {
            val item = hero[(heroIndex + step) % hero.size]
            if (HeroFacts.known(item)) continue
            if (step > 0) kotlinx.coroutines.delay(HERO_FACTS_NEXT_DELAY_MS)
            runCatching { HeroFacts.read(item) }
        }
    }

    val heroRequester = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    var heroFocused by remember { mutableStateOf(false) }
    val rowSpec = LocalBringIntoViewSpec.current
    val listSpec = remember(listState) { StillAfterTrailer(HomeScrollSpec(listState) { heroFocused }) }
    // While a trailer plays its window holds the focus; when it closes the page stands where it was left.
    val trailerOn = AppGraph.trailer != null
    val trailerSpot = remember { intArrayOf(-1, 0) }
    LaunchedEffect(trailerOn) {
        if (trailerOn) { trailerSpot[0] = listState.firstVisibleItemIndex; trailerSpot[1] = listState.firstVisibleItemScrollOffset; return@LaunchedEffect }
        val index = trailerSpot[0].takeIf { it >= 0 } ?: return@LaunchedEffect
        trailerSpot[0] = -1
        repeat(TRAILER_BACK_FRAMES + 2) {
            androidx.compose.runtime.withFrameNanos { }
            if (listState.firstVisibleItemIndex != index || listState.firstVisibleItemScrollOffset != trailerSpot[1]) listState.scrollToItem(index, trailerSpot[1])
        }
    }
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
        if (covered || !AppGraph.settings.heroTrailers || !heroFocused || com.morivia.tv.data.YouTubeTrailers.TRAILERS_PAUSED) return@LaunchedEffect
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

    // A held key moves at an even pace, as in the source list: one row, or one card, per step, each step given the
    // time to glide, so fast scrolling never jumps or catches up in a rush.
    val lastStep = remember { longArrayOf(0L, 0L) }
    Box(
        Modifier.fillMaxSize().onFocusChanged { hasFocus = it.hasFocus }.onPreviewKeyEvent { e ->
            val k = e.nativeKeyEvent
            if (k.action != android.view.KeyEvent.ACTION_DOWN || k.repeatCount == 0) return@onPreviewKeyEvent false
            val (slot, gap) = when (k.keyCode) {
                android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> 0 to ROW_STEP_MS
                android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> 1 to CARD_STEP_MS
                else -> return@onPreviewKeyEvent false
            }
            val now = k.eventTime
            if (now - lastStep[slot] < gap) true else { lastStep[slot] = now; false }
        },
    ) {
        if (current != null) {
            // Fading by a cover of the page colour looks the same as lowering the alpha,
            // but needs no offscreen layer for the whole screen.
            // Kept built while the rows are on screen, only not drawn: built again on the way back up, its picture
            // was decoded anew and the step up to the hero caught.
            run {
                HeroBackdrop(
                    current, Modifier.drawWithContent { if (backdropShown) drawContent() },
                    // The next title's picture is read and shaded ahead, so moving on to it does not wait for it.
                    next = hero.getOrNull((heroIndex + 1) % hero.size)?.takeIf { hero.size > 1 },
                    trailer = heroTrailer.takeIf { backdropAlpha >= 1f },
                    onTrailerEnd = { ended ->
                        heroTrailer = null
                        if (ended && hero.size > 1) heroIndex = (heroIndex + 1) % hero.size
                    },
                )
                val page = LocalMoriviaSurfaces.current.background
                Box(Modifier.matchParentSize().drawBehind { if (backdropShown && backdropAlpha < 1f) drawRect(page.copy(alpha = 1f - backdropAlpha)) })
            }
        }
        CompositionLocalProvider(LocalBringIntoViewSpec provides listSpec) {
        LazyColumn(
            state = listState,
            // Just after a trailer closes, the page as a whole is asked for focus, which would send it to the top
            // first (the page jumping up, then down). That one ask is turned away; the card that had focus keeps it.
            modifier = Modifier.fillMaxSize()
                .focusProperties { onEnter = { if (TrailerReturn.holding()) cancelFocusChange() } }
                .focusGroup(),
            // Room under the last row, so every row (the last ones too, and on a short page such as Movies) can come
            // to the same height on screen: moving from row to row is then one even step, never a hop up or down.
            contentPadding = PaddingValues(
                top = if (hero.isEmpty() && !heroComing) noHeroTop else 0.dp,
                bottom = with(androidx.compose.ui.platform.LocalDensity.current) { (androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height * ROW_ROOM).toDp() },
            ),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            if (current == null && heroComing) {
                item(HERO_KEY) { Spacer(Modifier.fillMaxWidth().height(392.dp)) }
            }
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
                            if (focused) AppGraph.readTitleAhead(current)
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
        // When a page opens over Home its own title comes in where the hero's is; the hero's words step aside at once,
        // so the name never shows twice while the two cross.
        val covered = com.morivia.tv.design.LocalCovered.current
        val wordsShown by androidx.compose.animation.core.animateFloatAsState(
            if (covered) 0f else 1f,
            if (covered) tween(COVER_WORDS_OUT_MS) else tween(COVER_WORDS_IN_MS, delayMillis = COVER_WORDS_IN_DELAY_MS),
            label = "heroWords",
        )
        // Both titles rest on the same bottom line while they cross, so a shorter one never jumps down afterwards.
        AnimatedContent(
            targetState = item,
            contentAlignment = Alignment.BottomStart,
            transitionSpec = { (EnterTransition.None togetherWith ExitTransition.None).using(SizeTransform(clip = false)) },
            // Facts arriving for the title on show fill in where they are; only another title fades.
            contentKey = { it.id },
            label = "heroText",
        ) { shown ->
            // Faded while drawing (no offscreen layer): the Streamer's GPU cannot afford one per frame.
            val alpha by transition.animateFloat(
                transitionSpec = { if (targetState == EnterExitState.Visible) tween(com.morivia.tv.design.RAIL_MS, delayMillis = 140, easing = androidx.compose.animation.core.FastOutSlowInEasing) else tween(140) },
                label = "heroTextAlpha",
            ) { if (it == EnterExitState.Visible) 1f else 0f }
            Box(Modifier.graphicsLayer { this.alpha = alpha * wordsShown; compositingStrategy = CompositingStrategy.ModulateAlpha }) {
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
            val labels = listOf(
                stringResource(R.string.home_go_to_movie),
                stringResource(R.string.home_go_to_series),
                stringResource(R.string.home_go_to_title),
            )
            val goTo = when (labelType) {
                "movie" -> labels[0]
                "series" -> labels[1]
                else -> labels[2]
            }
            // As wide as its longest words, so Sources and Next never move when a movie gives way to a series.
            val measurer = androidx.compose.ui.text.rememberTextMeasurer()
            val goToWidth = with(density) {
                labels.maxOf { measurer.measure(it, MoriviaText.Button, maxLines = 1).size.width }.toDp() + GO_TO_PADDING
            }
            // Home goes away first and the title page comes in whole, as from a card: never seen through each other.
            CapsuleButton(
                goTo,
                onClick = { com.morivia.tv.design.ScreenLeave.run(through = true) { openTitle(item) } },
                primary = true,
                modifier = Modifier.focusRequester(requester).widthIn(min = goToWidth),
            )
            // Sources opens the title's source list, for the episode its page's Play would start.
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
            // While Sources has focus its list is looked for ahead, so pressing it shows what came in at once.
            val sourcesAhead = Modifier.onFocusChanged { state ->
                if (state.isFocused) HeroFacts.of(item)?.let { meta -> AppGraph.streams.preload(meta, heroTarget(meta)) }
            }
            IconCapsule(MoriviaIcons.Sources, stringResource(R.string.player_sources), modifier = Modifier.focusRequester(sourcesFocus).then(sourcesAhead), onClick = {
                sourcesOpened = true
                sourcesScope.launch {
                    val meta = HeroFacts.of(item) ?: AppGraph.detail.full(item)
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
    val facts = HeroFacts.of(item)
    val description = item.description?.takeIf { it.isNotBlank() } ?: facts?.description?.takeIf { it.isNotBlank() }
    val genres = item.genres.ifEmpty { facts?.genres.orEmpty() }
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
            if (genres.isNotEmpty()) add(genres.take(2).joinToString(", "))
            (item.releaseInfo ?: facts?.releaseInfo)?.takeIf { it.isNotBlank() }?.let(::add)
            facts?.runtime?.takeIf { it.isNotBlank() }?.let(::add)
            facts?.ageRating?.takeIf { it.isNotBlank() }?.let(::add)
            if (item.type == "series") facts?.status?.takeIf { it.isNotBlank() }?.let(::add)
            // The sites' row below already says IMDb's; two numbers for it would disagree.
            if (ratings.none { it.id == "imdb" }) (item.imdbRating ?: facts?.imdbRating)?.takeIf { it.isNotBlank() }?.let { add("★ $it") }
        }
        BasicText(joinFacts(parts), style = MoriviaText.Body.copy(color = Color.White.copy(alpha = 0.82f)))
        HeroRatingsLine(ratings)
        if (description != null) {
            Spacer(Modifier.height(10.dp))
            BasicText(
                description,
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
                    onClick = { com.morivia.tv.design.ScreenLeave.run(cross = true) { AppGraph.seeAll = row } },
                )
            }
        }
    }
}

/**
 * Coming into a row from above or below lands on its first title, always. A row left scrolled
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
    // Leaving the row up or down glides it back to its start at the same time as the page moves, so coming back to
    // it lands on its first card in one move, without waiting for the row to scroll back first.
    val leaving = remember { booleanArrayOf(false) }
    // Cards passed to the left go out of sight at the page's edge, never in the gap toward the side menu (a little
    // room is kept so a focused first card, a bit larger, is never cut).
    drawWithContent {
        clipRect(left = ROW_EDGE.toPx(), right = size.width + ROW_EDGE.toPx()) { this@drawWithContent.drawContent() }
    }.onPreviewKeyEvent { e ->
        val k = e.nativeKeyEvent
        if (k.action == android.view.KeyEvent.ACTION_DOWN) {
            leaving[0] = k.keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP || k.keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN
        }
        false
    }.onFocusChanged {
        val was = inRow
        inRow = it.hasFocus
        if (was && !it.hasFocus && leaving[0]) {
            leaving[0] = false
            if (state.firstVisibleItemIndex != 0 || state.firstVisibleItemScrollOffset != 0) scope.launch {
                // The whole way back is one even glide, however far along the row was: never a jump.
                val seen = state.layoutInfo.visibleItemsInfo
                val step = seen.firstOrNull()?.let { it.size + state.layoutInfo.mainAxisItemSpacing } ?: 0
                val distance = state.firstVisibleItemIndex * step + state.firstVisibleItemScrollOffset
                if (step > 0 && distance > 0) {
                    state.animateScrollBy(-distance.toFloat(), androidx.compose.animation.core.tween(ROW_RETURN_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                }
                if (state.firstVisibleItemIndex != 0 || state.firstVisibleItemScrollOffset != 0) state.scrollToItem(0)
            }
        }
    }.focusProperties {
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

/** True while the app fades into Main: what Home shows then stays as it was built, so nothing is rebuilt mid-fade. */
private fun enteringHome(): Boolean =
    com.morivia.tv.design.RootFade.fading && com.morivia.tv.design.RootFade.screen == com.morivia.tv.Screen.Main

/** The full facts of the featured titles, read once per title while the app runs. */
/**
 * A trailer plays in a window of its own, so the page loses focus while it plays and, when it ends, the focus could
 * land on another row. The card that had focus when the trailer started gets it back.
 */
@Composable
internal fun BackFromTrailer(current: () -> String, restore: (String) -> Unit) {
    val on = AppGraph.trailer != null
    val kept = remember { arrayOfNulls<String>(1) }
    LaunchedEffect(on) {
        if (on) { kept[0] = current(); return@LaunchedEffect }
        val key = kept[0] ?: return@LaunchedEffect
        kept[0] = null
        TrailerReturn.closed()
        // After the frames in which the window hands focus back, so nothing chosen on the way overrides it.
        repeat(TRAILER_BACK_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
        restore(key)
        holdFocus(key, current, restore)
    }
}

/**
 * Coming back (from a title, a trailer, a menu) focus must land on the card it left. Should the window hand it to
 * another card on the way, it is asked for again until the card has it.
 */
internal suspend fun holdFocus(key: String, current: () -> String, restore: (String) -> Unit) {
    val since = android.os.SystemClock.uptimeMillis()
    repeat(HOLD_FOCUS_TRIES) {
        repeat(HOLD_FOCUS_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
        // The viewer has moved on: their key wins.
        if (current() == key || AppGraph.lastKeyAt > since) return
        // A different value first, so the card sees a new request.
        restore(HOLD_FOCUS_RESET)
        androidx.compose.runtime.withFrameNanos { }
        restore(key)
    }
}

private const val HOLD_FOCUS_TRIES = 6
private const val HOLD_FOCUS_FRAMES = 4
private const val HOLD_FOCUS_RESET = "\u0000"

private const val TRAILER_BACK_FRAMES = 3

/** The hero's Go to button: its sides around the words, as in CapsuleButton. */
private val GO_TO_PADDING = 56.dp

/** The moments just after a trailer closes, while the page keeps the focus where it was. */
/**
 * Just back from a trailer the page stands still: on the way back to the item that had focus, the window may hand it
 * to another item for a moment, and the page must not glide to that one and back. Otherwise [spec] decides.
 */
@OptIn(ExperimentalFoundationApi::class)
internal class StillAfterTrailer(private val spec: BringIntoViewSpec) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        if (TrailerReturn.holding()) 0f else spec.calculateScrollDistance(offset, size, containerSize)
}

internal object TrailerReturn {
    private var at = 0L

    fun closed() { at = android.os.SystemClock.uptimeMillis() }

    /** True until a key is pressed or a second has passed since the trailer closed. */
    fun holding(): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        return at > 0 && now - at < HOLD_MS && AppGraph.lastKeyAt <= at
    }

    private const val HOLD_MS = 1_000L
}

/** How long the page rests before the next featured title's facts are read, so swipes come first. */
private const val HERO_FACTS_NEXT_DELAY_MS = 2500L

internal object HeroFacts {
    private val facts = androidx.compose.runtime.mutableStateMapOf<String, com.morivia.tv.data.MetaDetail>()
    fun of(item: MetaPreview): com.morivia.tv.data.MetaDetail? = facts[item.type + "/" + item.id]
    fun known(item: MetaPreview): Boolean = facts.containsKey(item.type + "/" + item.id)
    suspend fun read(item: MetaPreview) {
        val meta = AppGraph.detail.full(item)
        facts[item.type + "/" + item.id] = meta
    }
}
