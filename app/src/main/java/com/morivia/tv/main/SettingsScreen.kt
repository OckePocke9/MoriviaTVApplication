package com.morivia.tv.main

import androidx.compose.ui.draw.drawWithContent
import com.morivia.tv.design.Reveal
import kotlinx.coroutines.flow.first
import androidx.compose.ui.text.style.TextOverflow
import com.morivia.tv.data.AppLanguage
import com.morivia.tv.data.ProfileSettings
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import com.morivia.tv.design.railMotion
import com.morivia.tv.design.RAIL_MS
import androidx.compose.runtime.withFrameNanos
import com.morivia.tv.design.SettingsFocus
import com.morivia.tv.design.settingsFocus
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.Screen
import com.morivia.tv.data.SessionMode
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.LocalMoriviaTheme
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.MoriviaTheme
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.SettingToggle
import com.morivia.tv.profiles.MAX_PROFILES
import com.morivia.tv.profiles.ProfileAvatar

private enum class SettingsGroup(val titleRes: Int) {
    YOU(R.string.settings_group_you),
    LOOK(R.string.settings_group_look),
    WATCH(R.string.settings_group_watch),
    SERVICES(R.string.settings_group_services),
    SYSTEM(R.string.settings_group_system),
}

private enum class SettingsSection(
    val group: SettingsGroup,
    val titleRes: Int,
    /** Also shown in the Essential experience. */
    val essential: Boolean = true,
) {
    ACCOUNT(SettingsGroup.YOU, R.string.settings_account),
    WATCH_PARTY(SettingsGroup.YOU, R.string.settings_watch_party, essential = false),
    PROFILES(SettingsGroup.YOU, R.string.settings_profiles),
    APPEARANCE(SettingsGroup.LOOK, R.string.settings_appearance),
    LAYOUT(SettingsGroup.LOOK, R.string.settings_layout, essential = false),
    CONTENT(SettingsGroup.WATCH, R.string.settings_content),
    PLAYBACK(SettingsGroup.WATCH, R.string.settings_playback),
    INTEGRATIONS(SettingsGroup.SERVICES, R.string.settings_integrations, essential = false),
    TRACKING(SettingsGroup.SERVICES, R.string.settings_tracking),
    ADVANCED(SettingsGroup.SYSTEM, R.string.settings_advanced, essential = false),
    EXPERIENCE(SettingsGroup.SYSTEM, R.string.settings_experience),
    ABOUT(SettingsGroup.SYSTEM, R.string.settings_about),
}

