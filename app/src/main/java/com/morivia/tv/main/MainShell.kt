package com.morivia.tv.main

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.text.style.TextOverflow
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.lerp
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.geometry.isSpecified
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.morivia.tv.design.startToEnd
import com.morivia.tv.design.pageFade
import com.morivia.tv.design.railMotion
import com.morivia.tv.design.rememberPageFade
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.LocalMoriviaTheme
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaIcons
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.MoriviaDialog
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.profiles.ProfileAvatar

enum class MainTab(val labelRes: Int, val icon: ImageVector) {
    HOME(R.string.tab_home, com.morivia.tv.design.MenuIcons.Home),
    SEARCH(R.string.tab_search, com.morivia.tv.design.MenuIcons.Search),
    DISCOVER(R.string.tab_discover, com.morivia.tv.design.MenuIcons.Discover),
    MOVIES(R.string.tab_movies, com.morivia.tv.design.MenuIcons.Movies),
    SERIES(R.string.tab_series, com.morivia.tv.design.MenuIcons.Series),
    LIVE(R.string.tab_live, com.morivia.tv.design.MenuIcons.Live),
    LIBRARY(R.string.tab_library, com.morivia.tv.design.MenuIcons.Library),
    SETTINGS(R.string.tab_settings, com.morivia.tv.design.MenuIcons.Settings),
}

private val RailWidth = 72.dp
/** One size for the side menu's icons in every state: closed or open, with or without names. */
private val RailIconSize = 22.dp
private val RailOpenWidth = 196.dp
/** The closed rail is a little wider when it names its icons, so the names fit under them. */
private val RailLabelledWidth = 92.dp

private fun closedRailWidth() = if (AppGraph.settings.railLabels) RailLabelledWidth else RailWidth

