package com.morivia.tv.design

import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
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

/**
 * The light's own glide, for a page whose other parts change colour with it (387: the profile editor): a theme or a
 * picture chosen there changes everything in this one movement, so nothing follows later.
 */
fun <T> themeGlide(): androidx.compose.animation.core.FiniteAnimationSpec<T> =
    if (com.morivia.tv.AppGraph.settings.reduceMotion) androidx.compose.animation.core.snap()
    else androidx.compose.animation.core.tween(GLOW_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing)

/** True on a page whose theme colours glide with the light ([themeGlide]); elsewhere they change at once, as before. */
val LocalThemeGlide = androidx.compose.runtime.staticCompositionLocalOf { false }

/** A theme colour: gliding with the light where the page asks for it ([LocalThemeGlide]), else at once. */
@Composable
fun themeColor(target: Color, label: String): Color {
    val glide = LocalThemeGlide.current
    val shown by androidx.compose.animation.animateColorAsState(
        target, if (glide) themeGlide() else androidx.compose.animation.core.snap(), label = label,
    )
    // Elsewhere the colour is the theme's at once, in the same frame as everything else (as before 387).
    return if (glide) shown else target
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

/**
 * A short line with a segment of the theme colour sliding along it: the app is getting ready.
 *
 * While it sweeps (388) the segment is slid by Android's graphics side ([R.drawable.loading_sweep]), not by the app:
 * it moves on every frame even while the app is busy building the next page, which made it skip once before. The
 * line itself and the theme's colour stay drawn here: the sliding piece is only a mask that the colour is laid into,
 * so a gradient theme keeps its colours still along the line as before. The run to the end, once the next page is
 * ready ([LoadingSweep.finish]), is slid there too (388): in the frame it starts, the app only picks one of the
 * prepared runs ([R.drawable.loading_out_00] and on) by the speed the segment has and puts it where the segment is;
 * from then on the app's own thread can be as busy as it likes building Home, the segment still moves every frame.
 */
@Composable
fun MoriviaLoadingLine(theme: MoriviaTheme, modifier: Modifier = Modifier) {
    val resources = androidx.compose.ui.platform.LocalResources.current
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    fun avd(id: Int) = androidx.core.content.res.ResourcesCompat.getDrawable(resources, id, null)!!.mutate() as android.graphics.drawable.AnimatedVectorDrawable
    val slide = androidx.compose.runtime.remember { avd(com.morivia.tv.R.drawable.loading_sweep) }
    // The prepared runs to the end, read once the line is up (not on its first frame), each used at most once a sweep.
    val runs = androidx.compose.runtime.remember { arrayOfNulls<android.graphics.drawable.AnimatedVectorDrawable>(LoadingSweep.RUN_OUTS) }
    // The sliding view, the running view and the run on it now.
    val views = androidx.compose.runtime.remember { arrayOfNulls<android.view.View>(2) }
    val running = androidx.compose.runtime.remember { arrayOfNulls<android.graphics.drawable.AnimatedVectorDrawable>(1) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        // The slide starts on the same frame the sweep is counted from, so the two always agree.
        var start = androidx.compose.runtime.withFrameNanos { now -> LoadingSweep.begin(now); slide.start(); now }
        var blocked = false
        var handed = false
        try {
            while (true) androidx.compose.runtime.withFrameNanos { now ->
                if (LoadingSweep.takeRestart(now)) {
                    start = now
                    handed = false
                    running[0]?.stop()
                    running[0] = null
                    views[1]?.visibility = android.view.View.INVISIBLE
                    views[0]?.visibility = android.view.View.VISIBLE
                    slide.reset()
                    slide.start()
                }
                if (!handed && LoadingSweep.drawnHere(now)) {
                    // The run to the end takes over in this very frame, from where the slide is and at its speed.
                    handed = true
                    val out = LoadingSweep.handOff(now)
                    val run = runs[out.run] ?: avd(RUN_IDS[out.run]).also { runs[out.run] = it }
                    views[1]?.let { v ->
                        v.background = run
                        v.translationX = (out.place * LINE_TRAVEL_DP - SEGMENT_DP) * density
                        v.visibility = android.view.View.VISIBLE
                    }
                    running[0] = run
                    run.start()
                    views[0]?.visibility = android.view.View.INVISIBLE
                    slide.stop()
                    // Debug builds only: holds the app up again as the run starts, to show that it still runs to the end.
                    if (com.morivia.tv.BuildConfig.DEBUG) LoadingSweep.debugBlockMs.takeIf { it > 0 }?.let { Thread.sleep(it) }
                } else if (!handed && runs[0] == null && now - start > RUNS_READ_AFTER_NANOS) {
                    // Read a few frames in, a few at a time, so the line's first frames carry nothing more.
                    runs.indices.firstOrNull { runs[it] == null }?.let { first ->
                        for (i in first until minOf(first + RUNS_A_FRAME, runs.size)) runs[i] = avd(RUN_IDS[i])
                    }
                } else if (!handed && runs.last() == null && runs[0] != null) {
                    runs.indices.firstOrNull { runs[it] == null }?.let { first ->
                        for (i in first until minOf(first + RUNS_A_FRAME, runs.size)) runs[i] = avd(RUN_IDS[i])
                    }
                }
                // Debug builds only: holds the app up while the line sweeps, to show that the segment keeps moving.
                if (com.morivia.tv.BuildConfig.DEBUG && !blocked && !handed && now - start > LoadingSweep.DEBUG_BLOCK_AFTER_NANOS) {
                    blocked = true
                    LoadingSweep.debugBlockMs.takeIf { it > 0 }?.let { Thread.sleep(it) }
                }
            }
        } finally {
            slide.stop()
            running[0]?.stop()
            LoadingSweep.end(start)
        }
    }
    val swatch = theme.swatch
    Box(modifier.width(168.dp).height(4.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            drawRoundRect(MoriviaColors.GlassButton, cornerRadius = CornerRadius(size.height / 2))
        }
        // The segment: its shape from the slide (or the run to the end), its colour laid into it here over the whole
        // line, so a gradient theme keeps its colours still along the line.
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { c ->
                android.widget.FrameLayout(c).apply {
                    clipChildren = true
                    val sliding = android.view.View(c).apply { background = slide }
                    val runningView = android.view.View(c).apply { visibility = android.view.View.INVISIBLE }
                    addView(sliding, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT))
                    addView(runningView, android.widget.FrameLayout.LayoutParams((RUN_CANVAS_DP * density).toInt(), android.widget.FrameLayout.LayoutParams.MATCH_PARENT))
                    views[0] = sliding
                    views[1] = runningView
                }
            },
            modifier = Modifier.fillMaxSize()
                .then(Modifier.graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen })
                .drawWithContent {
                    drawContent()
                    drawRect(swatch, blendMode = androidx.compose.ui.graphics.BlendMode.SrcIn)
                },
        )
    }
}