/** Morivia's Settings: grouped sections on the left, the chosen section on the right. */
@Composable
fun SettingsScreen() {
    val graph = AppGraph
    val essential = graph.experience.essential
    val sections = SettingsSection.entries.filter { !essential || it.essential }
    val current = sections.firstOrNull { it.name == graph.settingsSection } ?: sections.first()
    val requesters = remember { SettingsSection.entries.associateWith { FocusRequester() } }
    val pane = remember { FocusRequester() }
    // Opening the page from the side menu lands on the open section.
    LaunchedEffect(Unit) {
        runCatching { requesters.getValue(current).requestFocus() }
        // Sent here to do something in the section ("Open add-ons"): straight to its first setting.
        if (graph.settingsIntoPane) {
            graph.settingsIntoPane = false
            kotlinx.coroutines.delay(80)
            runCatching { pane.requestFocus() }
        }
    }
    // Back from a section's settings returns to the list of sections first.
    var inPane by remember { mutableStateOf(false) }
    BackHandler(enabled = inPane) { runCatching { requesters.getValue(current).requestFocus() } }

    // Moving down the list only lights the sections up; the section under the light is built once the list
    // rests for a moment, so passing several sections in a row never waits for each one to be laid out.
    // Right before that moment builds it at once and goes into it.
    var shown by remember { mutableStateOf(current) }
    var enterPane by remember { mutableStateOf(false) }
    // The section that is going starts fading out at once, so a move always shows something happening; the
    // next one is built when the fade has ended (the list has rested that long) and fades in.
    val paneAlpha = remember { Animatable(1f) }
    val latest by androidx.compose.runtime.rememberUpdatedState(current)
    LaunchedEffect(current) {
        if (shown != current) {
            if (graph.settings.reduceMotion) kotlinx.coroutines.delay(SECTION_SETTLE_MS)
            else paneAlpha.animateTo(0f, tween(SECTION_SETTLE_MS.toInt(), easing = FastOutSlowInEasing))
            shown = current
        } else if (paneAlpha.value < 1f) {
            // Back on the section that is shown before it went: it comes back.
            paneAlpha.animateTo(1f, railMotion())
        }
    }
    // A section is built a few rows a frame while unseen (see PaneBuild); the Account section, short, at once.
    val build = remember(shown) { if (graph.settings.reduceMotion || shown == SettingsSection.ACCOUNT) null else com.morivia.tv.design.PaneBuild() }
    LaunchedEffect(build) { build?.run() }
    // The first time the page is built, the list of sections comes in one frame and the section the next, both
    // under the still picture of the page left, so neither frame holds the whole page.
    var paneOn by remember { mutableStateOf(graph.settings.reduceMotion) }
    LaunchedEffect(Unit) { withFrameNanos { }; paneOn = true }
    // The service logos and Advanced's files are read in the background a moment after the page opens.
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(ADVANCED_WARM_MS); warmBadges(appContext); warmAdvanced(appContext) }
    LaunchedEffect(shown, enterPane) {
        if (enterPane && shown == current) {
            withFrameNanos { }
            if (build != null) androidx.compose.runtime.snapshotFlow { build.ready }.first { it }
            enterPane = false
            runCatching { pane.requestFocus() }
        }
    }
    // A new section fades in, with the side menu's own motion, instead of appearing at once.
    val opened = remember { booleanArrayOf(false) }
    LaunchedEffect(shown) {
        // The section the page opens on shows at once.
        if (!opened[0]) { opened[0] = true; return@LaunchedEffect }
        if (graph.settings.reduceMotion) paneAlpha.snapTo(1f) else {
            // It fades in once what can be seen of it is built.
            if (build != null) androidx.compose.runtime.snapshotFlow { build.ready }.first { it }
            // The list moved on while this one was being built: the next section's fade-out is already running,
            // and fading this one in would stop it, leaving the old section on screen (388).
            if (shown != latest) return@LaunchedEffect
            paneAlpha.animateTo(1f, railMotion())
        }
    }
    // Each section opens at its top.
    val paneScroll = key(shown) { rememberScrollState() }
    // Right from the list goes back to the setting that was left, or to the section's first one, not to whatever
    // happens to be level with it.
    // A dialog is a window of its own; when it closes, focus goes back to the setting that opened it, not to the list.
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var paneWhenLeft by remember { mutableStateOf(false) }
    LaunchedEffect(windowFocused) {
        if (!windowFocused) paneWhenLeft = inPane
        else if (paneWhenLeft) {
            paneWhenLeft = false
            // The setting that opened the dialog usually still has focus: then nothing moves at all. Otherwise
            // straight to it, since focus going into the page first would scroll it.
            withFrameNanos { }
            if (inPane) return@LaunchedEffect
            SettingsFocus.pending = SettingsFocus.last
            repeat(8) { withFrameNanos { } }
            if (SettingsFocus.pending != null) {
                SettingsFocus.pending = null
                runCatching { pane.requestFocus() }
            }
        }
    }
    // Left for another screen (a profile, Who's watching) from a setting: back here, that setting has focus again,
    // or the section's first one when it is gone (a deleted profile). Also when Back came so soon that this page had not
    // gone yet (395).
    val here = AppGraph.screen == com.morivia.tv.Screen.Main
    LaunchedEffect(here) {
        if (!here) return@LaunchedEffect
        val back = SettingsFocus.returnTo
        val inTime = SettingsFocus.returnBy == 0L || android.os.SystemClock.uptimeMillis() < SettingsFocus.returnBy
        SettingsFocus.returnTo = null
        SettingsFocus.returnBy = 0L
        SettingsFocus.pending = back?.takeIf { inTime } ?: return@LaunchedEffect
        // The setting asks for focus itself ([settingsFocus]); if it is gone (a deleted profile), the section's
        // first setting takes it once the page can.
        repeat(70) { withFrameNanos { } }
        if (SettingsFocus.pending != null) {
            SettingsFocus.pending = null
            repeat(60) {
                if (inPane) return@LaunchedEffect
                runCatching { pane.requestFocus() }
                withFrameNanos { }
            }
        }
    }
    // The settings stand to the right of the list, or to its left when the page is mirrored (395).
    val towardsPane = if (androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl) Key.DirectionLeft else Key.DirectionRight
    Row(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .width(260.dp)
                .fillMaxHeight()
                // Coming in from the rail always lands on the open section.
                .focusProperties { onEnter = { runCatching { requesters.getValue(current).requestFocus() } } }
                .focusGroup()
                .onPreviewKeyEvent {
                    if (it.type == KeyEventType.KeyDown && it.key == towardsPane && shown != current) {
                        shown = current
                        enterPane = true
                        true
                    } else false
                }
                .padding(start = 32.dp, end = 12.dp, top = 36.dp),
        ) {
            // The title stays put; only the list of sections scrolls.
            BasicText(stringResource(R.string.tab_settings), style = MoriviaText.Display.copy(color = Color.White))
            Spacer(Modifier.height(18.dp))
            val listScroll = rememberScrollState()
            val pageColour = com.morivia.tv.design.LocalMoriviaSurfaces.current.background
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(listScroll)
                    .padding(bottom = 36.dp)
                    // Scrolled, the sections fade out under the title instead of being cut in half by it.
                    .drawWithContent {
                        drawContent()
                        if (listScroll.value > 0) {
                            val fade = LIST_FADE.toPx()
                            drawRect(
                                androidx.compose.ui.graphics.Brush.verticalGradient(
                                    listOf(pageColour, pageColour.copy(alpha = 0f)),
                                    startY = listScroll.value.toFloat(),
                                    endY = listScroll.value + fade,
                                ),
                                topLeft = androidx.compose.ui.geometry.Offset(0f, listScroll.value.toFloat()),
                                size = androidx.compose.ui.geometry.Size(size.width, fade),
                            )
                        }
                    },
            ) {
                sections.groupBy { it.group }.forEach { (group, items) ->
                    BasicText(
                        stringResource(group.titleRes),
                        style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary, letterSpacing = 0.6.sp),
                        modifier = Modifier.padding(start = 14.dp, top = 14.dp, bottom = 6.dp),
                    )
                    items.forEach { section ->
                        SectionItem(
                            title = stringResource(section.titleRes),
                            modifier = Modifier.focusRequester(requesters.getValue(section)).focusProperties { end = pane },
                            selected = section == current,
                            onFocused = { graph.settingsSection = section.name },
                        )
                    }
                }
            }
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .onFocusChanged { inPane = it.hasFocus }
                .focusRequester(pane)
                .focusGroup()
                // The scrolling area is a focus group of its own, and it is the one that holds the settings.
                .focusRestorer()
                .verticalScroll(paneScroll)
                .padding(start = 24.dp, end = 48.dp, top = 36.dp, bottom = 48.dp)
                // Faded without an offscreen layer: each part is drawn with the alpha, which is cheap.
                .graphicsLayer { alpha = paneAlpha.value; compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha },
        ) {
            if (paneOn) androidx.compose.runtime.CompositionLocalProvider(com.morivia.tv.design.LocalSettingsSection provides shown.name, com.morivia.tv.design.LocalPaneBuild provides build) {
            when (shown) {
                SettingsSection.ACCOUNT -> AccountPane()
                SettingsSection.WATCH_PARTY -> WatchPartyPane()
                SettingsSection.PROFILES -> ProfilesPane()
                SettingsSection.APPEARANCE -> AppearancePane()
                SettingsSection.CONTENT -> ContentPane()
                SettingsSection.PLAYBACK -> PlaybackPane()
                SettingsSection.LAYOUT -> LayoutPane()
                SettingsSection.INTEGRATIONS -> IntegrationsPane()
                SettingsSection.TRACKING -> TrackingPane()
                SettingsSection.ABOUT -> AboutPane()
                SettingsSection.ADVANCED -> AdvancedPane()
                SettingsSection.EXPERIENCE -> ExperiencePane()
            }
            }
        }
    }
}