/** The main app: a fixed icon rail on the left that unfolds with names when it has focus. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun MainShell() {
    val activity = LocalActivity.current
    // Kept in the app state, so coming back from the profile editor returns to the same tab.
    // With Live TV switched off its tab is gone, and Home shows in its place.
    val tab = (MainTab.entries.firstOrNull { it.name == AppGraph.mainTab } ?: MainTab.HOME).let { if (it == MainTab.LIVE && !AppGraph.settings.liveTv) MainTab.HOME else it }
    // Moving around the app is a moment to look for scores given on other devices.
    // Moving around the app is a moment to look for library changes made on other devices.
    LaunchedEffect(tab, AppGraph.detail.item?.id) {
        AppGraph.sync.nudgeLibrary()
        AppGraph.refreshRatings()
    }
    var railOpen by remember { mutableStateOf(false) }
    // How the menu is drawn: open or folded. Focus leaving the menu costs the page a heavy frame (it draws its
    // focus again); the menu starts folding just after it, and while a new tab is still drawn unseen it stays
    // open and still, so no step of the fold is lost.
    var railUnfolded by remember { mutableStateOf(false) }
    LaunchedEffect(railOpen) {
        if (!railOpen) {
            repeat(2) { androidx.compose.runtime.withFrameNanos { } }
            androidx.compose.runtime.snapshotFlow { com.morivia.tv.design.ScreenLeave.warming }.first { !it }
        }
        railUnfolded = railOpen
    }
    val tabRequesters = remember { MainTab.entries.associateWith { FocusRequester() } }
    val tabEntries = remember { MainTab.entries.associateWith { FocusRequester() } }

    // Back inside a page other than Home opens the side menu on that page, so the menu shows where you are.
    // Back in the menu then goes to Home, and Back on Home asks before the app closes.
    var askExit by remember { mutableStateOf(false) }
    BackHandler {
        when {
            tab == MainTab.HOME -> askExit = true
            !railOpen -> runCatching { tabRequesters.getValue(tab).requestFocus() }
            else -> com.morivia.tv.design.ScreenLeave.run(through = true, page = true) {
                AppGraph.mainTab = MainTab.HOME.name
                runCatching { tabRequesters.getValue(MainTab.HOME).requestFocus() }
            }
        }
    }
    if (askExit) ExitDialog(onExit = { leaveApp(activity) }, onDismiss = { askExit = false })

    // Back from a title page returns to the card that opened it. When the title page goes, focus can fall to the
    // side menu for a moment; it is sent back into the page that is shown, where it was.
    val titleOpen = AppGraph.detail.item != null || AppGraph.trail.entity != null
    val hadTitle = remember { booleanArrayOf(false) }
    LaunchedEffect(titleOpen) {
        val back = hadTitle[0] && !titleOpen
        hadTitle[0] = titleOpen
        if (!back || AppGraph.seeAll != null || AppGraph.continueAll) return@LaunchedEffect
        // The screen around gives focus back a few frames after the title page goes, and may give it to the menu,
        // so for those first frames the menu sends it on into the page.
        repeat(10) { androidx.compose.runtime.withFrameNanos { } }
        if (railOpen) runCatching { tabEntries.getValue(tab).requestFocus() }
    }

    // Every page keeps its scroll position and focus while another page is shown.
    val pages = rememberSaveableStateHolder()
    val seeAll = AppGraph.seeAll
    val continueAll = AppGraph.continueAll && seeAll == null
    val entity = AppGraph.trail.entity

    // A trailer plays over the page; when it closes, focus goes back to where it was on the page.
    val pageRequester = remember { FocusRequester() }
    var trailerShown by remember { mutableStateOf(false) }
    LaunchedEffect(AppGraph.trailer == null) {
        if (AppGraph.trailer != null) {
            trailerShown = true
        } else if (trailerShown) {
            trailerShown = false
            kotlinx.coroutines.delay(60)
            runCatching { pageRequester.requestFocus() }
        }
    }

    // A touch (an air mouse, say) can leave nothing focused; the next direction key then brings focus back.
    var pageFocused by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        FocusRescue.action = { !pageFocused && AppGraph.trailer == null && runCatching { pageRequester.requestFocus() }.isSuccess }
        onDispose { FocusRescue.action = null }
    }

    // Each screen stays built under the one that covers it (a title over Home, its sources over the title), so a new
    // screen fades in over the one it leaves, and Back finds the page under it already there, as it was.
    val page = when {
        AppGraph.detail.item != null -> "detail/${AppGraph.trail.visit}"
        entity != null -> "entity/${AppGraph.trail.visit}"
        else -> null
    }
    val playing = AppGraph.playing != null
    val sourcesOn = AppGraph.streams.request != null
    // Back from a source list that was opened over a tab (a watch party's "Watch" in Settings): once the list has
    // gone, focus must be in the page again. If nothing there took it, the tab's own entry gets it, so the remote
    // never ends up moving nothing.
    val hadSources = remember { booleanArrayOf(false) }
    LaunchedEffect(sourcesOn, playing, page) {
        val back = hadSources[0] && !sourcesOn
        hadSources[0] = sourcesOn
        if (!back || playing || page != null) return@LaunchedEffect
        repeat(8) { androidx.compose.runtime.withFrameNanos { } }
        if (pageFocused) return@LaunchedEffect
        if (runCatching { pageRequester.requestFocus() }.isFailure || !run { androidx.compose.runtime.withFrameNanos { }; pageFocused }) {
            runCatching { tabEntries.getValue(tab).requestFocus() }
        }
    }
    // A change from the side menu: the picture of the page left fades away first, then the new page comes in.
    // A change of tab from the menu fades the picture of the page left straight into the new page (see ScreenLeave),
    // so the page itself then needs no fade of its own.
    val pageFadeState = rememberPageFade(
        seeAll?.key ?: if (continueAll) "continue_all" else tab.name,
        enabled = !com.morivia.tv.design.ScreenLeave.inPage && !com.morivia.tv.design.ScreenLeave.crossing,
        through = com.morivia.tv.design.ScreenLeave.running,
    )
    // The whole screen, recorded as it draws: leaving it, a picture of it fades over the next one.
    val picture = androidx.compose.ui.graphics.rememberGraphicsLayer()
    // The page beside the menu alone: changing tab, its picture fades under the menu, which goes on moving as itself.
    val pagePicture = androidx.compose.ui.graphics.rememberGraphicsLayer()
    val leaveScope = androidx.compose.runtime.rememberCoroutineScope()
    DisposableEffect(picture) {
        com.morivia.tv.design.ScreenLeave.layer = picture
        com.morivia.tv.design.ScreenLeave.pageLayer = pagePicture
        com.morivia.tv.design.ScreenLeave.scope = leaveScope
        onDispose {
            // Only its own: a shell going away after the next one came (another profile) leaves the new one's be (388).
            if (com.morivia.tv.design.ScreenLeave.layer === picture) {
                com.morivia.tv.design.ScreenLeave.layer = null
                com.morivia.tv.design.ScreenLeave.pageLayer = null
                com.morivia.tv.design.ScreenLeave.scope = null
            }
        }
    }

    Box(Modifier.fillMaxSize().background(LocalMoriviaSurfaces.current.background)) {
      Box(
          Modifier.fillMaxSize()
              .drawWithContent {
                  picture.record { this@drawWithContent.drawContent() }
                  drawLayer(picture)
              }
              .focusRequester(pageRequester).focusRestorer().onFocusChanged { pageFocused = it.hasFocus }.focusGroup(),
      ) {
        if ((AppGraph.experience.mode == null || AppGraph.experience.askOnce) && !playing) {
            // A profile's first-time pages (385): its numbers (with an account), then Essential or Advanced, then
            // the Home layout (395).
            com.morivia.tv.design.SteadyCrossfade(AppGraph.showsNumbers) { numbers ->
                if (numbers) ProfileNumbers() else ExperienceSetup()
            }
        } else {
            // The player's video shows through the window, so nothing may be drawn under it, not even for a moment.
            com.morivia.tv.design.CoverLayer(covered = page != null || sourcesOn || playing, fadeIn = false, hideAtOnce = playing) {
                // One focus group: Up and Down stay in the page; only Left from the first column reaches the rail.
                Box(Modifier.fillMaxSize().padding(start = if (AppGraph.settings.sidebarNames) RailOpenWidth else closedRailWidth())
                    // Wholly under the cover it is not drawn at all, so the picture of the page left fades over black only.
                    .graphicsLayer { alpha = if (pageFadeState.value <= 0f && !com.morivia.tv.design.ScreenLeave.warming) 0f else 1f }
                    .drawWithContent {
                        pagePicture.record { this@drawWithContent.drawContent() }
                        drawLayer(pagePicture)
                    }
                    .focusGroup()) {
                    // A tab once opened stays built, hidden, so coming back to it costs nothing and starts no hitch.
                    // Live TV is the exception: its pictures play, so it is built only while it is shown.
                    val kept = remember { mutableStateListOf<MainTab>() }
                    if (seeAll == null && !continueAll && tab != MainTab.LIVE && tab !in kept) kept += tab
                    val shownTabs = kept + listOfNotNull(tab.takeIf { it == MainTab.LIVE && seeAll == null && !continueAll })
                    for (each in shownTabs) {
                        androidx.compose.runtime.key(each) {
                            com.morivia.tv.design.CoverLayer(covered = seeAll != null || continueAll || each != tab, fadeIn = false, hideAtOnce = true, entry = tabEntries.getValue(each)) {
                                pages.SaveableStateProvider(each.name) {
                                    when (each) {
                                        MainTab.HOME -> HomeScreen()
                                        MainTab.SEARCH -> SearchScreen()
                                        MainTab.DISCOVER -> DiscoverScreen()
                                        MainTab.MOVIES -> BrowseScreen("movie", stringResource(each.labelRes))
                                        MainTab.SERIES -> BrowseScreen("series", stringResource(each.labelRes))
                                        MainTab.LIVE -> LiveScreen()
                                        MainTab.LIBRARY -> LibraryScreen()
                                        MainTab.SETTINGS -> SettingsScreen()
                                    }
                                }
                            }
                        }
                    }
                    if (seeAll != null) {
                        pages.SaveableStateProvider("see_all/${seeAll.key}") { SeeAllScreen(seeAll) }
                    } else if (continueAll) {
                        pages.SaveableStateProvider("continue_all") { ContinueAllScreen() }
                    }
                }
                // The page comes in from under a cover of the page colour that fades away: the page itself is drawn
                // as always, never with an alpha of its own, which costs the Streamer far less than fading the page.
                val pageColor = com.morivia.tv.design.LocalMoriviaSurfaces.current.background
                Box(
                    Modifier.fillMaxSize()
                        .padding(start = if (AppGraph.settings.sidebarNames) RailOpenWidth else closedRailWidth())
                        .graphicsLayer { }
                        .drawBehind { val cover = 1f - pageFadeState.value; if (cover > 0f) drawRect(pageColor, alpha = cover) },
                )
                // Changing tab: the picture of the page left fades here, under the menu and its veil.
                com.morivia.tv.design.ScreenLeaveOverlay(
                    page = true,
                    backdrop = pageColor,
                    modifier = Modifier.padding(start = if (AppGraph.settings.sidebarNames) RailOpenWidth else closedRailWidth()),
                )
                // With the rail open the page fades out behind it, so the names read cleanly.
                // Drawn at the veil's own strength, never through a layer of its own: the same look and timing as a fade,
                // without the Streamer painting a 440 dp wide picture of it on every frame of the fold.
                val veil = animateFloatAsState(if (railUnfolded) 1f else 0f, railMotion(), label = "railVeil")
                val veilBrush = startToEnd(0f to Color.Black.copy(alpha = 0.97f), 0.45f to Color.Black.copy(alpha = 0.92f), 1f to Color.Transparent)
                Box(
                    Modifier.fillMaxHeight().width(440.dp).drawBehind {
                        val a = veil.value
                        if (a > 0f) drawRect(veilBrush, alpha = a)
                    },
                )
                Rail(
                    current = tab,
                    open = railOpen,
                    unfolded = railUnfolded,
                    requesters = tabRequesters,
                    onOpenChange = { railOpen = it },
                    onSelect = {
                        if (it.name != AppGraph.mainTab || AppGraph.seeAll != null || AppGraph.continueAll) {
                            com.morivia.tv.design.ScreenLeave.run(
                                through = true,
                                page = true,
                            ) {
                                AppGraph.seeAll = null
                                AppGraph.continueAll = false
                                AppGraph.mainTab = it.name
                            }
                        }
                    },
                )
            }
            if (page != null) {
                com.morivia.tv.design.CoverLayer(covered = sourcesOn || playing, key = page, hideAtOnce = playing) {
                    // A title's page covers the whole screen; the page under it keeps its place for when Back returns.
                    pages.SaveableStateProvider("visit/${AppGraph.trail.visit}") {
                        if (AppGraph.detail.item != null) DetailScreen() else entity?.let { EntityScreen(it) }
                    }
                }
            }
            if (sourcesOn) {
                com.morivia.tv.design.CoverLayer(covered = playing, key = "streams", hideAtOnce = playing) { StreamsScreen() }
            }
            if (playing) PlayerScreen()
        }
      }
        // A cross draws the picture whole on the page colour, so the screen under it never shows through its gaps.
        com.morivia.tv.design.ScreenLeaveOverlay(backdrop = if (com.morivia.tv.design.ScreenLeave.crossing || com.morivia.tv.design.crossingSteadily) com.morivia.tv.design.LocalMoriviaSurfaces.current.background else null)
        // In the player the bottom holds the controls, so messages show at the top there.
        // A trailer plays over whatever page opened it; Back returns to that page as it was.
        // It opens in a window of its own, above the app's fades: a video drawn under them can stay black.
        AppGraph.trailer?.let { id ->
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { AppGraph.trailer = null },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
            ) {
                val window = (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
                androidx.compose.runtime.SideEffect {
                    window?.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                    window?.setDimAmount(0f)
                    window?.setWindowAnimations(0)
                }
                androidx.compose.runtime.key(id) { TrailerScreen(id) }
            }
        }
        Notice(Modifier.align(if (playing) Alignment.TopCenter else Alignment.BottomCenter).padding(top = if (playing) 36.dp else 0.dp))
    }
}

/** The room above the profile picture. */
private val RailGap = 36.dp

