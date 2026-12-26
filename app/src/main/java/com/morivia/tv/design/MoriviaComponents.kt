package com.morivia.tv.design

import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.morivia.tv.R

/** Capsule button: glass at rest (or the accent for the main action), white with dark text in focus. */
@Composable
fun CapsuleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    height: Dp = 52.dp,
    /** New words fade in over the old ones and the button glides to its new width, instead of switching at once. */
    softText: Boolean = false,
    /** Words too long for the room left get smaller to fit instead of being cut; words that fit keep their size. */
    fit: Boolean = false,
    /** False: grey and dimmed, it cannot take focus and a press does nothing (394); the change glides. */
    enabled: Boolean = true,
) {
    val theme = LocalMoriviaTheme.current
    val shrink = if (fit) fitText(9.sp, MoriviaText.Button.fontSize) else null
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(50)
    val light = focusLight(focused)
    // The theme's colour glides with the light where the page asks for it (387).
    val accent = themeColor(theme.accent, "buttonAccent")
    val accentInk = themeColor(if (theme.isLight) MoriviaColors.InkDark else Color.White, "buttonInk")
    val lit = androidx.compose.ui.graphics.lerp(if (primary) accent else MoriviaColors.GlassButton, Color.White, light)
    val off by androidx.compose.animation.core.animateFloatAsState(if (enabled) 0f else 1f, railMotion(), label = "buttonOff")
    val fill = androidx.compose.ui.graphics.lerp(lit, MoriviaColors.GlassButton, off)
    val ink = androidx.compose.ui.graphics.lerp(if (primary) accentInk else Color.White, MoriviaColors.InkDark, light)
    val dim = if (off > 0f) Modifier.graphicsLayer { alpha = 1f - OFF_DIM * off } else Modifier
    if (softText) {
        Box(
            modifier = modifier
                .height(height)
                .clip(shape)
                .then(dim)
                .background(fill, shape)
                .clickable(enabled = enabled, interactionSource = interaction, indication = null, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
                .then(Modifier.animateContentSize(railMotion()))
                .padding(horizontal = 28.dp),
            contentAlignment = Alignment.Center,
        ) {
            androidx.compose.animation.Crossfade(text, animationSpec = railMotion(), label = "buttonText") { shown ->
                BasicText(shown, style = MoriviaText.Button.copy(color = ink, textAlign = TextAlign.Center), maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = shrink)
            }
        }
        return
    }
    Box(
        modifier = modifier
            .height(height)
            .clip(shape)
            .then(dim)
            .background(fill, shape)
            .clickable(enabled = enabled, interactionSource = interaction, indication = null, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(horizontal = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(text, style = MoriviaText.Button.copy(color = ink, textAlign = TextAlign.Center), maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = shrink)
    }
}

/** How much a button that is off is dimmed (394). */
private const val OFF_DIM = 0.5f

/** A round glass button with one icon; white with a dark icon in focus. */
@Composable
fun IconCapsule(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val light = focusLight(focused)
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(50))
            .drawBehind { drawRect(androidx.compose.ui.graphics.lerp(MoriviaColors.GlassButton, Color.White, light)) }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(size * 0.44f),
            colorFilter = ColorFilter.tint(androidx.compose.ui.graphics.lerp(Color.White, MoriviaColors.InkDark, light)),
        )
    }
}

/**
 * A title page's action: a round button that, in focus, widens into a pill with its name beside the icon. Each
 * pill is as wide as its own icon and name with even room on both sides, and only the one in focus is open. Play keeps the theme colour; the others light
 * up white, as the rest of the app does.
 */