@Composable
private fun SectionItem(title: String, modifier: Modifier, selected: Boolean, onFocused: () -> Unit) {
    val theme = LocalMoriviaTheme.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val light = com.morivia.tv.design.focusLight(focused)
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(shape)
            .drawBehind { drawRect(androidx.compose.ui.graphics.lerp(if (selected && !focused) MoriviaColors.GlassButton else Color.Transparent, Color.White, light)) }
            .onFocusChanged { if (it.isFocused) onFocused() }
            .clickable(interactionSource = interaction, indication = null) { onFocused() }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicText(
            title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MoriviaText.Body.copy(
                // The section moved onto lights up from grey, not from the accent colour (which flashed red moving down).
                color = androidx.compose.ui.graphics.lerp(if (selected && !focused) theme.accent else MoriviaColors.TextSecondary, MoriviaColors.InkDark, light),
            ),
        )
    }
}

@Composable
internal fun PaneTitle(text: String) {
    BasicText(text, style = MoriviaText.Title.copy(color = Color.White))
    Spacer(Modifier.height(18.dp))
}

/** One line of the account's numbers: a profile's, or the total's (no id). */
private data class CountsLine(val id: String, val name: String, val counts: com.morivia.tv.data.AccountSync.ProfileCounts?)

/** The widest a profile's name may be before its numbers, the gap between them, and the least size of the numbers. */
private val COUNTS_NAME_WIDTH = 260.dp
private val COUNTS_GAP = 16.dp
private const val COUNTS_LEAST_SP = 11f

