package com.morivia.tv.main

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.ExperienceStore
import com.morivia.tv.data.Languages
import com.morivia.tv.data.ProfileSettings
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.LocalMoriviaTheme
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaIcons
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.SettingToggle

/** Settings → Experience: Essential or Advanced. */
@Composable
internal fun ExperiencePane() {
    val store = AppGraph.experience
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PaneTitle(stringResource(R.string.settings_experience))
        BasicText(stringResource(R.string.experience_pane_intro), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
        Spacer(Modifier.height(4.dp))
        SettingRow(
            stringResource(R.string.experience_essential),
            subtitle = stringResource(R.string.experience_essential_sub),
            onClick = { store.choose(ExperienceStore.ESSENTIAL) },
        ) { focused -> if (store.essential) Tick(focused) }
        SettingRow(
            stringResource(R.string.experience_advanced),
            subtitle = stringResource(R.string.experience_advanced_sub),
            onClick = { store.choose(ExperienceStore.ADVANCED) },
        ) { focused -> if (!store.essential) Tick(focused) }
    }
}

@Composable
private fun Tick(focused: Boolean) {
    Image(MoriviaIcons.Check, contentDescription = null, modifier = Modifier.size(22.dp), colorFilter = ColorFilter.tint(if (focused) MoriviaColors.InkDark else Color.White))
}

/** Shown once, before Home, until an experience is chosen. Essential continues with a short setup. */
@Composable
fun ExperienceSetup() {
    var step by rememberSaveable { mutableIntStateOf(0) }
    val theme = AppGraph.profiles.active?.theme ?: LocalMoriviaTheme.current

    fun finish() {
        AppGraph.experience.choose(ExperienceStore.ESSENTIAL)
    }
    BackHandler(enabled = step > 0) { step -= 1 }
    // After Who's watching the pages are the app's own grey or black, without the theme's light.
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
        key(step) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 48.dp, vertical = 40.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                when (step) {
                    0 -> ChooseStep(
                        onEssential = { step = 1 },
                        onAdvanced = { AppGraph.experience.choose(ExperienceStore.ADVANCED) },
                    )
                    1 -> PlaybackStep { step = 2 }
                    2 -> LanguageStep { step = 3 }
                    else -> AddonStep(
                        onAddons = {
                            AppGraph.settingsSection = "CONTENT"
                            AppGraph.settingsIntoPane = true
                            AppGraph.mainTab = MainTab.SETTINGS.name
                            finish()
                        },
                        onLater = { finish() },
                    )
                }
            }
        }
    }
}

@Composable
private fun StepHeading(title: String, subtitle: String) {
    BasicText(title, style = MoriviaText.Display.copy(color = Color.White, textAlign = TextAlign.Center))
    Spacer(Modifier.height(8.dp))
    BasicText(subtitle, style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary, textAlign = TextAlign.Center))
    Spacer(Modifier.height(28.dp))
}

@Composable
private fun ChooseStep(onEssential: () -> Unit, onAdvanced: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    StepHeading(stringResource(R.string.experience_title), stringResource(R.string.experience_subtitle))
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        ChoiceCard(
            stringResource(R.string.experience_essential),
            stringResource(R.string.experience_essential_sub),
            Modifier.focusRequester(first),
            onEssential,
        )
        ChoiceCard(stringResource(R.string.experience_advanced), stringResource(R.string.experience_advanced_sub), Modifier, onAdvanced)
    }
}

