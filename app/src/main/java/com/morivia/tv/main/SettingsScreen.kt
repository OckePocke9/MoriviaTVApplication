package com.morivia.tv.main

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

    // Each section opens at its top.
    val paneScroll = key(current) { rememberScrollState() }
    // Right from the list goes back to the setting that was left, or to the section's first one, not to whatever
    // happens to be level with it.
    // A dialog is a window of its own; when it closes, focus goes back to the setting that opened it, not to the list.
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var paneWhenLeft by remember { mutableStateOf(false) }
    LaunchedEffect(windowFocused) {
        if (!windowFocused) paneWhenLeft = inPane
        else if (paneWhenLeft) {
            paneWhenLeft = false
            runCatching { pane.requestFocus() }
        }
    }
    Row(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .width(260.dp)
                .fillMaxHeight()
                // Coming in from the rail always lands on the open section.
                .focusProperties { onEnter = { runCatching { requesters.getValue(current).requestFocus() } } }
                .focusGroup()
                .padding(start = 32.dp, end = 12.dp, top = 36.dp),
        ) {
            // The title stays put; only the list of sections scrolls.
            BasicText(stringResource(R.string.tab_settings), style = MoriviaText.Display.copy(color = Color.White))
            Spacer(Modifier.height(18.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 36.dp)) {
                sections.groupBy { it.group }.forEach { (group, items) ->
                    BasicText(
                        stringResource(group.titleRes),
                        style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary, letterSpacing = 0.6.sp),
                        modifier = Modifier.padding(start = 14.dp, top = 14.dp, bottom = 6.dp),
                    )
                    items.forEach { section ->
                        SectionItem(
                            title = stringResource(section.titleRes),
                            modifier = Modifier.focusRequester(requesters.getValue(section)).focusProperties { right = pane },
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
                .padding(start = 24.dp, end = 48.dp, top = 36.dp, bottom = 48.dp),
        ) {
            when (current) {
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

@Composable
private fun SectionItem(title: String, modifier: Modifier, selected: Boolean, onFocused: () -> Unit) {
    val theme = LocalMoriviaTheme.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(shape)
            .background(
                when {
                    focused -> Color.White
                    selected -> MoriviaColors.GlassButton
                    else -> Color.Transparent
                },
            )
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
                color = when {
                    focused -> MoriviaColors.InkDark
                    selected -> if (theme.isLight) Color.White else theme.accent
                    else -> MoriviaColors.TextSecondary
                },
            ),
        )
    }
}

@Composable
internal fun PaneTitle(text: String) {
    BasicText(text, style = MoriviaText.Title.copy(color = Color.White))
    Spacer(Modifier.height(18.dp))
}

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
        Spacer(Modifier.height(20.dp))
        if (!guest) {
            val sync = graph.sync
            androidx.compose.runtime.LaunchedEffect(graph.profiles.activeId) { sync.showProfile() }
            SettingRow(
                title = stringResource(R.string.sync_now),
                subtitle = when {
                    sync.syncing -> stringResource(R.string.sync_running)
                    sync.failed -> stringResource(R.string.sync_failed)
                    sync.lastSynced > 0 -> stringResource(
                        R.string.sync_last,
                        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(sync.lastSynced)),
                    )
                    else -> stringResource(R.string.sync_what)
                },
                onClick = { sync.pull(force = true) },
            )
            Spacer(Modifier.height(10.dp))
        }
        // Only the first profile signs the app out of the account (or, as a guest, into one).
        if (graph.profiles.activeId == null || graph.profiles.activeId != graph.profiles.primaryId) return@Column
        // A guest who signs out takes everything saved on this TV along, so that is asked first.
        var ask by remember { mutableStateOf(false) }
        // A guest can move to an account from here, as from the start menu.
        var askSignIn by remember { mutableStateOf(false) }
        if (guest) {
            SettingRow(title = stringResource(R.string.account_sign_in), onClick = { askSignIn = true })
            Spacer(Modifier.height(10.dp))
        }
        if (askSignIn) {
            com.morivia.tv.design.ChoiceDialog(
                title = stringResource(R.string.guest_sign_in_title),
                choices = listOf(
                    com.morivia.tv.design.Choice("cancel", stringResource(R.string.editor_cancel)),
                    com.morivia.tv.design.Choice("in", stringResource(R.string.account_sign_in)),
                ),
                selected = "cancel",
                mark = false,
                onDismiss = { askSignIn = false },
                onPick = { picked ->
                    askSignIn = false
                    if (picked == "in") graph.signOut(toSignIn = true)
                },
            )
        }
        SettingRow(title = stringResource(R.string.settings_sign_out), onClick = { if (guest) ask = true else graph.signOut() })
        if (ask) {
            com.morivia.tv.design.ChoiceDialog(
                title = stringResource(R.string.guest_sign_out_title),
                choices = listOf(
                    com.morivia.tv.design.Choice("cancel", stringResource(R.string.editor_cancel)),
                    com.morivia.tv.design.Choice("out", stringResource(R.string.settings_sign_out)),
                ),
                selected = "cancel",
                mark = false,
                onDismiss = { ask = false },
                onPick = { picked ->
                    ask = false
                    if (picked == "out") graph.signOut()
                },
            )
        }
    }
}