@Composable
fun ActionBall(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
) {
    val theme = LocalMoriviaTheme.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val light = focusLight(focused)
    val fill = if (primary) theme.accent else androidx.compose.ui.graphics.lerp(MoriviaColors.GlassButton, Color.White, light)
    val ink = if (primary) (if (theme.isLight) MoriviaColors.InkDark else Color.White)
        else androidx.compose.ui.graphics.lerp(Color.White, MoriviaColors.InkDark, light)
    // The open pill's width: its icon and name with even room around them (a name too long for the widest pill
    // gets smaller instead).
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val openWidth = remember(label, density) {
        val name = measurer.measure(label, MoriviaText.Body, maxLines = 1, softWrap = false).size.width
        (ACTION_PAD * 2 + ACTION_ICON + ACTION_LABEL_GAP + with(density) { name.toDp() }).coerceIn(ACTION_SIZE, ACTION_MAX_WIDTH)
    }
    val width = androidx.compose.ui.unit.lerp(ACTION_SIZE, openWidth, light)
    Box(
        modifier
            .size(width = width, height = ACTION_SIZE)
            .clip(RoundedCornerShape(50))
            .drawBehind { drawRect(fill) }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        // Closed, the icon is in the middle of the circle; open, the icon and the name together stand in the middle
        // of the pill. They slide there with the pill as it widens (moved in layout only, so nothing is measured again).
        var labelWidth by remember { androidx.compose.runtime.mutableIntStateOf(0) }
        val iconStart: androidx.compose.ui.unit.Density.() -> Int = {
            val closed = ((ACTION_SIZE - ACTION_ICON) / 2).toPx()
            val group = ACTION_ICON.toPx() + ACTION_LABEL_GAP.toPx() + labelWidth
            val open = ((openWidth.toPx() - group) / 2).coerceAtLeast(closed)
            (closed + (open - closed) * light).toInt()
        }
        Image(
            icon,
            contentDescription = if (light > 0f) null else label,
            modifier = Modifier
                .offset { androidx.compose.ui.unit.IntOffset(iconStart(), 0) }
                .size(ACTION_ICON),
            colorFilter = ColorFilter.tint(ink),
        )
        if (light > 0f) {
            BasicText(
                label,
                maxLines = 1,
                softWrap = false,
                // A long name in some language gets smaller to fit the pill instead of being cut.
                autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(
                    minFontSize = 11.sp,
                    maxFontSize = MoriviaText.Body.fontSize,
                    stepSize = 0.5.sp,
                ),
                // Laid out once against the open pill, whatever width the pill has on its way there, so the name
                // keeps its size while the pill widens (the pill cuts off what does not fit yet).
                modifier = Modifier
                    .offset { androidx.compose.ui.unit.IntOffset(iconStart() + (ACTION_ICON + ACTION_LABEL_GAP).roundToPx(), 0) }
                    .wrapContentWidth(Alignment.Start, unbounded = true)
                    .widthIn(max = ACTION_MAX_WIDTH - ACTION_PAD * 2 - ACTION_ICON - ACTION_LABEL_GAP)
                    .onSizeChanged { labelWidth = it.width }
                    .graphicsLayer { alpha = light },
                style = MoriviaText.Body.copy(color = ink),
            )
        }
    }
}

/** A title page's round actions, closed and open. */
private val ACTION_SIZE = 58.dp
private val ACTION_ICON = 26.dp
private val ACTION_MAX_WIDTH = 240.dp
private val ACTION_PAD = 20.dp
private val ACTION_LABEL_GAP = 12.dp

/** Morivia's spinner: a short white arc turning over a faint ring. */
@Composable
fun MoriviaSpinner(modifier: Modifier = Modifier, color: Color = Color.White, size: Dp = 32.dp) {
    val transition = rememberInfiniteTransition(label = "spinner")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1000, easing = LinearEasing), RepeatMode.Restart),
        label = "angle",
    )
    Canvas(modifier.size(size)) {
        val stroke = 3.dp.toPx()
        drawCircle(color.copy(alpha = 0.22f), style = Stroke(stroke))
        drawArc(
            color = color,
            startAngle = angle - 90f,
            sweepAngle = 90f,
            useCenter = false,
            style = Stroke(stroke, cap = StrokeCap.Round),
        )
    }
}

/** The logo is the same size on the loading screen, the sign-in pages and Who's watching. */
val START_MARK_SIZE = 44.dp
val START_MARK_TEXT = 32.sp

/**
 * The Morivia wordmark: the M and "Morivia" in Plus Jakarta Sans Bold.
 * [onThemeColour] uses the white M (near-black on the White theme) for theme-coloured screens;
 * otherwise Original's coloured M is used, as everywhere else in the app.
 */