/** Below the profile: the label slot and the icon insets make up the rest of the 40 dp seen above the picture. */
private val RailGapLabelled = 27.dp
private val RailGapPlain = 25.dp

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Rail(
    current: MainTab,
    open: Boolean,
    unfolded: Boolean,
    requesters: Map<MainTab, FocusRequester>,
    onOpenChange: (Boolean) -> Unit,
    onSelect: (MainTab) -> Unit,
) {
    val pinned = AppGraph.settings.sidebarNames
    val named = unfolded || pinned
    // The profile picture keeps its own timing exactly as it was (locked): it follows focus, not the menu.
    val avatarNamed = open || pinned
    // Read only while laying out (never while composing), so unfolding redraws and re-lays the rail without
    // composing it again on every frame.
    val width = animateDpAsState(if (named) RailOpenWidth else closedRailWidth(), railMotion(), label = "railWidth")
    // The closed rail's shade fades as the page's dark veil comes in, instead of switching off at once.
    val shade by animateFloatAsState(if (unfolded) 0f else 1f, railMotion(), label = "railShade")
    val railShade = startToEnd(0f to Color.Black.copy(alpha = 0.35f), 1f to Color.Transparent)
    val profile = AppGraph.profiles.active
    // Entering the rail always lands on the tab that is open.
    LaunchedEffect(open) { if (open) runCatching { requesters.getValue(current).requestFocus() } }
    val railMove = remember { longArrayOf(0L) }
    Column(
        Modifier
            .fillMaxHeight()
            .layout { measurable, constraints ->
                val w = width.value.roundToPx()
                val placeable = measurable.measure(constraints.copy(minWidth = w, maxWidth = w))
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }
            .drawBehind { drawRect(railShade, alpha = shade) }
            .onFocusChanged { onOpenChange(it.hasFocus) }
            // A held or very quick Up or Down moves on at an even pace the highlight can follow, never ahead of it.
            .onPreviewKeyEvent { e ->
                val k = e.nativeKeyEvent
                if (k.action != android.view.KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                if (k.keyCode != android.view.KeyEvent.KEYCODE_DPAD_DOWN && k.keyCode != android.view.KeyEvent.KEYCODE_DPAD_UP) return@onPreviewKeyEvent false
                val now = k.eventTime
                if (now - railMove[0] < RAIL_STEP_MS) true else { railMove[0] = now; false }
            }
            // The rail opens with Left only; Up or Down at the top or bottom of a page does nothing.
            .focusProperties {
                onEnter = {
                    if (requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down) cancelFocusChange()
                }
            }
            .focusGroup()
            // The icons sit as far from the screen's edge as from the page beside them: only their place moves,
            // every motion of the rail stays as it is.
            .offset(x = RailShift)
            // Exactly as much room above the profile picture as between it and Home: the same gap twice, open or
            // closed, with Live TV on or off (the icons follow the picture instead of being centred on the screen).
            .padding(start = 12.dp, end = 12.dp, top = RailGap, bottom = 20.dp),
    ) {
        if (profile != null) {
            // Closed, the picture sits on the same centre line as the icons below it; open, it lines up with them on the left.
            val closedWidth = closedRailWidth() - 24.dp
            val start = animateDpAsState(if (avatarNamed) 2.dp else (closedWidth - 44.dp) / 2, railMotion(), label = "avatarStart")
            // The picture can be chosen: OK opens "Who's watching" to change profile. Focused, it lights up the way the
            // tabs below it do (a white pill behind it), with no ring of its own.
            val avatarInteraction = remember { MutableInteractionSource() }
            val avatarFocused by avatarInteraction.collectIsFocusedAsState()
            val avatarLight by animateFloatAsState(if (avatarFocused) 1f else 0f, railMotion(), label = "avatarLight")
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .drawBehind { drawRect(Color.White, alpha = avatarLight) }
                    .clickable(interactionSource = avatarInteraction, indication = null) {
                        // Back on Who's watching comes back here, into the app, as from Settings > Switch profile (378).
                        AppGraph.whoFromSettings = true
                        AppGraph.screen = com.morivia.tv.Screen.WhoIsWatching
                    }
                    // Moved while drawing only: the picture slides without the row being laid out again.
                    .offset { androidx.compose.ui.unit.IntOffset(start.value.roundToPx(), 0) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                    ProfileAvatar(profile.theme, profile.initial, 40.dp, profile.avatar, profile.shownLink)
                }
                AnimatedVisibility(avatarNamed, enter = fadeIn(railMotion()), exit = fadeOut(railMotion())) {
                    BasicText(
                        com.morivia.tv.design.ownDirection(profile.name),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 12.dp),
                        style = MoriviaText.RowTitle.copy(color = lerp(Color.White, MoriviaColors.InkDark, avatarLight)),
                    )
                }
            }
            // Closed with names under the icons, the profile's name sits under its picture the same way. The space
            // stays when the rail opens (the name then shows beside the picture), so nothing below moves.
            if (AppGraph.settings.railLabels) {
                val shown by animateFloatAsState(if (avatarNamed) 0f else 1f, railMotion(), label = "avatarName")
                BasicText(
                    com.morivia.tv.design.ownDirection(profile.name),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 10.5.sp, stepSize = 0.5.sp),
                    modifier = Modifier.width(closedWidth).height(16.dp).graphicsLayer { alpha = shown },
                    style = MoriviaText.Small.copy(color = Color.White, textAlign = TextAlign.Center),
                )
            }
        }
        // Measured to what can be seen: from the name under the picture (or the picture itself) to the Home icon
        // is the same 40 dp as from the top of the screen to the picture.
        Spacer(Modifier.height(if (AppGraph.settings.railLabels) RailGapLabelled else RailGapPlain))
        val labelled = AppGraph.settings.railLabels
        val shownTabs = MainTab.entries.filter { it != MainTab.LIVE || AppGraph.settings.liveTv }
        // One light for the whole menu: it slides from item to item, so moving never shows two half-lit items.
        var lit by remember { mutableStateOf<MainTab?>(null) }
        // Up from the first item to the profile picture: the light fades where it was instead of sliding to the
        // open page. (In the menu with no item in focus means the picture has it.)
        val lastLit = remember { arrayOfNulls<MainTab>(1) }
        if (lit != null) lastLit[0] = lit else if (!open) lastLit[0] = null
        val litIndex = shownTabs.indexOf(lit ?: lastLit[0]?.takeIf { open } ?: current).coerceAtLeast(0)
        val step = (if (labelled) 46.dp else 44.dp) + (if (labelled) 2.dp else 6.dp)
        val pillY = animateFloatAsState(litIndex.toFloat(), railMotion(), label = "railPill")
        val pillOn = animateFloatAsState(if (lit != null || (unfolded && !open)) 1f else 0f, railMotion(), label = "railPillOn")
        val pillOpen = animateFloatAsState(if (named) 1f else 0f, railMotion(), label = "railPillOpen")
        Column(
            Modifier.drawBehind {
                val on = pillOn.value
                if (on <= 0f) return@drawBehind
                val h = (if (labelled) 46.dp else 44.dp).toPx()
                val radius = if (labelled) lerp(16.dp, 24.dp, pillOpen.value).toPx() else 22.dp.toPx()
                drawRoundRect(
                    Color.White,
                    topLeft = androidx.compose.ui.geometry.Offset(0f, pillY.value * step.toPx()),
                    size = androidx.compose.ui.geometry.Size(size.width, h),
                    alpha = on,
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius),
                )
            },
            verticalArrangement = Arrangement.spacedBy(if (labelled) 2.dp else 6.dp),
        ) {
            shownTabs.forEach { t ->
                RailItem(
                    tab = t,
                    selected = t == current,
                    open = named,
                    labelled = labelled,
                    modifier = Modifier.focusRequester(requesters.getValue(t)),
                    onFocus = { has -> if (has) lit = t else if (lit == t) lit = null },
                    onClick = { onSelect(t) },
                )
            }
        }
        Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun RailItem(tab: MainTab, selected: Boolean, open: Boolean, labelled: Boolean, modifier: Modifier, onFocus: (Boolean) -> Unit, onClick: () -> Unit) {
    val theme = LocalMoriviaTheme.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    LaunchedEffect(focused) { onFocus(focused) }
    // Focus lights up softly, and the names come and go with the rail instead of jumping in.
    // Read only while drawing: the dark look is laid over the idle one at the light's strength, so the light
    // coming and going never composes the item again on any frame.
    val light = animateFloatAsState(if (focused) 1f else 0f, railMotion(), label = "railLight")
    val lit = Modifier.graphicsLayer { alpha = light.value }
    // How far the rail has unfolded. It is read only while drawing (never while composing), so the rail opening
    // and closing costs no new composition of its items on any frame: only the light of the one in focus composes.
    val openness = animateFloatAsState(if (open) 1f else 0f, railMotion(), label = "railOpenness")
    val idleTint = if (selected) theme.accent else MoriviaColors.TextSecondary
    val idleText = if (selected) Color.White else MoriviaColors.TextSecondary
    // The same height open and closed, so nothing moves up or down as the rail unfolds. Nine pages with names
    // under their icons fit a 540 dp high screen with this height.
    val height = if (labelled) 46.dp else 44.dp
    // With names under the icons, the closed look (name under the icon) and the open look (name beside it)
    // cross-fade as the rail unfolds.
    val closedLook = { if (labelled) 1f - openness.value else 0f }
    // Where the icon sits closed (above its name) and open (beside it), measured once from their places.
    var boxAt by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Unspecified) }
    var closedAt by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Unspecified) }
    var openAt by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Unspecified) }
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            // A name wider than the rail so far is cut at the item's edge while the rail unfolds.
            .clipToBounds()
            // The light itself is the menu's one pill, which slides behind the items (see Rail).
            .onPlaced { boxAt = it.positionInRoot() }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
    ) {
        if (labelled) {
            // Closed: the name small under the icon, shrunk to fit so no language is cut off. It keeps the closed
            // width while the rail folds, so the names are not measured again on every frame of the fold.
            Column(
                Modifier.fillMaxHeight().width(RailLabelledWidth - 24.dp).padding(horizontal = 4.dp).graphicsLayer { alpha = closedLook() },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                // The icon itself is drawn once (below) and glides between its closed and open places.
                Spacer(Modifier.size(RailIconSize).onPlaced { closedAt = it.positionInRoot() })
                Spacer(Modifier.height(3.dp))
                Box {
                    for (dark in listOf(false, true)) {
                        BasicText(
                            stringResource(tab.labelRes),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 10.5.sp, stepSize = 0.5.sp),
                            modifier = if (dark) lit else Modifier,
                            style = MoriviaText.Small.copy(color = if (dark) MoriviaColors.InkDark else idleText, textAlign = TextAlign.Center),
                        )
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxSize().padding(horizontal = 12.dp).graphicsLayer { alpha = 1f - closedLook() },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (labelled) {
                Spacer(Modifier.size(RailIconSize).onPlaced { openAt = it.positionInRoot() })
            } else {
                Box {
                    Image(tab.icon, contentDescription = stringResource(tab.labelRes), modifier = Modifier.size(RailIconSize), colorFilter = ColorFilter.tint(idleTint))
                    Image(tab.icon, contentDescription = null, modifier = lit.size(RailIconSize), colorFilter = ColorFilter.tint(MoriviaColors.InkDark))
                }
            }
            // Measured at its whole width, so the name is not measured again as the rail changes width. At
            // alpha 0 (rail closed) it is not drawn at all.
            Box(Modifier.padding(start = 14.dp).wrapContentWidth(Alignment.Start, unbounded = true).graphicsLayer { alpha = openness.value }) {
                for (dark in listOf(false, true)) {
                    BasicText(
                        stringResource(tab.labelRes),
                        maxLines = 1,
                        overflow = TextOverflow.Clip,
                        softWrap = false,
                        modifier = if (dark) lit else Modifier,
                        style = MoriviaText.Body.copy(color = if (dark) MoriviaColors.InkDark else idleText),
                    )
                }
            }
        }
        if (labelled && boxAt.isSpecified && closedAt.isSpecified && openAt.isSpecified) {
            Box(
                Modifier
                    // Moved while placing only: the rail folding re-places the icon, it never composes it again.
                    .offset {
                        val t = openness.value
                        val from = closedAt - boxAt
                        val to = openAt - boxAt
                        androidx.compose.ui.unit.IntOffset(
                            (from.x + (to.x - from.x) * t).roundToInt(),
                            (from.y + (to.y - from.y) * t).roundToInt(),
                        )
                    }
                    .size(RailIconSize),
            ) {
                Image(tab.icon, contentDescription = stringResource(tab.labelRes), modifier = Modifier.size(RailIconSize), colorFilter = ColorFilter.tint(idleTint))
                Image(tab.icon, contentDescription = null, modifier = lit.size(RailIconSize), colorFilter = ColorFilter.tint(MoriviaColors.InkDark))
            }
        }
    }
}

/** How the rail moves: unfolding, folding, its veil and its lights, all on one easing. */
/** A short message in a glass pill at the bottom of the screen (on Who's watching, in place of its hint: 382). */
@Composable
internal fun Notice(modifier: Modifier, bottom: androidx.compose.ui.unit.Dp = 36.dp) =
    NoticePill(AppGraph.notice, modifier.padding(bottom = if (AppGraph.playing != null) 0.dp else bottom))

/** The pill of [Notice] with a message of a page's own (395): it fades in with [notice] and out once that is null. */
@Composable
internal fun NoticePill(notice: Int?, modifier: Modifier) {
    var shown by remember { mutableStateOf(notice) }
    if (notice != null) shown = notice
    AnimatedVisibility(notice != null, modifier = modifier, enter = fadeIn(railMotion()), exit = fadeOut(railMotion())) {
        Box(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(MoriviaColors.Dialog.copy(alpha = 0.96f))
                .padding(horizontal = 26.dp, vertical = 14.dp),
        ) {
            // A longer message (what a deletion takes with it) wraps onto a second line, centred (382).
            // A screen reader reads it out when it comes, without breaking off what it is saying (395).
            shown?.let { BasicText(stringResource(it), style = MoriviaText.Body.copy(color = Color.White, textAlign = androidx.compose.ui.text.style.TextAlign.Center), modifier = Modifier.widthIn(max = NOTICE_MAX_WIDTH).semantics { liveRegion = LiveRegionMode.Polite }) }
        }
    }
}

/**
 * Closes Morivia. With "Close app fully" on, the task goes too and the process ends a moment later,
 * once the last writes and the account sync on leaving have had their time.
 */
internal fun leaveApp(activity: android.app.Activity?) {
    if (activity == null) return
    if (!com.morivia.tv.data.AppPrefs.closeFully) {
        activity.finish()
        return
    }
    activity.finishAndRemoveTask()
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, CLOSE_FULLY_AFTER_MS)
}

