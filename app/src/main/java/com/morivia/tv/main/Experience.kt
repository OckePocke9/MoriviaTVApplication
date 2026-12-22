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
import kotlinx.coroutines.launch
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

/**
 * Shown once, before Home, until an experience is chosen: only Essential or Advanced (Oscar, build
 * 376). Either choice goes on to Home. Playback and languages keep their defaults (show the source list, next episode
 * on, torrents off, English subtitles and sound) and are changed in Settings > Playback.
 */
@Composable
fun ExperienceSetup() {
    // After Who's watching the pages are the app's own grey or black, without the theme's light.
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 48.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            // Essential for a profile without any add-on leads to setting one up first (383).
            var addonStep by remember { mutableStateOf(false) }
            androidx.compose.animation.Crossfade(addonStep, animationSpec = com.morivia.tv.design.railMotion(), label = "experienceStep") { addons ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (addons) {
                        AddonStep(onDone = { AppGraph.experience.choose(ExperienceStore.ESSENTIAL) })
                    } else {
                        ChooseStep(
                            onEssential = {
                                if (AppGraph.addons.addons.isEmpty()) addonStep = true
                                else AppGraph.experience.choose(ExperienceStore.ESSENTIAL)
                            },
                            onAdvanced = { AppGraph.experience.choose(ExperienceStore.ADVANCED) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Set up add-ons (383): a profile without any add-on adds one by its address or from a phone, or goes on for now. No
 * add-on is suggested or put in by the app.
 */
@Composable
private fun AddonStep(onDone: () -> Unit) {
    val store = AppGraph.addons
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var typing by remember { mutableStateOf(false) }
    var phone by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val failed = stringResource(R.string.addons_install_failed)
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    BackHandler(enabled = !typing && !phone) { onDone() }
    StepHeading(stringResource(R.string.experience_addons_title), stringResource(R.string.experience_addons_sub))
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CapsuleButton(
            stringResource(R.string.experience_addons_address),
            onClick = { error = null; typing = true },
            modifier = Modifier.width(360.dp).focusRequester(first),
            height = 48.dp,
        )
        CapsuleButton(stringResource(R.string.experience_addons_phone), onClick = { phone = true }, modifier = Modifier.width(360.dp), height = 48.dp)
        // Once an add-on is here, the last button simply goes on.
        CapsuleButton(
            stringResource(if (store.addons.isEmpty()) R.string.experience_addons_later else R.string.account_continue),
            onClick = onDone,
            modifier = Modifier.width(360.dp),
            height = 48.dp,
            softText = true,
        )
    }
    Spacer(Modifier.height(16.dp))
    // Room kept for the count, so nothing moves when the first add-on comes.
    androidx.compose.animation.Crossfade(store.addons.size, animationSpec = com.morivia.tv.design.railMotion(), label = "addonCount") { n ->
        BasicText(
            if (n > 0) stringResource(R.string.experience_addons_count, n) else " ",
            style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary, textAlign = TextAlign.Center),
        )
    }
    if (typing) {
        com.morivia.tv.design.TextEntryDialog(
            title = stringResource(R.string.addons_install),
            message = stringResource(R.string.addons_install_message),
            hint = stringResource(R.string.addons_install_hint),
            confirmLabel = stringResource(R.string.addons_install_button),
            busy = busy,
            error = error,
            onConfirm = { url ->
                busy = true
                error = null
                scope.launch {
                    val result = runCatching { store.install(url, byUser = true) }
                    busy = false
                    if (result.isSuccess) {
                        typing = false
                        AppGraph.showNotice(R.string.addons_installed)
                    } else {
                        error = failed
                    }
                }
            },
            onDismiss = { typing = false },
        )
    }
    if (phone) PhoneDialog { phone = false }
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
    val second = remember { FocusRequester() }
    // A choice the profile has already is the one in focus (383).
    val advanced = remember { AppGraph.experience.mode == ExperienceStore.ADVANCED }
    LaunchedEffect(Unit) { runCatching { (if (advanced) second else first).requestFocus() } }
    StepHeading(stringResource(R.string.experience_title), stringResource(R.string.experience_subtitle))
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        ChoiceCard(
            stringResource(R.string.experience_essential),
            stringResource(R.string.experience_essential_sub),
            Modifier.focusRequester(first),
            onEssential,
        )
        ChoiceCard(stringResource(R.string.experience_advanced), stringResource(R.string.experience_advanced_sub), Modifier.focusRequester(second), onAdvanced)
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