@Composable
fun MoriviaWordmark(
    modifier: Modifier = Modifier,
    markSize: Dp = 60.dp,
    textSize: TextUnit,
    onThemeColour: Boolean = false,
    theme: MoriviaTheme = LocalMoriviaTheme.current,
    /** The mark itself takes the theme's colours (Appearance: App icon follows theme). */
    markFollowsTheme: Boolean = false,
    /** The lettering's typeface; a screen that must never change mid-way passes the one it started with. */
    fontFamily: androidx.compose.ui.text.font.FontFamily = JakartaSans,
) {
    val ink = if (onThemeColour) theme.ink else Color.White
    // The modifier stays outside so start padding follows the screen's own direction.
    // The logo keeps its order in right-to-left languages.
    Box(modifier) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(markSize / 3)) {
            if (markFollowsTheme) {
                // A mark in the theme's colours glides to the next colour with the light behind it, never switching at once.
                androidx.compose.animation.Crossfade(
                    theme,
                    animationSpec = if (com.morivia.tv.AppGraph.settings.reduceMotion) androidx.compose.animation.core.snap()
                    else androidx.compose.animation.core.tween(480, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                    label = "mark colour",
                ) { shown -> MoriviaMark(size = markSize, onThemeColour = onThemeColour, theme = shown, followsTheme = true) }
            } else {
                MoriviaMark(size = markSize, onThemeColour = onThemeColour, theme = theme, followsTheme = markFollowsTheme)
            }
            BasicText(
                "Morivia",
                style = TextStyle(fontFamily = fontFamily, fontWeight = FontWeight.Bold, fontSize = textSize, color = ink),
            )
        }
        }
    }
}

/**
 * The mark's pictures, read once for the whole app. painterResource reads the large picture again each time the
 * mark switches between its plain and its theme-coloured look, which held up Who's watching for about 30 ms
 * on a TV streamer whenever focus moved between profiles of different colours.
 */
private val markPictures = java.util.concurrent.ConcurrentHashMap<Int, androidx.compose.ui.graphics.ImageBitmap>()

@Composable
private fun markPainter(id: Int): androidx.compose.ui.graphics.painter.Painter {
    val resources = androidx.compose.ui.platform.LocalResources.current
    val picture = markPictures.getOrPut(id) { androidx.compose.ui.graphics.ImageBitmap.imageResource(resources, id) }
    return androidx.compose.runtime.remember(picture) { androidx.compose.ui.graphics.painter.BitmapPainter(picture) }
}

@Composable
fun MoriviaMark(size: Dp, onThemeColour: Boolean, theme: MoriviaTheme = LocalMoriviaTheme.current, followsTheme: Boolean = false) {
    if (followsTheme && !onThemeColour && theme != MoriviaTheme.ORIGINAL) {
        // The white mark with its shading, coloured by the theme the way a profile's circle is.
        Image(
            painter = markPainter(R.drawable.morivia_mark_cutout),
            contentDescription = null,
            modifier = Modifier
                .size(size)
                .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(theme.avatarBrush, blendMode = androidx.compose.ui.graphics.BlendMode.Modulate)
                },
        )
    } else if (onThemeColour) {
        Image(
            painter = markPainter(R.drawable.morivia_mark_cutout),
            contentDescription = null,
            modifier = Modifier.size(size),
            colorFilter = if (theme.isLight) ColorFilter.tint(MoriviaColors.InkDark) else null,
        )
    } else {
        Image(markPainter(R.drawable.morivia_mark), contentDescription = null, modifier = Modifier.size(size))
    }
}

/** Reads the mark's pictures ahead, away from the screen's thread, so the first screen with the mark does not. */
fun warmMarkPictures(resources: android.content.res.Resources) {
    listOf(R.drawable.morivia_mark, R.drawable.morivia_mark_cutout).forEach { id ->
        runCatching { markPictures.getOrPut(id) { androidx.compose.ui.graphics.ImageBitmap.imageResource(resources, id) }.prepareToDraw() }
    }
}