/** The line and its segment in dp (the vector drawables use the same units): the segment is 38 % of the line. */
private const val LINE_DP = 168f
private const val SEGMENT_DP = 63.84f
private const val LINE_TRAVEL_DP = LINE_DP + SEGMENT_DP
/** Width of the running view: the segment can travel a whole line's length from anywhere on it. */
private const val RUN_CANVAS_DP = 400f
/** The prepared runs to the end are read this long after the line is up, [RUNS_A_FRAME] a frame. */
private const val RUNS_READ_AFTER_NANOS = 120_000_000L
private const val RUNS_A_FRAME = 4
private val RUN_IDS = intArrayOf(
    com.morivia.tv.R.drawable.loading_out_00, com.morivia.tv.R.drawable.loading_out_01, com.morivia.tv.R.drawable.loading_out_02,
    com.morivia.tv.R.drawable.loading_out_03, com.morivia.tv.R.drawable.loading_out_04, com.morivia.tv.R.drawable.loading_out_05,
    com.morivia.tv.R.drawable.loading_out_06, com.morivia.tv.R.drawable.loading_out_07, com.morivia.tv.R.drawable.loading_out_08,
    com.morivia.tv.R.drawable.loading_out_09, com.morivia.tv.R.drawable.loading_out_10, com.morivia.tv.R.drawable.loading_out_11,
    com.morivia.tv.R.drawable.loading_out_12, com.morivia.tv.R.drawable.loading_out_13, com.morivia.tv.R.drawable.loading_out_14,
    com.morivia.tv.R.drawable.loading_out_15,
)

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
        restart = false
        lastSweep = -1L
        finishFrom = 0L
    }

    // Once the next page is ready (383): the sweep under way runs on to the end of the line, faster, from where the
    // segment is and at the speed it has, so it never jumps, stops half-way or fades out.
    @Volatile private var finishFrom = 0L
    @Volatile private var finishPlace = 0f
    @Volatile private var finishPush = 0f
    /** When the segment is off the end of the line. */
    @Volatile private var finishEnd = 0L
    @Volatile private var finishRun = 0

    /** How many prepared runs to the end there are, and the speed of the fastest (lines per run time). */
    const val RUN_OUTS = 16
    private const val RUN_PUSH_MAX = 0.84f

    /** Plans the run to the end from [from], for the sweep counted [sweep]: where the segment is then and how fast. */
    private fun planOut(from: Long, sweep: Long) {
        val since = (from - startedAt).coerceAtLeast(0L)
        val u = if (since / SWEEP_NANOS > sweep) 1f else (since % SWEEP_NANOS) / SWEEP_NANOS.toFloat()
        val place = easing.transform(u)
        // How fast the segment moves then, in lines over the run time, matched to the nearest prepared run.
        val e = 0.002f
        val speed = (easing.transform((u + e).coerceAtMost(1f)) - easing.transform((u - e).coerceAtLeast(0f))) /
            ((u + e).coerceAtMost(1f) - (u - e).coerceAtLeast(0f)) / SWEEP_NANOS
        val run = kotlin.math.round(speed * FINISH_NANOS / RUN_PUSH_MAX * (RUN_OUTS - 1)).toInt().coerceIn(0, RUN_OUTS - 1)
        finishPlace = place
        finishRun = run
        finishPush = RUN_PUSH_MAX * run / (RUN_OUTS - 1)
        finishEnd = from + (finishLeaves(place, finishPush) * FINISH_NANOS).toLong()
        finishFrom = from
        lastSweep = sweep
    }

    /** The run to the end, picked on the line's own frame [now] as it starts: which prepared run, and from where. */
    internal class Out(val run: Int, val place: Float)

    internal fun handOff(now: Long): Out {
        if (now > finishFrom) planOut(now, lastSweep)
        return Out(finishRun, finishPlace)
    }

    /**
     * The next page is ready (383, the owner's choice: the bar always runs to its end): the segment slides on off the end of the
     * line, in at most [FINISH_MS], and this waits until it is gone. The line then stays empty, so the next page's
     * heavy first frames are built under a still line and nothing that moves can stutter.
     */
    suspend fun finish(leadMs: Long = 0L) {
        if (startedAt == 0L) return
        val now = System.nanoTime()
        if (finishFrom == 0L) {
            val since = (now - startedAt).coerceAtLeast(0L)
            val stop = lastSweep
            if (stop >= 0 && since / SWEEP_NANOS > stop) return
            val rest = SWEEP_NANOS - since % SWEEP_NANOS
            if (leadMs > 0L && rest < leadMs * 1_000_000L + ROLL_OVER_NANOS) {
                // The segment is about to leave the line (388): were it run out now it would be gone before the fade
                // shows, and the line would stand empty. It slides on off the end as it does, and the next sweep that
                // comes in behind it runs to the end into the fade.
                planOut(now + rest, since / SWEEP_NANOS + 1)
                android.util.Log.i("MoriviaLoading", "Line runs on to its end with the next sweep in ${(finishEnd - now) / 1_000_000L} ms")
            } else {
                planOut(now, since / SWEEP_NANOS)
                android.util.Log.i("MoriviaLoading", "Line runs on to its end from ${(finishPlace * 100).toInt()} % in ${(finishEnd - now) / 1_000_000L} ms")
            }
        }
        // With [leadMs] (387) this returns that long before the segment is off the end, so the loading screen starts to fade
        // while the segment still runs and the line runs on into the page after it. The run is picked again on the frame
        // it starts ([handOff]), a little later when the app is busy, so this waits for the end as it is then.
        while (true) {
            val end = finishEnd
            val wait = end - System.nanoTime() - leadMs * 1_000_000L
            if (wait > 0) kotlinx.coroutines.delay((wait + 999_999L) / 1_000_000L)
            if (finishEnd == end) break
        }
        if (leadMs > 0L) return
        // And one frame more, so the empty line is on screen before the next page is built.
        if (kotlin.coroutines.coroutineContext[androidx.compose.runtime.MonotonicFrameClock] != null) androidx.compose.runtime.withFrameNanos { }
        else kotlinx.coroutines.delay(FRAME_MS)
    }

    /** The longest the sweep under way takes to reach the end once the next page is ready (383). */
    const val FINISH_MS = 450L
    private const val FINISH_NANOS = FINISH_MS * 1_000_000L

    /**
     * The page after the loading screen has been built under the empty line (its heavy first frames are over): the line
     * sweeps again from the start at [frameNanos] while that page waits to be shown, so it never stands still and grey
     * (387). Nothing when the line is not on screen or still sweeping.
     */
    fun resume(frameNanos: Long) {
        if (startedAt == 0L || lastSweep < 0L) return
        startedAt = frameNanos
        finishFrom = 0L
        lastSweep = -1L
        restart = true
        android.util.Log.i("MoriviaLoading", "Line sweeps again while the next page waits")
    }

    /** Set by [resume]: the line starts its slide again, and counts the sweep from that frame. */
    @Volatile private var restart = false

    /** The line's own frame: true once after [resume], with the sweep then counted from [now]. */
    internal fun takeRestart(now: Long): Boolean {
        if (!restart) return false
        restart = false
        if (finishFrom != 0L) return false
        startedAt = now
        return true
    }

    /** Whether at [now] the segment runs to its end (or is gone), drawn by the line itself rather than slid. */
    internal fun drawnHere(now: Long): Boolean {
        val from = finishFrom
        return from != 0L && now >= from
    }

    /** Debug builds only (388): how long the line holds the app up once while it sweeps; 0 for never. */
    @Volatile var debugBlockMs = 0L
    internal const val DEBUG_BLOCK_AFTER_NANOS = 600_000_000L

    /** The least time between the start of the fade and the segment leaving the line (388). */
    private const val ROLL_OVER_NANOS = 120_000_000L

    internal fun end(start: Long) {
        if (startedAt == start) startedAt = 0L
    }

    /** Where the segment is at [now] (frame time): 0 just before the start of the line, 1 just past its end. */
    internal fun at(now: Long): Float {
        val from = finishFrom
        if (from != 0L && now >= from) return finishAt(((now - from).toFloat() / FINISH_NANOS).coerceIn(0f, 1f), finishPlace, finishPush)
        val since = (now - startedAt).coerceAtLeast(0L)
        val stop = lastSweep
        if (stop >= 0 && since / SWEEP_NANOS > stop) return 1f
        return easing.transform((since % SWEEP_NANOS) / SWEEP_NANOS.toFloat())
    }
}

