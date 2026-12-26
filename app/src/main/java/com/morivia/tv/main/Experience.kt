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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.animateFloat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
import com.morivia.tv.design.crossSteadily
import com.morivia.tv.design.wholeOnScreen
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.SettingToggle

/** Settings → Experience: Essential or Advanced. */
@Composable
internal fun ExperiencePane() {
    val store = AppGraph.experience
    // A press on the mode not in use asks first (394); the mode in use is chosen at once, as before.
    var asking by remember { mutableStateOf<String?>(null) }
    val pick: (String) -> Unit = { mode ->
        if ((mode == ExperienceStore.ESSENTIAL) == store.essential) store.choose(mode) else asking = mode
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PaneTitle(stringResource(R.string.settings_experience))
        BasicText(stringResource(R.string.experience_pane_intro), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
        Spacer(Modifier.height(4.dp))
        SettingRow(
            stringResource(R.string.experience_essential),
            subtitle = stringResource(R.string.experience_essential_sub),
            onClick = { pick(ExperienceStore.ESSENTIAL) },
        ) { focused -> if (store.essential) Tick(focused) }
        SettingRow(
            stringResource(R.string.experience_advanced),
            subtitle = stringResource(R.string.experience_advanced_sub),
            onClick = { pick(ExperienceStore.ADVANCED) },
        ) { focused -> if (!store.essential) Tick(focused) }
    }
    asking?.let { mode ->
        val name = stringResource(if (mode == ExperienceStore.ESSENTIAL) R.string.experience_essential else R.string.experience_advanced)
        ChoiceDialog(
            stringResource(R.string.experience_change_to, name),
            listOf(Choice(ASK_CANCEL, stringResource(R.string.editor_cancel)), Choice(ASK_CONTINUE, stringResource(R.string.account_continue))),
            ASK_CONTINUE,
            mark = false,
            dim = com.morivia.tv.design.DialogDim.Soft,
            drawnFirst = true,
            message = stringResource(R.string.experience_pane_intro),
            onPick = { picked -> asking = null; if (picked == ASK_CONTINUE) store.choose(mode) },
            onDismiss = { asking = null },
        )
    }
}

/** The two answers of the question before the mode changes (394). */
private const val ASK_CANCEL = "cancel"
private const val ASK_CONTINUE = "continue"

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
        com.morivia.tv.design.ScreenLeave.crossSteadily { AppGraph.experience.choose(mode) }
    }
    // Back goes one page back, from here to the page before the question (395). One handler for both pages, so a press
    // during a fade between them counts for the page that is coming.
    BackHandler { if (step == SetupStep.LAYOUT) step = SetupStep.CHOOSE else AppGraph.firstPagesBack() }
    // After Who's watching the pages are the app's own grey or black, without the theme's light.
    Box(Modifier.fillMaxSize()) {
        com.morivia.tv.design.SteadyCrossfade(step) { shown ->
            val later = rememberLaterNotice()
            // Under the page's own fade, so it goes with the page when the page is left (395).
            NoticePill(R.string.home_layout_later.takeIf { later.showing }, Modifier.fillMaxWidth().wrapContentWidth().padding(top = LATER_TOP))
            Column(
                Modifier.wholeOnScreen(SETUP_EDGE).fillMaxSize().padding(start = 48.dp, end = 48.dp, top = SETUP_TOP),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when (shown) {
                    SetupStep.CHOOSE -> ChooseStep(
                        onEssential = { picked = ExperienceStore.ESSENTIAL; step = SetupStep.LAYOUT },
                        onAdvanced = { picked = ExperienceStore.ADVANCED; step = SetupStep.LAYOUT },
                    )
                    SetupStep.LAYOUT -> LayoutStep(
                        later,
                        onContinue = {
                            AppGraph.experience.chooseHomeLayout(ExperienceStore.LAYOUT_CLASSIC)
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
/** Half of what stays free under the cards when long words in large text would take them past the screen's end. */
private val SETUP_EDGE = 14.dp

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
    val essentialText = stringResource(R.string.experience_essential_card)
    val advancedText = stringResource(R.string.experience_advanced_card)
    val lines = linesFor(listOf(essentialText, advancedText), CHOICE_CARD_WIDTH - CHOICE_CARD_EDGE * 2, CHOICE_CARD_LINES)
    // As tall as the taller one, whatever a language's script needs.
    Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        // The two cards' own texts (390), with room for the longest language, so both keep one size and stand still.
        ChoiceCard(stringResource(R.string.experience_essential), essentialText, Modifier.focusRequester(first).fillMaxHeight(), onEssential, lines = lines)
        ChoiceCard(stringResource(R.string.experience_advanced), advancedText, Modifier.focusRequester(second).fillMaxHeight(), onAdvanced, lines = lines)
    }
}

/** The most lines one of [texts] takes at [width] with the text size in use, and never fewer than [least] (395). */
@Composable
private fun linesFor(texts: List<String>, width: androidx.compose.ui.unit.Dp, least: Int): Int {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val style = MoriviaText.Body
    val room = with(androidx.compose.ui.platform.LocalDensity.current) { width.roundToPx() }
    return texts.maxOf { measurer.measure(it, style, constraints = androidx.compose.ui.unit.Constraints(maxWidth = room)).lineCount }.coerceAtLeast(least)
}

/**
 * One choice: its name and what it does, both always there and still (388). Focus only lights the card and edges it
 * in white; no text changes its look, size or place, and the two cards' texts start on the same line.
 */
@Composable
private fun ChoiceCard(title: String, text: String, modifier: Modifier, onClick: () -> Unit, width: androidx.compose.ui.unit.Dp = CHOICE_CARD_WIDTH, lines: Int = 3, leading: (@Composable () -> Unit)? = null) {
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
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(CHOICE_CARD_EDGE),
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
 * How Home looks (395): Classic, Grid and Modern side by side, each with a small picture of it that moves. Only Classic
 * can be chosen so far: it is in focus, and OK on it goes on to Home. OK on another chooses nothing and the page stays
 * as it is; [later] says for a moment that it comes in a later build.
 */
@Composable
private fun LayoutStep(later: LaterNotice, onContinue: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    StepHeading(stringResource(R.string.home_layout_title), stringResource(R.string.home_layout_sub))
    val lines = linesFor(ExperienceStore.LAYOUTS.map { homeLayoutLine(it) }, LAYOUT_CARD_WIDTH - LAYOUT_CARD_EDGE * 2, LAYOUT_CARD_LINES)
    // The three cards are as tall as the tallest, whatever a language's script needs.
    Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(LAYOUT_CARD_GAP)) {
        ExperienceStore.LAYOUTS.forEachIndexed { i, layout ->
            LayoutCard(layout, lines, (if (i == 0) Modifier.focusRequester(first) else Modifier).fillMaxHeight()) {
                if (ExperienceStore.canChoose(layout)) onContinue() else later.press()
            }
        }
    }
}

/** The message for a layout that comes later (395): there for a moment after OK; pressed again it only stays longer. */
@androidx.compose.runtime.Stable
private class LaterNotice {
    var presses by mutableIntStateOf(0)
        private set
    var showing by mutableStateOf(false)

    fun press() { presses++ }
}

@Composable
private fun rememberLaterNotice(): LaterNotice {
    val later = remember { LaterNotice() }
    LaunchedEffect(later.presses) {
        if (later.presses == 0) return@LaunchedEffect
        later.showing = true
        kotlinx.coroutines.delay(LATER_SHOWN_MS)
        later.showing = false
    }
    return later
}

@Composable
internal fun homeLayoutName(layout: String): String = stringResource(
    when (layout) {
        ExperienceStore.LAYOUT_GRID -> R.string.home_layout_grid
        ExperienceStore.LAYOUT_MODERN -> R.string.home_layout_modern
        else -> R.string.home_layout_classic
    },
)

@Composable
private fun homeLayoutLine(layout: String): String = stringResource(
    when (layout) {
        ExperienceStore.LAYOUT_GRID -> R.string.home_layout_grid_sub
        ExperienceStore.LAYOUT_MODERN -> R.string.home_layout_modern_sub
        else -> R.string.home_layout_classic_sub
    },
)

/**
 * One layout: its moving picture, its name and its line, always there and still (as the Essential and Advanced cards):
 * focus only lights the card and edges it in white, and every card keeps room for the longest language.
 */
@Composable
private fun LayoutCard(layout: String, lines: Int, modifier: Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(20.dp)
    val light = com.morivia.tv.design.focusLight(focused)
    val open = ExperienceStore.canChoose(layout)
    val comesLater = stringResource(R.string.home_layout_later)
    Column(
        modifier
            .width(LAYOUT_CARD_WIDTH)
            .clip(shape)
            .background(androidx.compose.ui.graphics.lerp(MoriviaColors.GlassButton, MoriviaColors.GlassFocus, light))
            .border(2.dp, Color.White.copy(alpha = light), shape)
            .semantics { if (open) selected = true else stateDescription = comesLater }
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(LAYOUT_CARD_EDGE),
    ) {
        HomeLayoutPreview(layout, Modifier.fillMaxWidth().height(LAYOUT_PREVIEW_HEIGHT))
        Spacer(Modifier.height(16.dp))
        BasicText(homeLayoutName(layout), style = MoriviaText.Title.copy(color = Color.White), maxLines = 1)
        Spacer(Modifier.height(8.dp))
        BasicText(homeLayoutLine(layout), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary), minLines = lines, maxLines = lines)
    }
}

/**
 * Appearance → Home layout (395): the same three names and the same rule as on the first-time page. Classic is chosen;
 * OK on Grid or Modern changes nothing and the line kept free at the bottom says for a moment that it comes later.
 */
@Composable
internal fun HomeLayoutDialog(onDismiss: () -> Unit) {
    val first = remember { FocusRequester() }
    val later = rememberLaterNotice()
    com.morivia.tv.design.MoriviaDialog(onDismiss = onDismiss, width = 560.dp, dim = com.morivia.tv.design.DialogDim.Soft, drawnFirst = true) {
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        val close = com.morivia.tv.design.LocalDialogClose.current
        BasicText(stringResource(R.string.settings_home_layout), style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(18.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ExperienceStore.LAYOUTS.forEachIndexed { i, layout ->
                val open = ExperienceStore.canChoose(layout)
                com.morivia.tv.design.ChoiceRow(
                    Choice(layout, homeLayoutName(layout)),
                    chosen = open,
                    modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
                    onClick = {
                        if (open) close { AppGraph.experience.chooseHomeLayout(layout); onDismiss() } else later.press()
                    },
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        val words = stringResource(R.string.home_layout_later)
        val style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary)
        Box(Modifier.padding(horizontal = 20.dp)) {
            // The line's room, always there, so nothing in the card moves as the words come and go.
            BasicText(words, style = style, modifier = Modifier.alpha(0f).clearAndSetSemantics { })
            androidx.compose.animation.AnimatedVisibility(
                later.showing,
                enter = androidx.compose.animation.fadeIn(com.morivia.tv.design.railMotion()),
                exit = androidx.compose.animation.fadeOut(com.morivia.tv.design.railMotion()),
            ) {
                BasicText(words, style = style, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
    }
}

/**
 * A small picture of a layout that moves on its own, slowly and evenly: Classic's focus steps along a row under the
 * featured title, Grid's cards glide up under a category name that stays, and Modern's row slides under the large
 * picture of the title in focus, which changes with it. Drawn in one canvas, so a frame of it costs next to nothing.
 */
@Composable
private fun HomeLayoutPreview(layout: String, modifier: Modifier) {
    val accent = LocalMoriviaTheme.current.accent
    val still = AppGraph.settings.reduceMotion
    val clock = androidx.compose.animation.core.rememberInfiniteTransition(label = "layoutPreview")
    val cycle by clock.animateFloat(
        0f, 1f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(PREVIEW_CYCLE_MS, easing = androidx.compose.animation.core.LinearEasing)),
        label = "layoutPreviewCycle",
    )
    // Home is mirrored on a right-to-left TV, and so are its small pictures.
    val mirrored = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val facing = if (mirrored) Modifier.graphicsLayer { scaleX = -1f } else Modifier
    androidx.compose.foundation.Canvas(modifier.then(facing).clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.35f))) {
        val t = if (still) 0f else cycle
        when (layout) {
            ExperienceStore.LAYOUT_GRID -> drawGridPreview(t, accent)
            ExperienceStore.LAYOUT_MODERN -> drawModernPreview(t, accent)
            else -> drawClassicPreview(t, accent)
        }
    }
}

/** Where along four even steps the preview is: the step, and how far into its glide (eased), 0 to 1. */
private fun previewStep(t: Float, steps: Int): Pair<Int, Float> {
    val x = t * steps
    val step = x.toInt().coerceAtMost(steps - 1)
    // Each step rests, then glides in its last third.
    val inStep = ((x - step - 0.66f) / 0.34f).coerceIn(0f, 1f)
    return step to androidx.compose.animation.core.FastOutSlowInEasing.transform(inStep)
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.railDots(h: Float, rail: Float) {
    for (i in 0 until 5) drawCircle(Color.White.copy(alpha = 0.35f), radius = 1.6f * density, center = androidx.compose.ui.geometry.Offset(rail / 2, h * (0.2f + i * 0.14f)))
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawClassicPreview(t: Float, accent: Color) {
    val w = size.width
    val h = size.height
    val r = androidx.compose.ui.geometry.CornerRadius(3f * density)
    val rail = w * 0.08f
    railDots(h, rail)
    val left = rail
    val heroTop = h * 0.07f
    val heroH = h * 0.42f
    drawRoundRect(
        androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color.White.copy(alpha = 0.06f), accent.copy(alpha = 0.55f))),
        topLeft = androidx.compose.ui.geometry.Offset(left, heroTop),
        size = androidx.compose.ui.geometry.Size(w - left - w * 0.04f, heroH),
        cornerRadius = r,
    )
    drawRoundRect(Color.White.copy(alpha = 0.8f), topLeft = androidx.compose.ui.geometry.Offset(left + w * 0.04f, heroTop + heroH * 0.34f), size = androidx.compose.ui.geometry.Size(w * 0.26f, heroH * 0.12f), cornerRadius = r)
    drawRoundRect(Color.White.copy(alpha = 0.35f), topLeft = androidx.compose.ui.geometry.Offset(left + w * 0.04f, heroTop + heroH * 0.55f), size = androidx.compose.ui.geometry.Size(w * 0.36f, heroH * 0.08f), cornerRadius = r)
    // Two rows of posters; focus steps along the first.
    val (step, glide) = previewStep(t, 4)
    val rowTop = heroTop + heroH + h * 0.07f
    val posterW = (w - left - w * 0.04f) / 6.4f
    val posterH = h * 0.18f
    val gap = posterW * 0.07f
    for (row in 0 until 2) {
        val y = rowTop + row * (posterH + h * 0.05f)
        drawRoundRect(Color.White.copy(alpha = 0.3f), topLeft = androidx.compose.ui.geometry.Offset(left, y - h * 0.035f), size = androidx.compose.ui.geometry.Size(w * 0.12f, h * 0.018f), cornerRadius = r)
        for (i in 0 until 6) {
            drawRoundRect(
                Color.White.copy(alpha = if (row == 0) 0.22f else 0.14f),
                topLeft = androidx.compose.ui.geometry.Offset(left + i * (posterW + gap), y),
                size = androidx.compose.ui.geometry.Size(posterW, posterH),
                cornerRadius = r,
            )
        }
    }
    // The last step glides back to the first card, so the round starts again without a jump.
    val fx = left + (if (step == 3) 3f * (1f - glide) else step + glide) * (posterW + gap)
    drawRoundRect(Color.White, topLeft = androidx.compose.ui.geometry.Offset(fx, rowTop), size = androidx.compose.ui.geometry.Size(posterW, posterH), cornerRadius = r, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5f * density))
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawGridPreview(t: Float, accent: Color) {
    val w = size.width
    val h = size.height
    val r = androidx.compose.ui.geometry.CornerRadius(3f * density)
    val rail = w * 0.08f
    railDots(h, rail)
    val left = rail
    val top = h * 0.2f
    val cols = 6
    val gap = w * 0.02f
    val posterW = (w - left - w * 0.04f - gap * (cols - 1)) / cols
    val posterH = posterW * 1.45f
    val rowStep = posterH + gap
    // The cards glide up one row per step, under the category name, which stays at the top.
    val (step, glide) = previewStep(t, 4)
    val scroll = (step + glide) * rowStep
    clipRect(top = top - gap * 0.5f) {
        for (row in 0 until 8) {
            val y = top + row * rowStep - (scroll % (rowStep * 4))
            for (i in 0 until cols) {
                drawRoundRect(
                    Color.White.copy(alpha = if (row % 4 == 0) 0.24f else 0.16f),
                    topLeft = androidx.compose.ui.geometry.Offset(left + i * (posterW + gap), y),
                    size = androidx.compose.ui.geometry.Size(posterW, posterH),
                    cornerRadius = r,
                )
            }
        }
    }
    drawRoundRect(accent.copy(alpha = 0.8f), topLeft = androidx.compose.ui.geometry.Offset(left, h * 0.07f), size = androidx.compose.ui.geometry.Size(w * 0.2f, h * 0.06f), cornerRadius = r)
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawModernPreview(t: Float, accent: Color) {
    val w = size.width
    val h = size.height
    val r = androidx.compose.ui.geometry.CornerRadius(3f * density)
    val rail = w * 0.08f
    val left = rail
    val (step, glide) = previewStep(t, 4)
    // The large picture of the title in focus: its colour moves on with the row.
    val tint = listOf(accent, Color(0xFF8A5CF6), Color(0xFFE0784A), Color(0xFF3FA7D6))
    val from = tint[step % tint.size]
    val to = tint[(step + 1) % tint.size]
    val mix = androidx.compose.ui.graphics.lerp(from, to, glide)
    drawRect(
        androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0f), mix.copy(alpha = 0.6f)), startX = left, endX = w),
        topLeft = androidx.compose.ui.geometry.Offset(left, 0f),
        size = androidx.compose.ui.geometry.Size(w - left, h * 0.72f),
    )
    railDots(h, rail)
    drawRoundRect(Color.White.copy(alpha = 0.8f), topLeft = androidx.compose.ui.geometry.Offset(left + w * 0.04f, h * 0.26f), size = androidx.compose.ui.geometry.Size(w * 0.3f, h * 0.06f), cornerRadius = r)
    drawRoundRect(Color.White.copy(alpha = 0.35f), topLeft = androidx.compose.ui.geometry.Offset(left + w * 0.04f, h * 0.36f), size = androidx.compose.ui.geometry.Size(w * 0.4f, h * 0.04f), cornerRadius = r)
    // One row under it, sliding a card along per step; the card in focus stays in the first place.
    val posterW = (w - left) / 5.2f
    val posterH = h * 0.22f
    val gap = posterW * 0.08f
    val y = h * 0.66f
    drawRoundRect(Color.White.copy(alpha = 0.3f), topLeft = androidx.compose.ui.geometry.Offset(left + w * 0.04f, y - h * 0.05f), size = androidx.compose.ui.geometry.Size(w * 0.14f, h * 0.025f), cornerRadius = r)
    val shift = glide * (posterW + gap)
    clipRect(left = left) {
        for (i in 0 until 7) {
            drawRoundRect(
                Color.White.copy(alpha = 0.22f),
                topLeft = androidx.compose.ui.geometry.Offset(left + w * 0.04f + i * (posterW + gap) - shift, y),
                size = androidx.compose.ui.geometry.Size(posterW, posterH),
                cornerRadius = r,
            )
        }
    }
    drawRoundRect(Color.White, topLeft = androidx.compose.ui.geometry.Offset(left + w * 0.04f, y), size = androidx.compose.ui.geometry.Size(posterW, posterH), cornerRadius = r, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5f * density))
}

private val LAYOUT_CARD_WIDTH = 272.dp
private val LAYOUT_CARD_EDGE = 20.dp
private val LAYOUT_CARD_GAP = 24.dp
private val LAYOUT_PREVIEW_HEIGHT = 122.dp
/** Lines kept for each layout's line (390): as many as the longest language takes, so the cards stand still. */
private const val LAYOUT_CARD_LINES = 3
/** One round of a preview's four steps. */
private const val PREVIEW_CYCLE_MS = 6400
/** How long the message for a later layout stays, as the app's other short messages. */
private const val LATER_SHOWN_MS = 3_500L
/** Where that message stands on the choice page, from the top: in the empty room over the heading. */
private val LATER_TOP = 48.dp

/** Lines kept on the Essential and Advanced cards (390): as many as the longest language takes. */
private const val CHOICE_CARD_LINES = 5
private val CHOICE_CARD_WIDTH = 300.dp
private val CHOICE_CARD_EDGE = 24.dp