private const val CLOSE_FULLY_AFTER_MS = 3_000L

/**
 * "Exit Morivia?" with Exit and Cancel; focus starts on Cancel so a second Back press never closes by mistake.
 * Opened by holding Back, the key is still down when the dialog shows: that hold and its release are
 * swallowed here, or letting go of the key would close the dialog again.
 */
@Composable
internal fun ExitDialog(onExit: () -> Unit, onDismiss: () -> Unit, openedByHold: Boolean = false) {
    val stay = remember { FocusRequester() }
    var held by remember { mutableStateOf(openedByHold) }
    MoriviaDialog(onDismiss = onDismiss, dim = com.morivia.tv.design.DialogDim.Soft, drawnFirst = true) {
        LaunchedEffect(Unit) { runCatching { stay.requestFocus() } }
        BasicText(stringResource(R.string.exit_title), style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(22.dp))
        Row(
            Modifier.onPreviewKeyEvent {
                if (!held || it.key != Key.Back) return@onPreviewKeyEvent false
                when {
                    it.type == KeyEventType.KeyUp -> { held = false; true }
                    it.nativeKeyEvent.repeatCount > 0 -> true
                    // A new press: the hold ended in the other window.
                    else -> { held = false; false }
                }
            },
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CapsuleButton(stringResource(R.string.exit_confirm), onClick = onExit, primary = true)
            CapsuleButton(stringResource(R.string.pin_cancel), onClick = onDismiss, modifier = Modifier.focusRequester(stay))
        }
    }
}

/** Set while the main shell is shown: gives focus back to the page when nothing on it has focus. */
internal object FocusRescue {
    var action: (() -> Boolean)? = null

    fun rescue(): Boolean = action?.invoke() == true
}

private const val RAIL_STEP_MS = 120L

/** How far the rail's icons stand to the right, so their gap to the screen's edge and to the page is the same. */
private val RailShift = 24.dp
private val NOTICE_MAX_WIDTH = 640.dp