/**
 * Where the finishing segment is at [s] (0..1 of the run time) on a prepared run to the end (388): from [place], leaving
 * at [push] (lines over the run time) and easing to rest one line further on. Past 1 it is off the end, out of sight.
 */
internal fun finishAt(s: Float, place: Float, push: Float): Float {
    val p = place + (3f * s * s - 2f * s * s * s) + push * (s - 2f * s * s + s * s * s)
    return p.coerceIn(place, 1f)
}

/** The share of the run time after which a run to the end from [place] at [push] has taken the segment off the line. */
internal fun finishLeaves(place: Float, push: Float): Float {
    if (place >= 1f) return 0f
    var lo = 0f
    var hi = 1f
    repeat(30) {
        val mid = (lo + hi) / 2f
        if (finishAt(mid, place, push) >= 1f) hi = mid else lo = mid
    }
    return hi
}

/**
 * Paints the start screens' light for [themes] at the screen's [size], away from the screen's thread, and hands it to
 * the graphics chip: done as the app starts, the loading screen's first frame no longer paints it itself.
 */
fun warmStageLight(size: Size, themes: List<MoriviaTheme>, base: Color = MoriviaColors.Background) {
    if (size.width <= 0f || size.height <= 0f) return
    (listOf(MoriviaTheme.ORIGINAL) + themes).distinct().forEach { t -> runCatching { glowPicture(t, base, size).prepareToDraw() } }
}
