package com.morivia.tv.design

import androidx.compose.ui.draw.drawWithCache
import kotlinx.coroutines.launch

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
    val page = LocalSharedStage.current
    if (page != null) {
        // The one stage behind every start screen is lit for this page; the page itself is see-through. Only the page
        // being opened sets the colour: the page fading out under it keeps its own until it is gone, and setting the
        // stage then turned the light back to the old colour halfway through the loading screen.
        androidx.compose.runtime.SideEffect { if (com.morivia.tv.AppGraph.screen == page) SharedStage.theme = theme }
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

/** The screen (loading, Who's watching or the profile editor) that stands on the [SharedStage]; null elsewhere. */
val LocalSharedStage = androidx.compose.runtime.staticCompositionLocalOf<com.morivia.tv.Screen?> { null }

/**
 * The start screens' light: [base] lit softly from the top-left and bottom-right corners by the
 * theme. Only the start screens use it; the app's pages stay grey or black.
 */
@Composable
fun Modifier.moriviaGlow(theme: MoriviaTheme, base: Color = MoriviaColors.Background, warmAhead: Boolean = false): Modifier {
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
    // The light of every profile's colour is painted ahead, away from the screen's thread, and handed to the graphics
    // chip early: painting and sending it the moment focus moves to another colour, or Who's watching opens after the
    // loading screen, held up a frame.
    val warmScope = androidx.compose.runtime.rememberCoroutineScope()
    val warmed = androidx.compose.runtime.remember { arrayOfNulls<androidx.compose.ui.geometry.Size>(1) }
    return drawWithCache {
        if (warmAhead && warmed[0] != size && size.width > 0f && size.height > 0f) {
            val screen = size
            warmed[0] = screen
            val themes = (listOf(MoriviaTheme.ORIGINAL) + runCatching { com.morivia.tv.AppGraph.profiles.profiles.map { it.theme } }.getOrDefault(emptyList())).distinct()
            warmScope.launch(kotlinx.coroutines.Dispatchers.Default) {
                themes.forEach { t -> runCatching { glowPicture(t, base, screen).prepareToDraw() } }
            }
        }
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
    val sweep = androidx.compose.runtime.remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        val start = androidx.compose.runtime.withFrameNanos { it }
        LoadingSweep.begin(start)
        try {
            while (true) androidx.compose.runtime.withFrameNanos { now ->
                sweep.floatValue = LoadingSweep.at(now)
            }
        } finally {
            LoadingSweep.end(start)
        }
    }
    Canvas(modifier.width(168.dp).height(4.dp)) {
        // Read here only: each step of the sweep redraws the line and nothing else.
        val progress = sweep.floatValue
        val corner = CornerRadius(size.height / 2)
        drawRoundRect(MoriviaColors.GlassButton, cornerRadius = corner)
        val segment = size.width * 0.38f
        val x = -segment + progress * (size.width + segment)
        if (progress < 1f) clipRect {
            drawRoundRect(theme.swatch, topLeft = Offset(x, 0f), size = Size(segment, size.height), cornerRadius = corner)
        }
    }
}

/**
 * The loading line's sweep, counted from the frame it started on. The app never leaves the loading screen with the
 * segment half-way: what follows waits for the sweep under way to slide off the end ([finish]), and after that the
 * line stays empty while the loading screen fades out, so no new sweep starts in the fade.
 */
object LoadingSweep {
    const val SWEEP_MS = 1500L
    private const val FRAME_MS = 17L
    private const val SWEEP_NANOS = SWEEP_MS * 1_000_000L
    private val easing = androidx.compose.animation.core.FastOutSlowInEasing
    @Volatile private var startedAt = 0L
    /** The last sweep shown; -1 while the line keeps sweeping. */
    @Volatile private var lastSweep = -1L

    internal fun begin(start: Long) {
        startedAt = start
        lastSweep = -1L
        finishFrom = 0L
    }

    // Once the next page is ready (383): the sweep under way runs on to the end of the line, faster, from where the
    // segment is and at the speed it has, so it never jumps, stops half-way or fades out.
    @Volatile private var finishFrom = 0L
    @Volatile private var finishPlace = 0f
    @Volatile private var finishPush = 0f
    @Volatile private var finishNanos = 1L

    /**
     * The next page is ready (383, Oscar: the bar always runs to its end): the segment slides on off the end of the
     * line, in at most [FINISH_MS], and this waits until it is gone. The line then stays empty, so the next page's
     * heavy first frames are built under a still line and nothing that moves can stutter.
     */
    suspend fun finish() {
        if (startedAt == 0L) return
        val now = System.nanoTime()
        if (finishFrom == 0L) {
            val since = (now - startedAt).coerceAtLeast(0L)
            val stop = lastSweep
            if (stop >= 0 && since / SWEEP_NANOS > stop) return
            val u = (since % SWEEP_NANOS) / SWEEP_NANOS.toFloat()
            val place = easing.transform(u)
            val left = 1f - place
            // How fast the segment moves now, in lines per nanosecond.
            val e = 0.002f
            val speed = (easing.transform((u + e).coerceAtMost(1f)) - easing.transform((u - e).coerceAtLeast(0f))) /
                ((u + e).coerceAtMost(1f) - (u - e).coerceAtLeast(0f)) / SWEEP_NANOS
            var span = minOf(SWEEP_NANOS - since % SWEEP_NANOS, FINISH_NANOS).coerceAtLeast(FRAME_MS * 1_000_000L)
            // Never past the end and back: at most the time in which the speed it has would carry it three times as far.
            if (speed > 0f) span = minOf(span, (3f * left / speed).toLong()).coerceAtLeast(1L)
            finishPlace = place
            finishPush = speed * span
            finishNanos = span
            finishFrom = now
            lastSweep = since / SWEEP_NANOS
            android.util.Log.i("MoriviaLoading", "Line runs on to its end from ${(place * 100).toInt()} % in ${span / 1_000_000L} ms")
        }
        val wait = finishNanos - (System.nanoTime() - finishFrom)
        if (wait > 0) kotlinx.coroutines.delay((wait + 999_999L) / 1_000_000L)
        // And one frame more, so the empty line is on screen before the next page is built.
        if (kotlin.coroutines.coroutineContext[androidx.compose.runtime.MonotonicFrameClock] != null) androidx.compose.runtime.withFrameNanos { }
        else kotlinx.coroutines.delay(FRAME_MS)
    }

    /** The longest the sweep under way takes to reach the end once the next page is ready (383). */
    const val FINISH_MS = 450L
    private const val FINISH_NANOS = FINISH_MS * 1_000_000L

    internal fun end(start: Long) {
        if (startedAt == start) startedAt = 0L
    }

    /** Where the segment is at [now] (frame time): 0 just before the start of the line, 1 just past its end. */
    internal fun at(now: Long): Float {
        val from = finishFrom
        if (from != 0L) return finishAt(((now - from).toFloat() / finishNanos).coerceIn(0f, 1f), finishPlace, finishPush)
        val since = (now - startedAt).coerceAtLeast(0L)
        val stop = lastSweep
        if (stop >= 0 && since / SWEEP_NANOS > stop) return 1f
        return easing.transform((since % SWEEP_NANOS) / SWEEP_NANOS.toFloat())
    }
}

/**
 * Where the finishing segment is at [s] (0..1 of the finishing time): from [place], leaving at the speed it had
 * ([push], in lines over the whole finishing time) and coming to the end of the line at rest, without passing it.
 */
internal fun finishAt(s: Float, place: Float, push: Float): Float {
    val left = 1f - place
    val p = place + left * (3f * s * s - 2f * s * s * s) + push * (s - 2f * s * s + s * s * s)
    return p.coerceIn(place, 1f)
}

/**
 * Paints the start screens' light for [themes] at the screen's [size], away from the screen's thread, and hands it to
 * the graphics chip: done as the app starts, the loading screen's first frame no longer paints it itself.
 */
fun warmStageLight(size: Size, themes: List<MoriviaTheme>, base: Color = MoriviaColors.Background) {
    if (size.width <= 0f || size.height <= 0f) return
    (listOf(MoriviaTheme.ORIGINAL) + themes).distinct().forEach { t -> runCatching { glowPicture(t, base, size).prepareToDraw() } }
}