@Composable
private fun AccountPane() {
    val graph = AppGraph
    Column(Modifier.fillMaxWidth()) {
        PaneTitle(stringResource(R.string.settings_account))
        val email = graph.account.email
        val guest = graph.session.mode != SessionMode.ACCOUNT
        BasicText(
            when {
                guest -> stringResource(R.string.settings_account_guest)
                email != null -> stringResource(R.string.settings_account_signed_in, email)
                else -> stringResource(R.string.settings_account_signed_in_plain)
            },
            style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary),
        )
        // What the account keeps for each profile (383), asked when the pane opens and, while it is open, whenever
        // something changed here or on another device (395). Each profile's line is there from the first frame with its
        // name; the numbers fade in beside it, so nothing moves, and when the server cannot be asked the names stay
        // without numbers.
        var overview by remember { mutableStateOf<Map<String, com.morivia.tv.data.AccountSync.ProfileCounts>?>(null) }
        if (!guest) {
            androidx.compose.runtime.LaunchedEffect(Unit) { graph.sync.overviews().collect { overview = it } }
            val labels = listOf(
                stringResource(R.string.addons_title), stringResource(R.string.plugins_title), stringResource(R.string.tab_library),
                stringResource(R.string.tracking_progress_source), stringResource(R.string.watched_badge),
            )
            Spacer(Modifier.height(6.dp))
            // First a Total line (385): the sums over every profile below, in the same form and fade.
            val total = stringResource(R.string.account_total)
            val now = listOf(CountsLine("", total, overview?.let { o -> com.morivia.tv.data.FirstEntry.total(graph.profiles.profiles.mapNotNull { o[it.id] }) })) +
                graph.profiles.profiles.map { CountsLine(it.id, com.morivia.tv.design.ownDirection(it.name), overview?.get(it.id)) }
            // A profile that comes or goes on another device opens or closes its line, so the rows under them never jump (395).
            val lines = com.morivia.tv.design.softLines(now) { it.id }
            // Words that stay together where a line has to break; until the numbers come, noughts hold their room.
            fun countsOf(c: com.morivia.tv.data.AccountSync.ProfileCounts?) =
                labels.map { it.replace(' ', '\u00A0') }.zip(c?.let { listOf(it.addons, it.plugins, it.library, it.progress, it.watched) } ?: List(labels.size) { 0 })
            fun numbersOf(c: com.morivia.tv.data.AccountSync.ProfileCounts?) =
                countsOf(c).joinToString("\u00A0\u00A0·  ") { (label, n) -> "$label\u00A0$n" }
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
                val measurer = androidx.compose.ui.text.rememberTextMeasurer()
                val density = androidx.compose.ui.platform.LocalDensity.current
                val body = MoriviaText.Body
                fun wide(text: String, style: androidx.compose.ui.text.TextStyle) = measurer.measure(text, style, softWrap = false, maxLines = 1).size.width
                val rooms = lines.map { line ->
                    constraints.maxWidth - with(density) { minOf(wide(line.item.name, body), COUNTS_NAME_WIDTH.roundToPx()) + COUNTS_GAP.roundToPx() }
                }
                // One size for every line (395): the usual one, or in long words and large text a little smaller, so the
                // last number shows too. A line that would need it smaller still (a long name) goes on under itself instead.
                val texts = lines.map { numbersOf(it.item.counts) }
                val sizes = texts.indices.map { i ->
                    generateSequence(body.fontSize.value) { it - 0.5f }.takeWhile { it >= COUNTS_LEAST_SP }
                        // The words and numbers are drawn apart, each rounded up to a whole point.
                        .firstOrNull { s -> wide(texts[i], body.copy(fontSize = s.sp)) + 4 * labels.size <= rooms[i] }
                }
                val style = body.copy(fontSize = (sizes.filterNotNull().minOrNull() ?: body.fontSize.value).sp, color = MoriviaColors.TextSecondary)
                Column {
                    lines.forEachIndexed { i, line -> androidx.compose.runtime.key(line.id) { com.morivia.tv.design.SoftLine(line) {
                        val (_, name, counts) = line.item
                        val rows = if (sizes[i] != null) 1 else measurer.measure(texts[i], style, constraints = androidx.compose.ui.unit.Constraints(maxWidth = rooms[i])).lineCount
                        androidx.compose.foundation.layout.Row(Modifier.padding(top = 4.dp), verticalAlignment = if (rows == 1) Alignment.CenterVertically else Alignment.Top) {
                            BasicText(
                                name,
                                style = body.copy(color = androidx.compose.ui.graphics.Color.White),
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = COUNTS_NAME_WIDTH),
                            )
                            Spacer(Modifier.width(COUNTS_GAP))
                            // On one line each number changes by itself; a line that had to break fades over as a whole.
                            androidx.compose.animation.Crossfade(if (counts == null) "" else if (rows == 1) "one line" else texts[i], animationSpec = com.morivia.tv.design.railMotion(), label = "accountCounts") { shown ->
                                if (shown.isNotEmpty() && rows == 1) com.morivia.tv.design.SoftNumbers(countsOf(counts), "\u00A0\u00A0·\u00A0\u00A0", style)
                                else BasicText(shown, style = style, minLines = rows, maxLines = rows)
                            }
                        }
                    } } }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Reveal(!guest) {
            val sync = graph.sync
            androidx.compose.runtime.LaunchedEffect(graph.profiles.activeId) { sync.showProfile() }
            // Every press answers: a sync started here ends on "Synced just now" for a moment, and a press within half
            // a minute of the last sync (which asks the server nothing) says the same, honestly, then the time comes back.
            var justNow by remember { androidx.compose.runtime.mutableIntStateOf(0) }
            var showJustNow by remember { mutableStateOf(false) }
            var waiting by remember { mutableStateOf(false) }
            androidx.compose.runtime.LaunchedEffect(justNow) {
                if (justNow == 0) return@LaunchedEffect
                showJustNow = true
                kotlinx.coroutines.delay(SYNC_JUST_NOW_MS)
                showJustNow = false
            }
            androidx.compose.runtime.LaunchedEffect(sync.syncing) {
                if (!sync.syncing && waiting) {
                    waiting = false
                    if (!sync.failed) justNow++
                }
            }
            SettingRow(
                title = stringResource(R.string.sync_now),
                subtitle = when {
                    sync.syncing -> stringResource(R.string.sync_running)
                    sync.failed -> stringResource(R.string.sync_failed)
                    showJustNow -> stringResource(R.string.sync_just_now)
                    sync.lastSynced > 0 -> stringResource(
                        R.string.sync_last,
                        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(sync.lastSynced)),
                    )
                    else -> stringResource(R.string.sync_what)
                },
                softSubtitle = true,
                onClick = {
                    if (sync.pull(force = true)) waiting = true
                    else if (!sync.syncing && !sync.failed && System.currentTimeMillis() - sync.lastSynced < SYNC_JUST_NOW_WITHIN_MS) justNow++
                },
            )
            Spacer(Modifier.height(10.dp))
        }
        // Every profile of an account may sign this TV out of it (390); as a guest only the first profile signs in.
        if (graph.profiles.activeId == null || (guest && graph.profiles.activeId != graph.profiles.primaryId)) return@Column
        // Signing out is asked first; a guest who signs out also takes everything saved on this TV along.
        var ask by remember { mutableStateOf(false) }
        // A guest here may sign in: a code is made now, so the code page opens with it (one per visit at most).
        androidx.compose.runtime.LaunchedEffect(guest) { if (guest) graph.prefetchTvLogin(active = true) }
        Reveal(guest) {
            // Straight to the code page; what is saved on this TV stays.
            SettingRow(title = stringResource(R.string.account_sign_in), subtitle = stringResource(R.string.account_sign_in_hint), onClick = {
                // Back on the code page comes back to this row.
                SettingsFocus.returnTo = SettingsFocus.last
                graph.signInFromSettings()
            })
            Spacer(Modifier.height(10.dp))
        }
        // Without an account there is nothing to sign out of.
        if (guest) return@Column
        SettingRow(title = stringResource(R.string.settings_sign_out), onClick = { ask = true })
        if (ask) {
            com.morivia.tv.design.ChoiceDialog(
                // Signing out always asks first, so one press of OK never signs the TV out by itself.
                title = stringResource(R.string.account_sign_out_title),
                // What signing out means (386): one quiet line under the question.
                message = stringResource(R.string.account_sign_out_body),
                choices = listOf(
                    com.morivia.tv.design.Choice("cancel", stringResource(R.string.editor_cancel)),
                    com.morivia.tv.design.Choice("out", stringResource(R.string.settings_sign_out)),
                ),
                selected = "cancel",
                mark = false,
                dim = com.morivia.tv.design.DialogDim.Soft,
                drawnFirst = true,
                onDismiss = { ask = false },
                onPick = { picked ->
                    ask = false
                    if (picked == "out") graph.signOutHere()
                },
            )
        }
    }
}

