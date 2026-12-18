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

    /**
     * Set when a profile is chosen on Who's watching: the way into Home then waits, under the stage page, for Home's
     * big picture. Only then: never at the start of the app, after signing in or out.
     */
    var awaitHomePicture = false
}

/** True inside screens that stand on the [SharedStage]. */
val LocalSharedStage = androidx.compose.runtime.staticCompositionLocalOf { false }

/**
 * The start screens' light: [base] lit softly from the top-left and bottom-right corners by the
 * theme. Only the start screens use it; the app's pages stay grey or black.
 */
@Composable
fun Modifier.moriviaGlow(theme: MoriviaTheme, base: Color = MoriviaColors.Background): Modifier {
    // The light of each theme is painted once, small, and kept; a new colour fades in over what is on screen. Painting
    // it anew every frame of the change, or as three full-screen gradients, made Who's watching stutter on a TV streamer.
    // Each colour is a layer fading in over the ones before it, so moving on quickly over profiles of different colours
    // glides from whatever mix is showing, never jumping. A layer fully in hides those under it.
    val layers = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateListOf(GlowLayer(theme, androidx.compose.animation.core.Animatable(1f))) }
    androidx.compose.runtime.LaunchedEffect(theme) {
        if (theme == layers.last().theme) return@LaunchedEffect
        val layer = GlowLayer(theme, androidx.compose.animation.core.Animatable(0f))
        layers.add(layer)
        layer.alpha.animateTo(1f, glowMotion())
        val index = layers.indexOf(layer)
        if (index > 0) layers.removeRange(0, index)
    }
    return drawWithCache {
        val pictures = layers.map { glowPicture(it.theme, base, size) to it.alpha }
        val whole = androidx.compose.ui.unit.IntSize(size.width.toInt(), size.height.toInt())
        onDrawBehind {
            pictures.forEachIndexed { i, (picture, alpha) ->
                val a = if (i == 0) 1f else alpha.value.coerceIn(0f, 1f)
                if (a > 0f) drawImage(picture, dstSize = whole, alpha = a, filterQuality = androidx.compose.ui.graphics.FilterQuality.Low)
            }
        }
    }
}

private class GlowLayer(val theme: MoriviaTheme, val alpha: androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D>)

/** How long the light takes to glide to another colour: a little longer than the focus moves, so it feels soft. */
private const val GLOW_MS = 480

private fun glowMotion(): androidx.compose.animation.core.FiniteAnimationSpec<Float> =
    if (com.morivia.tv.AppGraph.settings.reduceMotion) androidx.compose.animation.core.snap()
    else androidx.compose.animation.core.tween(GLOW_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing)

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