@Composable
private fun ProfilesPane() {
    val graph = AppGraph
    val store = graph.profiles
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PaneTitle(stringResource(R.string.settings_profiles))
        store.profiles.forEach { profile ->
            val details = buildList {
                if (profile.locked) add(stringResource(R.string.settings_locked))
                add(profile.theme.displayName)
            }.joinToString(" · ")
            SettingRow(
                title = profile.name,
                subtitle = details,
                onClick = { graph.screen = Screen.ProfileEditor(profile.id, fromSettings = true) },
            ) { focused ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BasicText(
                        stringResource(R.string.settings_edit),
                        style = MoriviaText.Small.copy(color = if (focused) MoriviaColors.InkDark else MoriviaColors.TextSecondary),
                    )
                    Spacer(Modifier.width(14.dp))
                    ProfileAvatar(profile.theme, profile.initial, 36.dp, profile.avatar)
                }
            }
        }
        if (store.profiles.size < MAX_PROFILES) {
            SettingRow(
                title = stringResource(R.string.settings_add_profile),
                onClick = { graph.screen = Screen.ProfileEditor(null, fromSettings = true) },
            )
        }
        SettingRow(
            title = stringResource(R.string.settings_switch_profile),
            onClick = { graph.screen = Screen.WhoIsWatching },
        )
    }
}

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
    val shown = graph.previewTheme ?: active

    // Leaving Appearance always ends a preview.
    DisposableEffect(Unit) { onDispose { graph.previewTheme = null } }

    Column(Modifier.fillMaxWidth()) {
        PaneTitle(stringResource(R.string.settings_appearance))
        BasicText(stringResource(R.string.appearance_theme), style = MoriviaText.RowTitle.copy(color = Color.White))
        Spacer(Modifier.height(14.dp))
        Column(
            Modifier.onFocusChanged { if (!it.hasFocus) graph.previewTheme = null },
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MoriviaTheme.entries.chunked(7).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { t ->
                        ThemeTile(
                            theme = t,
                            selected = t == active,
                            // Only a press changes the theme: resting on a colour shows nothing new.
                            onFocused = { },
                            onClick = {
                                graph.setActiveTheme(t)
                                graph.previewTheme = null
                            },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText(shown.displayName, style = MoriviaText.Body.copy(color = Color.White))
        }
        Spacer(Modifier.height(24.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                subtitle = stringResource(R.string.appearance_splash_sub),
                default = true,
                checked = com.morivia.tv.data.AppPrefs.startupSplash,
                onChange = com.morivia.tv.data.AppPrefs::changeStartupSplash,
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
private fun ThemeTile(theme: MoriviaTheme, selected: Boolean, onFocused: () -> Unit, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val surfaces = LocalMoriviaSurfaces.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .width(70.dp)
            .clip(shape)
            .background(if (focused) Color.White else surfaces.cardRest)
            .border(2.dp, if (selected && !focused) Color.White.copy(alpha = 0.6f) else Color.Transparent, shape)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // The ring keeps the white dot visible on the white focused tile.
        Box(
            Modifier.size(36.dp).clip(CircleShape).background(theme.swatch)
                .border(1.dp, if (focused && theme.isLight) MoriviaColors.InkDark.copy(alpha = 0.25f) else Color.Transparent, CircleShape),
        )
        Spacer(Modifier.height(8.dp))
        BasicText(
            theme.localName,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MoriviaText.Small.copy(
                color = if (focused) MoriviaColors.InkDark else MoriviaColors.TextSecondary,
                textAlign = TextAlign.Center,
            ),
        )
    }
}
