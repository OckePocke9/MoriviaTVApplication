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
 * Shown once, before Home, until an experience is chosen: Essential or Advanced (the owner, build 376), then how Home
 * looks (388). Add-ons are added in Settings by each profile (390: the Set up add-ons page is gone). Playback and languages keep their defaults
 * (show the source list, next episode on, torrents off, English subtitles and sound) and are changed in Settings.
 *
 * Every page here keeps its heading in one place at the top (388): one page fades into the next around it and nothing
 * moves, also when a keyboard comes up. The choice is kept once the last page is left, which then crosses softly into
 * Home under a picture of it.
 */
@Composable
fun ExperienceSetup() {
    var step by rememberSaveable { mutableStateOf(SetupStep.CHOOSE) }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val finish: () -> Unit = {
        val mode = picked ?: ExperienceStore.ADVANCED
        com.morivia.tv.design.ScreenLeave.run(cross = true) { AppGraph.experience.choose(mode) }
    }
    // After Who's watching the pages are the app's own grey or black, without the theme's light.
    Box(Modifier.fillMaxSize()) {
        androidx.compose.animation.Crossfade(step, animationSpec = com.morivia.tv.design.railMotion(), label = "experienceStep") { shown ->
            Column(
                Modifier.fillMaxSize().padding(start = 48.dp, end = 48.dp, top = SETUP_TOP),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when (shown) {
                    SetupStep.CHOOSE -> ChooseStep(
                        onEssential = { picked = ExperienceStore.ESSENTIAL; step = SetupStep.LAYOUT },
                        onAdvanced = { picked = ExperienceStore.ADVANCED; step = SetupStep.LAYOUT },
                    )
                    SetupStep.LAYOUT -> LayoutStep(
                        onBack = { step = SetupStep.CHOOSE },
                        onContinue = {
                            AppGraph.experience.chooseHomeLayout(ExperienceStore.LAYOUT_SPOTLIGHT)
                            // The last page (390): add-ons are added in Settings, for every profile alike.
                            finish()
                        },
                    )
                }
            }
        }
    }
}

/** The pages of [ExperienceSetup], in their order. */
private enum class SetupStep { CHOOSE, LAYOUT }

/** Where every heading of the first-time pages stands, from the top of the screen (388). */
private val SETUP_TOP = 130.dp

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
        // The two cards' own texts (390), with room for the longest language, so both keep one size and stand still.
        ChoiceCard(
            stringResource(R.string.experience_essential),
            stringResource(R.string.experience_essential_card),
            Modifier.focusRequester(first),
            onEssential,
            lines = CHOICE_CARD_LINES,
        )
        ChoiceCard(stringResource(R.string.experience_advanced), stringResource(R.string.experience_advanced_card), Modifier.focusRequester(second), onAdvanced, lines = CHOICE_CARD_LINES)
    }
}

/**
 * One choice: its name and what it does, both always there and still (388). Focus only lights the card and edges it
 * in white; no text changes its look, size or place, and the two cards' texts start on the same line.
 */
@Composable
private fun ChoiceCard(title: String, text: String, modifier: Modifier, onClick: () -> Unit, width: androidx.compose.ui.unit.Dp = 300.dp, lines: Int = 3, leading: (@Composable () -> Unit)? = null) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(20.dp)
    val light = com.morivia.tv.design.focusLight(focused)
    Box(
        modifier
            .width(width)
            .clip(shape)
            .background(androidx.compose.ui.graphics.lerp(MoriviaColors.GlassButton, MoriviaColors.GlassFocus, light))
            .border(2.dp, Color.White.copy(alpha = light), shape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(24.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(24.dp))
            }
            Column(Modifier.weight(1f)) {
                BasicText(title, style = MoriviaText.Title.copy(color = Color.White), maxLines = 1)
                Spacer(Modifier.height(10.dp))
                // Room kept for the longest language, so the cards keep one height and nothing moves.
                BasicText(text, style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary), minLines = lines, maxLines = lines)
            }
        }
    }
}

/**
 * How Home looks (388): one layout for now, today's Home, shown small and already chosen. More can be added as further
 * cards beside it; the choice is kept per profile.
 */
@Composable
private fun LayoutStep(onBack: () -> Unit, onContinue: () -> Unit) {
    val card = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { card.requestFocus() } }
    BackHandler(onBack = onBack)
    StepHeading(stringResource(R.string.home_layout_title), stringResource(R.string.home_layout_sub))
    ChoiceCard(
        stringResource(R.string.home_layout_spotlight),
        stringResource(R.string.home_layout_spotlight_sub),
        Modifier.focusRequester(card),
        onContinue,
        width = 624.dp,
        leading = { HomePreview(Modifier.size(width = 200.dp, height = 112.dp)) },
    )
    Spacer(Modifier.height(24.dp))
    CapsuleButton(stringResource(R.string.account_continue), onClick = onContinue, modifier = Modifier.width(360.dp), height = 48.dp)
}

/** Today's Home in small: the side menu, a large featured title in the theme's colour, and rows of posters under it. */
@Composable
private fun HomePreview(modifier: Modifier) {
    val accent = LocalMoriviaTheme.current.accent
    androidx.compose.foundation.Canvas(modifier.clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.35f))) {
        val w = size.width
        val h = size.height
        val r = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx())
        val rail = w * 0.08f
        // The side menu: a few dots.
        for (i in 0 until 6) drawCircle(Color.White.copy(alpha = 0.35f), radius = 2.dp.toPx(), center = androidx.compose.ui.geometry.Offset(rail / 2, h * (0.18f + i * 0.13f)))
        // The featured title.
        val heroTop = h * 0.08f
        val heroH = h * 0.46f
        drawRoundRect(
            androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color.White.copy(alpha = 0.06f), accent.copy(alpha = 0.55f))),
            topLeft = androidx.compose.ui.geometry.Offset(rail, heroTop),
            size = androidx.compose.ui.geometry.Size(w - rail - w * 0.04f, heroH),
            cornerRadius = r,
        )
        drawRoundRect(Color.White.copy(alpha = 0.8f), topLeft = androidx.compose.ui.geometry.Offset(rail + w * 0.04f, heroTop + heroH * 0.32f), size = androidx.compose.ui.geometry.Size(w * 0.26f, heroH * 0.12f), cornerRadius = r)
        drawRoundRect(Color.White.copy(alpha = 0.35f), topLeft = androidx.compose.ui.geometry.Offset(rail + w * 0.04f, heroTop + heroH * 0.52f), size = androidx.compose.ui.geometry.Size(w * 0.36f, heroH * 0.07f), cornerRadius = r)
        drawRoundRect(Color.White, topLeft = androidx.compose.ui.geometry.Offset(rail + w * 0.04f, heroTop + heroH * 0.7f), size = androidx.compose.ui.geometry.Size(w * 0.12f, heroH * 0.14f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(heroH * 0.07f))
        // Two rows of posters.
        val rowTop = heroTop + heroH + h * 0.06f
        val posterW = (w - rail - w * 0.04f) / 6.4f
        val posterH = h * 0.16f
        for (row in 0 until 2) for (i in 0 until 6) {
            drawRoundRect(
                Color.White.copy(alpha = if (row == 0) 0.22f else 0.14f),
                topLeft = androidx.compose.ui.geometry.Offset(rail + i * posterW * 1.07f, rowTop + row * (posterH + h * 0.04f)),
                size = androidx.compose.ui.geometry.Size(posterW, posterH),
                cornerRadius = r,
            )
        }
    }
}

/** Lines kept on the Essential and Advanced cards (390): as many as the longest language takes. */
private const val CHOICE_CARD_LINES = 5
