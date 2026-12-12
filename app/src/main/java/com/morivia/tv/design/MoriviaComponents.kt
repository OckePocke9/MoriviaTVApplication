package com.morivia.tv.design

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
) {
    val theme = LocalMoriviaTheme.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(50)
    val fill = when {
        focused -> Color.White
        primary -> theme.accent
        else -> MoriviaColors.GlassButton
    }
    val ink = when {
        focused -> MoriviaColors.InkDark
        primary && theme.isLight -> MoriviaColors.InkDark
        else -> Color.White
    }
    Box(
        modifier = modifier
            .height(height)
            .clip(shape)
            .background(fill, shape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 28.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(text, style = MoriviaText.Button.copy(color = ink, textAlign = TextAlign.Center), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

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
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(50))
            .background(if (focused) Color.White else MoriviaColors.GlassButton)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(size * 0.44f),
            colorFilter = ColorFilter.tint(if (focused) MoriviaColors.InkDark else Color.White),
        )
    }
}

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
) {
    val ink = if (onThemeColour) theme.ink else Color.White
    // The modifier stays outside so start padding follows the screen's own direction.
    // The logo keeps its order in right-to-left languages.
    Box(modifier) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(markSize / 3)) {
            MoriviaMark(size = markSize, onThemeColour = onThemeColour, theme = theme, followsTheme = markFollowsTheme)
            BasicText(
                "Morivia",
                style = TextStyle(fontFamily = JakartaSans, fontWeight = FontWeight.Bold, fontSize = textSize, color = ink),
            )
        }
        }
    }
}

@Composable
fun MoriviaMark(size: Dp, onThemeColour: Boolean, theme: MoriviaTheme = LocalMoriviaTheme.current, followsTheme: Boolean = false) {
    if (followsTheme && !onThemeColour && theme != MoriviaTheme.ORIGINAL) {
        // The white mark with its shading, coloured by the theme the way a profile's circle is.
        Image(
            painter = painterResource(R.drawable.morivia_mark_cutout),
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
            painter = painterResource(R.drawable.morivia_mark_cutout),
            contentDescription = null,
            modifier = Modifier.size(size),
            colorFilter = if (theme.isLight) ColorFilter.tint(MoriviaColors.InkDark) else null,
        )
    } else {
        Image(painterResource(R.drawable.morivia_mark), contentDescription = null, modifier = Modifier.size(size))
    }
}
