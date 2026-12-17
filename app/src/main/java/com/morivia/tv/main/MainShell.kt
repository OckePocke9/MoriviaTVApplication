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
    val tabRequesters = remember { MainTab.entries.associateWith { FocusRequester() } }
    val tabEntries = remember { MainTab.entries.associateWith { FocusRequester() } }

    // Back inside a page other than Home opens the side menu on that page, so the menu shows where you are.
    // Back in the menu then goes to Home, and Back on Home asks before the app closes.
    var askExit by remember { mutableStateOf(false) }
    BackHandler {
        when {
            tab == MainTab.HOME -> askExit = true
            !railOpen -> runCatching { tabRequesters.getValue(tab).requestFocus() }
            else -> com.morivia.tv.design.ScreenLeave.run(through = true) {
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
    // A change from the side menu: the picture of the page left fades away first, then the new page comes in.
    val pageFadeState = rememberPageFade(seeAll?.key ?: if (continueAll) "continue_all" else tab.name, through = com.morivia.tv.design.ScreenLeave.running)
    // The whole screen, recorded as it draws: leaving it, a picture of it fades over the next one.
    val picture = androidx.compose.ui.graphics.rememberGraphicsLayer()
    val leaveScope = androidx.compose.runtime.rememberCoroutineScope()
    DisposableEffect(picture) {
        com.morivia.tv.design.ScreenLeave.layer = picture
        com.morivia.tv.design.ScreenLeave.scope = leaveScope
        onDispose {
            com.morivia.tv.design.ScreenLeave.layer = null
            com.morivia.tv.design.ScreenLeave.scope = null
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
        if (AppGraph.experience.mode == null && !playing) {
            ExperienceSetup()
        } else {
            // The player's video shows through the window, so nothing may be drawn under it, not even for a moment.
            com.morivia.tv.design.CoverLayer(covered = page != null || sourcesOn || playing, fadeIn = false, hideAtOnce = playing) {
                // One focus group: Up and Down stay in the page; only Left from the first column reaches the rail.
                Box(Modifier.fillMaxSize().padding(start = if (AppGraph.settings.sidebarNames) RailOpenWidth else closedRailWidth())
                    // Wholly under the cover it is not drawn at all, so the picture of the page left fades over black only.
                    .graphicsLayer { alpha = if (pageFadeState.value <= 0f) 0f else 1f }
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
                // With the rail open the page fades out behind it, so the names read cleanly.
                AnimatedVisibility(railOpen, enter = fadeIn(railMotion()), exit = fadeOut(railMotion())) {
                    Box(
                        Modifier.fillMaxHeight().width(440.dp).background(
                            startToEnd(0f to Color.Black.copy(alpha = 0.97f), 0.45f to Color.Black.copy(alpha = 0.92f), 1f to Color.Transparent),
                        ),
                    )
                }
                Rail(
                    current = tab,
                    open = railOpen,
                    requesters = tabRequesters,
                    onOpenChange = { railOpen = it },
                    onSelect = {
                        if (it.name != AppGraph.mainTab || AppGraph.seeAll != null || AppGraph.continueAll) {
                            com.morivia.tv.design.ScreenLeave.run(through = true) {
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
        com.morivia.tv.design.ScreenLeaveOverlay()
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
    requesters: Map<MainTab, FocusRequester>,
    onOpenChange: (Boolean) -> Unit,
    onSelect: (MainTab) -> Unit,
) {
    val pinned = AppGraph.settings.sidebarNames
    val named = open || pinned
    // Read only while laying out (never while composing), so unfolding redraws and re-lays the rail without
    // composing it again on every frame.
    val width = animateDpAsState(if (named) RailOpenWidth else closedRailWidth(), railMotion(), label = "railWidth")
    // The closed rail's shade fades as the page's dark veil comes in, instead of switching off at once.
    val shade by animateFloatAsState(if (open) 0f else 1f, railMotion(), label = "railShade")
    val railShade = startToEnd(0f to Color.Black.copy(alpha = 0.35f), 1f to Color.Transparent)
    val profile = AppGraph.profiles.active
    // Entering the rail always lands on the tab that is open.
    LaunchedEffect(open) { if (open) runCatching { requesters.getValue(current).requestFocus() } }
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
            // The rail opens with Left only; Up or Down at the top or bottom of a page does nothing.
            .focusProperties {
                onEnter = {
                    if (requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down) cancelFocusChange()
                }
            }
            .focusGroup()
            // Exactly as much room above the profile picture as between it and Home: the same gap twice, open or
            // closed, with Live TV on or off (the icons follow the picture instead of being centred on the screen).
            .padding(start = 12.dp, end = 12.dp, top = RailGap, bottom = 20.dp),
    ) {
        if (profile != null) {
            // Closed, the picture sits on the same centre line as the icons below it; open, it lines up with them on the left.
            val closedWidth = closedRailWidth() - 24.dp
            val start = animateDpAsState(if (named) 2.dp else (closedWidth - 44.dp) / 2, railMotion(), label = "avatarStart")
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
                        AppGraph.screen = com.morivia.tv.Screen.WhoIsWatching
                    }
                    // Moved while drawing only: the picture slides without the row being laid out again.
                    .offset { androidx.compose.ui.unit.IntOffset(start.value.roundToPx(), 0) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                    ProfileAvatar(profile.theme, profile.initial, 40.dp, profile.avatar)
                }
                AnimatedVisibility(named, enter = fadeIn(railMotion()), exit = fadeOut(railMotion())) {
                    BasicText(
                        profile.name,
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
                val shown by animateFloatAsState(if (named) 0f else 1f, railMotion(), label = "avatarName")
                BasicText(
                    profile.name,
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
        Column(verticalArrangement = Arrangement.spacedBy(if (AppGraph.settings.railLabels) 2.dp else 6.dp)) {
            MainTab.entries.filter { it != MainTab.LIVE || AppGraph.settings.liveTv }.forEach { t ->
                RailItem(
                    tab = t,
                    selected = t == current,
                    open = named,
                    labelled = AppGraph.settings.railLabels,
                    modifier = Modifier.focusRequester(requesters.getValue(t)),
                    onClick = { onSelect(t) },
                )
            }
        }
        Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun RailItem(tab: MainTab, selected: Boolean, open: Boolean, labelled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val theme = LocalMoriviaTheme.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    // Focus lights up softly, and the names come and go with the rail instead of jumping in.
    val light by animateFloatAsState(if (focused) 1f else 0f, railMotion(), label = "railLight")
    // How far the rail has unfolded. It is read only while drawing (never while composing), so the rail opening
    // and closing costs no new composition of its items on any frame: only the light of the one in focus composes.
    val openness = animateFloatAsState(if (open) 1f else 0f, railMotion(), label = "railOpenness")
    val idleTint = if (selected) (if (theme.isLight) Color.White else theme.accent) else MoriviaColors.TextSecondary
    val idleText = if (selected) Color.White else MoriviaColors.TextSecondary
    val tint = lerp(idleTint, MoriviaColors.InkDark, light)
    val textColor = lerp(idleText, MoriviaColors.InkDark, light)
    // The same height open and closed, so nothing moves up or down as the rail unfolds. Nine pages with names
    // under their icons fit a 540 dp high screen with this height.
    val height = if (labelled) 46.dp else 44.dp
    // With names under the icons, the closed look (name under the icon) and the open look (name beside it)
    // cross-fade as the rail unfolds.
    val closedLook = { if (labelled) 1f - openness.value else 0f }
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            // A name wider than the rail so far is cut at the item's edge while the rail unfolds.
            .clipToBounds()
            // The light is a rounded pill painted behind the item; its corners follow the rail as it unfolds.
            .drawBehind {
                if (light <= 0f) return@drawBehind
                val radius = if (labelled) lerp(16.dp, 24.dp, openness.value).toPx() else 22.dp.toPx()
                drawRoundRect(Color.White, alpha = light, cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius))
            }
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
                Image(tab.icon, contentDescription = null, modifier = Modifier.size(RailIconSize), colorFilter = ColorFilter.tint(tint))
                Spacer(Modifier.height(3.dp))
                BasicText(
                    stringResource(tab.labelRes),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 10.5.sp, stepSize = 0.5.sp),
                    style = MoriviaText.Small.copy(color = textColor, textAlign = TextAlign.Center),
                )
            }
        }
        Row(
            Modifier.fillMaxSize().padding(horizontal = 12.dp).graphicsLayer { alpha = 1f - closedLook() },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(tab.icon, contentDescription = stringResource(tab.labelRes), modifier = Modifier.size(RailIconSize), colorFilter = ColorFilter.tint(tint))
            BasicText(
                stringResource(tab.labelRes),
                maxLines = 1,
                overflow = TextOverflow.Clip,
                softWrap = false,
                // Measured at its whole width, so the name is not measured again as the rail changes width. At
                // alpha 0 (rail closed) it is not drawn at all.
                modifier = Modifier.padding(start = 14.dp).wrapContentWidth(Alignment.Start, unbounded = true).graphicsLayer { alpha = openness.value },
                style = MoriviaText.Body.copy(color = textColor),
            )
        }
    }
}

/** How the rail moves: unfolding, folding, its veil and its lights, all on one easing. */
/** A short message in a glass pill at the bottom of the screen. */
@Composable
private fun Notice(modifier: Modifier) {
    val notice = AppGraph.notice
    var shown by remember { mutableStateOf(notice) }
    if (notice != null) shown = notice
    AnimatedVisibility(notice != null, modifier = modifier.padding(bottom = if (AppGraph.playing != null) 0.dp else 36.dp), enter = fadeIn(railMotion()), exit = fadeOut(railMotion())) {
        Box(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(MoriviaColors.Dialog.copy(alpha = 0.96f))
                .padding(horizontal = 26.dp, vertical = 14.dp),
        ) {
            shown?.let { BasicText(stringResource(it), style = MoriviaText.Body.copy(color = Color.White)) }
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
    MoriviaDialog(onDismiss = onDismiss) {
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
