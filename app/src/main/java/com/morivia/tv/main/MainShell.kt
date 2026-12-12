package com.morivia.tv.main

import androidx.compose.ui.text.style.TextOverflow
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
    HOME(R.string.tab_home, MoriviaIcons.Home),
    SEARCH(R.string.tab_search, MoriviaIcons.Search),
    DISCOVER(R.string.tab_discover, MoriviaIcons.Discover),
    MOVIES(R.string.tab_movies, MoriviaIcons.Movies),
    SERIES(R.string.tab_series, MoriviaIcons.Series),
    LIVE(R.string.tab_live, MoriviaIcons.Live),
    LIBRARY(R.string.tab_library, MoriviaIcons.Library),
    SETTINGS(R.string.tab_settings, MoriviaIcons.Settings),
}

private val RailWidth = 72.dp
private val RailOpenWidth = 196.dp

/** The main app: a fixed icon rail on the left that unfolds with names when it has focus. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun MainShell() {
    val activity = LocalActivity.current
    // Kept in the app state, so coming back from the profile editor returns to the same tab.
    val tab = MainTab.valueOf(AppGraph.mainTab)
    // Moving around the app is a moment to look for scores given on other devices.
    // Moving around the app is a moment to look for library changes made on other devices.
    LaunchedEffect(tab, AppGraph.detail.item?.id) {
        AppGraph.sync.nudgeLibrary()
        AppGraph.refreshRatings()
    }
    var railOpen by remember { mutableStateOf(false) }
    val tabRequesters = remember { MainTab.entries.associateWith { FocusRequester() } }

    // Back on Home asks before the app closes.
    var askExit by remember { mutableStateOf(false) }
    BackHandler {
        if (tab != MainTab.HOME) AppGraph.mainTab = MainTab.HOME.name else askExit = true
    }
    if (askExit) ExitDialog(onExit = { leaveApp(activity) }, onDismiss = { askExit = false })

    // Every page keeps its scroll position and focus while another page is shown.
    val pages = rememberSaveableStateHolder()
    val seeAll = AppGraph.seeAll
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

    Box(Modifier.fillMaxSize().background(LocalMoriviaSurfaces.current.background)) {
      Box(Modifier.fillMaxSize().focusRequester(pageRequester).focusRestorer().focusGroup()) {
        if (AppGraph.experience.mode == null && AppGraph.playing == null) {
            ExperienceSetup()
        } else if (AppGraph.playing != null) {
            PlayerScreen()
        } else if (AppGraph.streams.request != null) {
            StreamsScreen()
        } else if (AppGraph.detail.item != null) {
            // A title's page covers the whole screen; the page under it keeps its place for when Back returns.
            pages.SaveableStateProvider("visit/${AppGraph.trail.visit}") { DetailScreen() }
        } else if (entity != null) {
            pages.SaveableStateProvider("visit/${AppGraph.trail.visit}") { EntityScreen(entity) }
        } else {
            // One focus group: Up and Down stay in the page; only Left from the first column reaches the rail.
            Box(Modifier.fillMaxSize().padding(start = if (AppGraph.settings.sidebarNames) RailOpenWidth else RailWidth).focusGroup()) {
                if (AppGraph.calendarOpen) {
                    pages.SaveableStateProvider("calendar") { CalendarScreen() }
                } else if (seeAll != null) {
                    pages.SaveableStateProvider("see_all/${seeAll.key}") { SeeAllScreen(seeAll) }
                } else {
                    pages.SaveableStateProvider(tab.name) {
                        when (tab) {
                            MainTab.HOME -> HomeScreen()
                            MainTab.SEARCH -> SearchScreen()
                            MainTab.DISCOVER -> DiscoverScreen()
                            MainTab.MOVIES -> BrowseScreen("movie", stringResource(tab.labelRes))
                            MainTab.SERIES -> BrowseScreen("series", stringResource(tab.labelRes))
                            MainTab.LIVE -> LiveScreen()
                            MainTab.LIBRARY -> LibraryScreen()
                            MainTab.SETTINGS -> SettingsScreen()
                        }
                    }
                }
            }
            // With the rail open the page fades out behind it, so the names read cleanly.
            AnimatedVisibility(railOpen, enter = fadeIn(), exit = fadeOut()) {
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
                    AppGraph.seeAll = null
                    AppGraph.calendarOpen = false
                    AppGraph.mainTab = it.name
                },
            )
        }
      }
        // In the player the bottom holds the controls, so messages show at the top there.
        // A trailer plays over whatever page opened it; Back returns to that page as it was.
        AppGraph.trailer?.let { androidx.compose.runtime.key(it) { TrailerScreen(it) } }
        val playing = AppGraph.playing != null
        Notice(Modifier.align(if (playing) Alignment.TopCenter else Alignment.BottomCenter).padding(top = if (playing) 36.dp else 0.dp))
    }
}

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
    val width by animateDpAsState(
        if (named) RailOpenWidth else RailWidth,
        if (AppGraph.settings.reduceMotion) snap() else tween(220),
        label = "railWidth",
    )
    val profile = AppGraph.profiles.active
    // Entering the rail always lands on the tab that is open.
    LaunchedEffect(open) { if (open) runCatching { requesters.getValue(current).requestFocus() } }
    Column(
        Modifier
            .fillMaxHeight()
            .width(width)
            .background(
                if (open) {
                    SolidColor(Color.Transparent)
                } else {
                    startToEnd(0f to Color.Black.copy(alpha = 0.35f), 1f to Color.Transparent)
                },
            )
            .onFocusChanged { onOpenChange(it.hasFocus) }
            // The rail opens with Left only; Up or Down at the top or bottom of a page does nothing.
            .focusProperties {
                onEnter = {
                    if (requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down) cancelFocusChange()
                }
            }
            .focusGroup()
            .padding(horizontal = 12.dp, vertical = 28.dp),
    ) {
        if (profile != null) {
            Row(
                Modifier.height(48.dp).padding(start = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ProfileAvatar(profile.theme, profile.initial, 40.dp, profile.avatar)
                AnimatedVisibility(named, enter = fadeIn(), exit = fadeOut()) {
                    BasicText(
                        profile.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 12.dp),
                        style = MoriviaText.RowTitle.copy(color = Color.White),
                    )
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            MainTab.entries.forEach { t ->
                RailItem(
                    tab = t,
                    selected = t == current,
                    open = named,
                    modifier = Modifier.focusRequester(requesters.getValue(t)),
                    onClick = { onSelect(t) },
                )
            }
        }
        Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun RailItem(tab: MainTab, selected: Boolean, open: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val theme = LocalMoriviaTheme.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(50)
    val tint = when {
        focused -> MoriviaColors.InkDark
        selected -> if (theme.isLight) Color.White else theme.accent
        else -> MoriviaColors.TextSecondary
    }
    Row(
        modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(shape)
            .background(if (focused) Color.White else Color.Transparent)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(tab.icon, contentDescription = stringResource(tab.labelRes), modifier = Modifier.size(22.dp), colorFilter = ColorFilter.tint(tint))
        if (open) {
            BasicText(
                stringResource(tab.labelRes),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 14.dp),
                style = MoriviaText.Body.copy(color = if (focused) MoriviaColors.InkDark else if (selected) Color.White else MoriviaColors.TextSecondary),
            )
        }
    }
}

/** A short message in a glass pill at the bottom of the screen. */
@Composable
private fun Notice(modifier: Modifier) {
    val notice = AppGraph.notice
    var shown by remember { mutableStateOf(notice) }
    if (notice != null) shown = notice
    AnimatedVisibility(notice != null, modifier = modifier.padding(bottom = if (AppGraph.playing != null) 0.dp else 36.dp), enter = fadeIn(), exit = fadeOut()) {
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