@Composable
private fun ProfilesPane() {
    val graph = AppGraph
    val store = graph.profiles
    val stored = store.profiles.toList()
    // A profile removed or made on another device while the section is open (395): its row slides shut or open softly, and
    // focus on a row that goes moves to the nearest one.
    val going = remember { androidx.compose.runtime.mutableStateMapOf<String, Pair<Int, com.morivia.tv.data.Profile>>() }
    val before = remember { arrayOf(stored) }
    val atFirst = remember { stored.map { it.id }.toSet() }
    val requesters = remember { HashMap<String, FocusRequester>() }
    val focusedId = remember { arrayOfNulls<String>(1) }
    before[0].forEachIndexed { i, p -> if (stored.none { it.id == p.id }) going[p.id] = i to p }
    before[0] = stored
    val shown = if (going.isEmpty()) stored else stored.toMutableList().apply {
        going.values.sortedBy { it.first }.forEach { (at, p) -> if (none { it.id == p.id }) add(at.coerceAtMost(size), p) }
    }
    LaunchedEffect(going.size) {
        if (going.isEmpty()) return@LaunchedEffect
        focusedId[0]?.let { going[it] }?.let { (at, _) ->
            stored.getOrNull(at.coerceIn(0, maxOf(0, stored.lastIndex)))?.let { near -> runCatching { requesters[near.id]?.requestFocus() } }
        }
        kotlinx.coroutines.delay(ROW_GONE_MS)
        going.clear()
    }
    Column(Modifier.fillMaxWidth()) {
        PaneTitle(stringResource(R.string.settings_profiles))
        Spacer(Modifier.height(10.dp))
        shown.forEach { profile ->
            androidx.compose.runtime.key(profile.id) {
                val leaving = profile.id in going
                val requester = remember { requesters.getOrPut(profile.id) { FocusRequester() } }
                val there = remember { androidx.compose.animation.core.MutableTransitionState(profile.id in atFirst) }
                there.targetState = !leaving
                androidx.compose.animation.AnimatedVisibility(
                    there,
                    enter = androidx.compose.animation.expandVertically(com.morivia.tv.design.railMotion(), expandFrom = Alignment.Top) + androidx.compose.animation.fadeIn(com.morivia.tv.design.railMotion()),
                    exit = androidx.compose.animation.shrinkVertically(com.morivia.tv.design.railMotion(), shrinkTowards = Alignment.Top) + androidx.compose.animation.fadeOut(com.morivia.tv.design.railMotion()),
                ) {
                    Column {
                        val details = buildList {
                            if (profile.locked) add(stringResource(R.string.settings_locked))
                            add(profile.theme.displayName)
                        }.joinToString(" · ")
                        SettingRow(
                            title = com.morivia.tv.design.ownDirection(profile.name),
                            subtitle = details,
                            modifier = Modifier
                                .focusRequester(requester)
                                .onFocusChanged { if (it.isFocused) focusedId[0] = profile.id else if (focusedId[0] == profile.id) focusedId[0] = null },
                            onClick = {
                                if (!leaving) {
                                    SettingsFocus.returnTo = SettingsFocus.last
                                    graph.screen = Screen.ProfileEditor(profile.id, fromSettings = true)
                                }
                            },
                        ) { focused ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                BasicText(
                                    stringResource(R.string.settings_edit),
                                    style = MoriviaText.Small.copy(color = if (focused) MoriviaColors.InkDark else MoriviaColors.TextSecondary),
                                )
                                Spacer(Modifier.width(14.dp))
                                ProfileAvatar(profile.theme, profile.initial, 36.dp, profile.avatar, profile.shownLink)
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                }
            }
        }
        Reveal(stored.size < MAX_PROFILES) {
            SettingRow(
                title = stringResource(R.string.settings_add_profile),
                onClick = { SettingsFocus.returnTo = SettingsFocus.last; graph.screen = Screen.ProfileEditor(null, fromSettings = true) },
            )
            Spacer(Modifier.height(10.dp))
        }
        SettingRow(
            title = stringResource(R.string.settings_switch_profile),
            onClick = { SettingsFocus.returnTo = SettingsFocus.last; graph.whoFromSettings = true; graph.screen = Screen.WhoIsWatching },
        )
    }
}

/** How long the row of a profile that is gone still slides shut. */
private const val ROW_GONE_MS = 700L

/** The language of the app itself; changing it redraws the screen. */
@Composable
private fun AppLanguageRow() {
    val activity = androidx.activity.compose.LocalActivity.current
    var choosing by remember { mutableStateOf(false) }
    val device = stringResource(R.string.app_language_device)
    val current = AppLanguage.chosen
    SettingRow(
        stringResource(R.string.app_language),
        subtitle = if (current.isEmpty()) device else AppLanguage.name(current),
        isDefault = current.isEmpty(),
        onClick = { choosing = true },
    )
    if (choosing) {
        val languages = remember { AppLanguage.TAGS.map { Choice(it, AppLanguage.name(it)) }.sortedWith(compareBy(java.text.Collator.getInstance(java.util.Locale.ROOT)) { it.label }) }
        ChoiceDialog(
            stringResource(R.string.app_language),
            listOf(Choice("", device)) + languages,
            current,
            default = "",
            onPick = {
                choosing = false
                if (it != current) {
                    com.morivia.tv.data.AppPrefs.changeLanguage(it)
                    activity?.recreate()
                }
            },
            onDismiss = { choosing = false },
        )
    }
}

@Composable
private fun AppearancePane() {
    val graph = AppGraph
    val settings = graph.settings
    val d = AppGraph.defaults
    val active = graph.profiles.active?.theme ?: MoriviaTheme.ORIGINAL

    // Leaving Appearance always ends a preview.
    DisposableEffect(Unit) { onDispose { graph.previewTheme = null } }

    Column(Modifier.fillMaxWidth()) {
        PaneTitle(stringResource(R.string.settings_appearance))
        BasicText(stringResource(R.string.appearance_theme), style = MoriviaText.RowTitle.copy(color = Color.White))
        Spacer(Modifier.height(14.dp))
        // The colours spread over the whole width of the pane: two rows of six.
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = THEME_ROW
        val tile = ((maxWidth - THEME_GAP * (columns - 1)) / columns).coerceAtMost(THEME_TILE_MAX)
        Column(
            Modifier.fillMaxWidth().onFocusChanged { if (!it.hasFocus) graph.previewTheme = null },
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MoriviaTheme.entries.chunked(columns).forEach { row ->
                // Built a row of colours a frame, like the settings below (see PaneBuild).
                val staged = com.morivia.tv.design.paneRow() ?: return@forEach
                Row(staged.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    row.forEach { t ->
                        ThemeTile(
                            theme = t,
                            width = tile,
                            selected = t == active,
                            // Only a press changes the theme: resting on a colour shows nothing new.
                            onFocused = { },
                            onClick = {
                                // The new app icon may make the system rebuild the page: then this colour has focus again.
                                SettingsFocus.returnTo = SettingsFocus.last
                                SettingsFocus.returnBy = android.os.SystemClock.uptimeMillis() + 3_000
                                graph.setActiveTheme(t)
                                graph.previewTheme = null
                            },
                        )
                    }
                    // A shorter last row keeps the same spacing as the rows above it.
                    repeat(columns - row.size) { Spacer(Modifier.width(tile)) }
                }
            }
        }
        }
        Spacer(Modifier.height(24.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            HomeLayoutRow()
            SettingToggle(
                title = stringResource(R.string.appearance_black_background),
                subtitle = stringResource(R.string.appearance_black_background_sub),
                default = d.blackBackground, checked = settings.blackBackground,
                onChange = settings::changeBlackBackground,
            )
            SettingToggle(
                title = stringResource(R.string.appearance_black_cards),
                subtitle = stringResource(R.string.appearance_black_cards_sub),
                default = d.blackCards, checked = settings.blackCards,
                onChange = settings::changeBlackCards,
            )
            SettingToggle(
                title = stringResource(R.string.appearance_large_text),
                subtitle = stringResource(R.string.appearance_large_text_sub),
                default = d.largeText, checked = settings.largeText,
                onChange = settings::changeLargeText,
            )
            FontRow()
            SettingToggle(
                title = stringResource(R.string.appearance_icon_follows),
                subtitle = stringResource(R.string.appearance_icon_follows_sub),
                default = d.iconFollowsTheme, checked = settings.iconFollowsTheme,
                onChange = {
                    settings.changeIconFollowsTheme(it)
                    graph.refreshLauncherIcon()
                },
            )
            SettingToggle(
                title = stringResource(R.string.appearance_splash),
                subtitle = stringResource(R.string.appearance_splash_sub_profile),
                default = true,
                checked = com.morivia.tv.data.AppPrefs.startupSplash,
                onChange = com.morivia.tv.data.AppPrefs::changeStartupSplash,
            )
            SettingToggle(
                title = stringResource(R.string.app_remember_profile),
                subtitle = stringResource(R.string.app_remember_profile_sub),
                default = false,
                checked = com.morivia.tv.data.AppPrefs.rememberLastProfile,
                onChange = com.morivia.tv.data.AppPrefs::changeRememberLastProfile,
            )
            SettingToggle(
                title = stringResource(R.string.app_close_fully),
                subtitle = stringResource(R.string.app_close_fully_sub),
                default = false,
                checked = com.morivia.tv.data.AppPrefs.closeFully,
                onChange = com.morivia.tv.data.AppPrefs::changeCloseFully,
            )
            AppLanguageRow()
        }
    }
}

/** Appearance → Home layout (395): the names of the first-time page; in Appearance, so Essential has it too. */
@Composable
private fun HomeLayoutRow() {
    var open by remember { mutableStateOf(false) }
    SettingRow(
        stringResource(R.string.settings_home_layout),
        subtitle = homeLayoutName(com.morivia.tv.data.ExperienceStore.LAYOUT_CLASSIC),
        onClick = { open = true },
    )
    if (open) HomeLayoutDialog(onDismiss = { open = false })
}

/** Appearance → Font: Morivia's own pair, Plus Jakarta Sans everywhere, or the device's typeface. */
@Composable
private fun FontRow() {
    val settings = AppGraph.settings
    var open by remember { mutableStateOf(false) }
    val device = stringResource(R.string.appearance_font_device)
    val names = mapOf(
        ProfileSettings.FONT_MORIVIA to "Morivia",
        ProfileSettings.FONT_JAKARTA to "Plus Jakarta Sans",
        ProfileSettings.FONT_DEVICE to device,
    )
    SettingRow(
        stringResource(R.string.appearance_font),
        subtitle = names[settings.appFont] ?: "Morivia",
        isDefault = settings.appFont == ProfileSettings.FONT_MORIVIA,
        onClick = { open = true },
    )
    if (open) {
        ChoiceDialog(
            stringResource(R.string.appearance_font),
            names.map { (key, name) -> Choice(key, name) },
            settings.appFont,
            default = ProfileSettings.FONT_MORIVIA,
            onPick = { settings.changeAppFont(it); open = false },
            onDismiss = { open = false },
        )
    }
}

@Composable
private fun ThemeTile(theme: MoriviaTheme, width: androidx.compose.ui.unit.Dp, selected: Boolean, onFocused: () -> Unit, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val light = com.morivia.tv.design.focusLight(focused)
    val surfaces = LocalMoriviaSurfaces.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .width(width)
            .clip(shape)
            .drawBehind { drawRect(androidx.compose.ui.graphics.lerp(surfaces.cardRest, Color.White, light)) }
            .border(2.dp, if (selected && !focused) Color.White.copy(alpha = 0.6f) else Color.Transparent, shape)
            .settingsFocus("theme:" + theme.name)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(theme.swatch))
        Spacer(Modifier.height(8.dp))
        BasicText(
            theme.localName,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MoriviaText.Small.copy(
                color = androidx.compose.ui.graphics.lerp(MoriviaColors.TextSecondary, MoriviaColors.InkDark, light),
                textAlign = TextAlign.Center,
            ),
        )
    }
}

/** The 12 themes: two rows of six across the pane. */
private const val THEME_ROW = 6
private val THEME_TILE_MAX = 70.dp
private val THEME_GAP = 6.dp

/** How far the list of sections fades out under the Settings title. */
private val LIST_FADE = 40.dp

/**
 * How long the list of sections rests before the lit section is built: as long as the highlight takes to move, so
 * building the section (a few frames of work) never lands in the middle of a movement, and the old section has
 * faded out by then.
 */
private const val SECTION_SETTLE_MS = RAIL_MS.toLong()

/** How long after the page opens the logos and Advanced's files are read in the background. */
private const val ADVANCED_WARM_MS = 1_000L

/** How long Sync now says "Synced just now" after a press. */
private const val SYNC_JUST_NOW_MS = 3_000L
/** A press this soon after the last sync says "Synced just now" instead of asking the server again. */
private const val SYNC_JUST_NOW_WITHIN_MS = 60_000L