@Composable
private fun ChoiceCard(title: String, text: String, modifier: Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier
            .size(width = 300.dp, height = 190.dp)
            .clip(shape)
            .background(if (focused) MoriviaColors.GlassFocus else MoriviaColors.GlassButton)
            .border(2.dp, if (focused) Color.White else Color.Transparent, shape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(24.dp),
    ) {
        Column(Modifier.align(Alignment.CenterStart)) {
            BasicText(title, style = MoriviaText.Title.copy(color = Color.White))
            Spacer(Modifier.height(10.dp))
            BasicText(text, style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        }
    }
}

@Composable
private fun PlaybackStep(onNext: () -> Unit) {
    val s = AppGraph.settings
    val d = AppGraph.defaults
    val first = remember { FocusRequester() }
    var consent by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    StepHeading(stringResource(R.string.setup_playback_title), stringResource(R.string.setup_playback_sub))
    Column(Modifier.width(560.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val manual = s.autoplay == ProfileSettings.AUTOPLAY_MANUAL
        SettingRow(
            stringResource(R.string.playback_autoplay),
            subtitle = stringResource(if (manual) R.string.playback_autoplay_manual else R.string.playback_autoplay_first),
            isDefault = manual,
            modifier = Modifier.focusRequester(first),
            onClick = { s.changeAutoplay(if (manual) ProfileSettings.AUTOPLAY_FIRST else ProfileSettings.AUTOPLAY_MANUAL, s.autoplayRegex) },
        )
        SettingToggle(stringResource(R.string.playback_next_episode), default = d.autoplayNext, checked = s.autoplayNext, onChange = s::changeAutoplayNext)
        SettingToggle(
            stringResource(R.string.playback_p2p),
            subtitle = stringResource(R.string.playback_p2p_sub),
            default = d.p2pAllowed,
            checked = s.p2pAllowed,
            onChange = { on -> if (on) consent = true else s.changeP2pAllowed(false) },
        )
    }
    Spacer(Modifier.height(24.dp))
    CapsuleButton(stringResource(R.string.setup_continue), onClick = onNext, primary = true)
    if (consent) {
        P2pConsentDialog(onAllow = { consent = false; s.changeP2pAllowed(true) }, onDismiss = { consent = false })
    }
}

@Composable
private fun LanguageStep(onNext: () -> Unit) {
    val s = AppGraph.settings
    val d = AppGraph.defaults
    val first = remember { FocusRequester() }
    var choosing by remember { mutableStateOf<Boolean?>(null) }
    val unknown = stringResource(R.string.player_unknown_language)
    val auto = stringResource(R.string.playback_language_auto)
    val off = stringResource(R.string.player_off)
    val device = stringResource(R.string.playback_language_device)
    fun label(code: String) = when (code) {
        ProfileSettings.LANGUAGE_AUTO -> auto
        ProfileSettings.LANGUAGE_OFF -> off
        ProfileSettings.LANGUAGE_DEVICE -> device
        else -> Languages.name(code, unknown)
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    StepHeading(stringResource(R.string.setup_language_title), stringResource(R.string.setup_language_sub))
    Column(Modifier.width(560.dp).heightIn(min = 140.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingRow(stringResource(R.string.player_subtitles), subtitle = label(s.subtitleLanguage), isDefault = s.subtitleLanguage == d.subtitleLanguage, modifier = Modifier.focusRequester(first), onClick = { choosing = true })
        SettingRow(stringResource(R.string.player_audio), subtitle = label(s.audioLanguage), isDefault = s.audioLanguage == d.audioLanguage, onClick = { choosing = false })
    }
    Spacer(Modifier.height(24.dp))
    CapsuleButton(stringResource(R.string.setup_continue), onClick = onNext, primary = true)
    choosing?.let { subtitles ->
        val codes = if (subtitles) {
            listOf(ProfileSettings.LANGUAGE_AUTO, ProfileSettings.LANGUAGE_OFF, ProfileSettings.LANGUAGE_DEVICE)
        } else {
            listOf(ProfileSettings.LANGUAGE_AUTO, ProfileSettings.LANGUAGE_DEVICE)
        }
        ChoiceDialog(
            stringResource(if (subtitles) R.string.player_subtitles else R.string.player_audio),
            codes.map { Choice(it, label(it)) } + languageChoices(label("und")),
            if (subtitles) s.subtitleLanguage else s.audioLanguage,
            default = if (subtitles) d.subtitleLanguage else d.audioLanguage,
            onPick = {
                if (subtitles) s.changeSubtitleLanguage(it) else s.changeAudioLanguage(it)
                choosing = null
            },
            onDismiss = { choosing = null },
        )
    }
}

@Composable
private fun AddonStep(onAddons: () -> Unit, onLater: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    StepHeading(stringResource(R.string.setup_addon_title), stringResource(R.string.setup_addon_sub))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CapsuleButton(stringResource(R.string.setup_addon_open), onClick = onAddons, primary = true, modifier = Modifier.focusRequester(first))
        CapsuleButton(stringResource(R.string.setup_addon_later), onClick = onLater)
    }
}
