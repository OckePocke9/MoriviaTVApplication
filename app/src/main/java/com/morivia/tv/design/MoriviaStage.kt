package com.morivia.tv.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.dp

/**
 * The page behind the start screens: the app's dark background, lit softly from two corners by the
 * theme. Original uses its violet and cyan, every other theme its accent. A change of theme glides.
 */
@Composable
fun MoriviaStage(theme: MoriviaTheme, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.fillMaxSize().moriviaGlow(theme), content = content)
}

/**
 * The start screens' light: [base] lit softly from the top-left and bottom-right corners by the
 * theme. Only the start screens use it; the app's pages stay grey or black.
 */
@Composable
fun Modifier.moriviaGlow(theme: MoriviaTheme, base: Color = MoriviaColors.Background): Modifier {
    val original = theme == MoriviaTheme.ORIGINAL
    val strength = if (theme.isLight) 0.18f else 0.40f
    val high by animateColorAsState(
        (if (original) MoriviaTheme.OriginalViolet else theme.accent).copy(alpha = strength),
        tween(320),
        label = "stageHigh",
    )
    val low by animateColorAsState(
        (if (original) MoriviaTheme.OriginalCyan else theme.accent).copy(alpha = strength * 0.7f),
        tween(320),
        label = "stageLow",
    )
    return drawBehind {
            drawRect(base)
            drawRect(
                Brush.radialGradient(
                    listOf(high, Color.Transparent),
                    center = Offset(size.width * 0.10f, -size.height * 0.12f),
                    radius = size.width * 0.68f,
                ),
            )
            drawRect(
                Brush.radialGradient(
                    listOf(low, Color.Transparent),
                    center = Offset(size.width * 0.94f, size.height * 1.12f),
                    radius = size.width * 0.58f,
                ),
            )
        }
}

/** A short line with a segment of the theme colour sliding along it: the app is getting ready. */
@Composable
fun MoriviaLoadingLine(theme: MoriviaTheme, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "line")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        // Eases in and out of each sweep, so the line glides instead of ticking past.
        animationSpec = infiniteRepeatable(tween(1500, easing = androidx.compose.animation.core.FastOutSlowInEasing), RepeatMode.Restart),
        label = "lineProgress",
    )
    Canvas(modifier.width(168.dp).height(4.dp)) {
        val corner = CornerRadius(size.height / 2)
        drawRoundRect(MoriviaColors.GlassButton, cornerRadius = corner)
        val segment = size.width * 0.38f
        val x = -segment + progress * (size.width + segment)
        clipRect {
            drawRoundRect(theme.swatch, topLeft = Offset(x, 0f), size = Size(segment, size.height), cornerRadius = corner)
        }
    }
}
