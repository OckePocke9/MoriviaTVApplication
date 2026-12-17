package com.morivia.tv.design

import androidx.compose.ui.draw.drawWithCache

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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
    if (LocalSharedStage.current) {
        // The one stage behind every start screen is lit for this page; the page itself is see-through.
        androidx.compose.runtime.SideEffect { SharedStage.theme = theme }
        Box(modifier.fillMaxSize(), content = content)
    } else {
        Box(modifier.fillMaxSize().moriviaGlow(theme), content = content)
    }
}

/**
 * The stage shared by the loading screen, Who's watching and the profile editor: drawn once behind them, so going
 * from one to the next the light stays and only glides to the new page's colour, without fading out and in again.
 */
object SharedStage {
    var theme by androidx.compose.runtime.mutableStateOf<MoriviaTheme?>(null)

    /** True once Home's big picture is on screen: until then the stage stays lit under Home, never black. */
    var homePicture by androidx.compose.runtime.mutableStateOf(false)
}

/** True inside screens that stand on the [SharedStage]. */
val LocalSharedStage = androidx.compose.runtime.staticCompositionLocalOf { false }

/**
 * The start screens' light: [base] lit softly from the top-left and bottom-right corners by the
 * theme. Only the start screens use it; the app's pages stay grey or black.
 */
@Composable
fun Modifier.moriviaGlow(theme: MoriviaTheme, base: Color = MoriviaColors.Background): Modifier {
    // The light of each theme is painted once, small, and kept; a new colour fades in over the old one. Painting it
    // anew every frame of the change, or as three full-screen gradients, made Who's watching stutter on a TV streamer.
    var from by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(theme) }
    var to by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(theme) }
    val fade = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(1f) }
    androidx.compose.runtime.LaunchedEffect(theme) {
        if (theme == to) return@LaunchedEffect
        // Mid-change, the colour more in sight is where the next fade starts.
        from = if (fade.value >= 0.5f) to else from
        to = theme
        fade.snapTo(0f)
        fade.animateTo(1f, railMotion())
    }
    return drawWithCache {
        val old = glowPicture(from, base, size)
        val new = glowPicture(to, base, size)
        val whole = androidx.compose.ui.unit.IntSize(size.width.toInt(), size.height.toInt())
        onDrawBehind {
            val p = fade.value
            if (p < 1f) drawImage(old, dstSize = whole, filterQuality = androidx.compose.ui.graphics.FilterQuality.Low)
            drawImage(new, dstSize = whole, alpha = p.coerceIn(0f, 1f), filterQuality = androidx.compose.ui.graphics.FilterQuality.Low)
        }
    }
}

private val glowPictures = java.util.concurrent.ConcurrentHashMap<Triple<MoriviaTheme, Color, androidx.compose.ui.geometry.Size>, androidx.compose.ui.graphics.ImageBitmap>()

/** The light of [theme] over [base], painted [GLOW_SCALE] times smaller than [screen]; the soft light hides it. */
private fun glowPicture(theme: MoriviaTheme, base: Color, screen: androidx.compose.ui.geometry.Size): androidx.compose.ui.graphics.ImageBitmap =
    glowPictures.getOrPut(Triple(theme, base, screen)) {
        val small = androidx.compose.ui.geometry.Size(
            (screen.width / GLOW_SCALE).coerceAtLeast(1f).toInt().toFloat(),
            (screen.height / GLOW_SCALE).coerceAtLeast(1f).toInt().toFloat(),
        )
        val original = theme == MoriviaTheme.ORIGINAL
        val strength = if (theme.isLight) 0.18f else 0.40f
        val high = (if (original) MoriviaTheme.OriginalViolet else theme.accent).copy(alpha = strength)
        val low = (if (original) MoriviaTheme.OriginalCyan else theme.accent).copy(alpha = strength * 0.7f)
        val picture = androidx.compose.ui.graphics.ImageBitmap(small.width.toInt(), small.height.toInt())
        androidx.compose.ui.graphics.drawscope.CanvasDrawScope().draw(
            androidx.compose.ui.unit.Density(1f),
            androidx.compose.ui.unit.LayoutDirection.Ltr,
            androidx.compose.ui.graphics.Canvas(picture),
            small,
        ) {
            drawRect(base)
            drawRect(
                Brush.radialGradient(
                    listOf(high, Color.Transparent),
                    center = Offset(small.width * 0.10f, -small.height * 0.12f),
                    radius = small.width * 0.68f,
                ),
            )
            drawRect(
                Brush.radialGradient(
                    listOf(low, Color.Transparent),
                    center = Offset(small.width * 0.94f, small.height * 1.12f),
                    radius = small.width * 0.58f,
                ),
            )
        }
        picture
    }

/** How much smaller the start screens' light is painted than the screen. */
private const val GLOW_SCALE = 4f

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
