package com.morivia.tv.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.animateScrollBy
import com.morivia.tv.AppGraph

/** How long focus takes to grow or shrink a card, in milliseconds: as long as the side menu takes, so all motion feels alike. */
const val FOCUS_MS = 260

/**
 * The animation for focus moving onto or off an item. With "Fast navigation" on,
 * focus jumps without zooming.
 */
fun <T> focusMotion(durationMs: Int = FOCUS_MS): FiniteAnimationSpec<T> =
    if (AppGraph.settings.reduceMotion) snap() else tween(durationMs, easing = androidx.compose.animation.core.FastOutSlowInEasing)

/** How long the side menu takes to open, close and light an item up; Settings and the controls use the same. */
const val RAIL_MS = 260

/** The side menu's motion, shared by everything that should feel as soft as it. Off with "Fast navigation". */
fun <T> railMotion(): FiniteAnimationSpec<T> =
    if (AppGraph.settings.reduceMotion) snap() else tween(RAIL_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing)

/** How lit up a control is: 1 in focus, 0 at rest, moving between them as softly as the side menu does. */
@Composable
fun focusLight(focused: Boolean): Float {
    val light by androidx.compose.animation.core.animateFloatAsState(if (focused) 1f else 0f, railMotion(), label = "focusLight")
    return light
}

/** How much a focused item grows; with "Fast navigation" on it keeps its size. */
fun focusZoom(focused: Boolean, amount: Float): Float =
    if (focused && !AppGraph.settings.reduceMotion) amount else 1f

/**
 * Paints [brush], a shade that changes in one direction only (side to side with [across], else top to bottom), behind
 * the content at [alpha]. One line of it is painted once into a picture, which is then stretched over the area: the
 * Streamer's GPU draws a stretched picture far faster than it works out a shade for every pixel, which made the side
 * menu and the screens with a shade hitch. It looks the same.
 */
fun Modifier.shadePicture(brush: androidx.compose.ui.graphics.Brush, across: Boolean = true, alpha: () -> Float = { 1f }): Modifier =
    this.drawWithCache {
        val width = size.width.toInt()
        val height = size.height.toInt()
        val line = if (width > 0 && height > 0) {
            val lineSize = androidx.compose.ui.geometry.Size(if (across) width.toFloat() else 1f, if (across) 1f else height.toFloat())
            androidx.compose.ui.graphics.ImageBitmap(lineSize.width.toInt(), lineSize.height.toInt()).also { picture ->
                androidx.compose.ui.graphics.drawscope.CanvasDrawScope().draw(this, layoutDirection, androidx.compose.ui.graphics.Canvas(picture), lineSize) {
                    drawRect(brush)
                }
            }
        } else null
        onDrawBehind {
            val strength = alpha()
            if (line == null || strength <= 0f) return@onDrawBehind
            drawImage(
                line,
                dstSize = androidx.compose.ui.unit.IntSize(width, height),
                alpha = strength.coerceAtMost(1f),
                filterQuality = androidx.compose.ui.graphics.FilterQuality.Low,
            )
        }
    }


/**
 * Fades between pictures the cheap way: the old one fades out, then the new
 * one fades in, so only one full-screen picture is ever drawn. Compose's
 * Crossfade draws both at once into offscreen buffers, which a TV streamer's
 * GPU cannot keep up with (25 fps on a Google TV Streamer).
 */
@Composable
fun <T> PictureCrossfade(
    target: T,
    modifier: Modifier = Modifier,
    durationMs: Int = 600,
    /** Builds and draws the new picture unseen for a few frames first, so its heavy first frames are not part of the fade. */
    prepare: Boolean = false,
    /** True for a change that is shown at once, because something above (a picture of the screen left) does the fade. */
    cut: (from: T, to: T) -> Boolean = { _, _ -> false },
    /** Waits, with the new picture built unseen under the old one, until the new one is worth showing (with [prepare]). */
    ready: suspend (from: T, to: T) -> Unit = { _, _ -> },
    /** With [prepare]: waits until frames come on time again (see [settle]) instead of a fixed few frames. */
    settleFirst: (from: T, to: T) -> Boolean = { _, _ -> false },
    /** Another motion for some changes; null keeps the even [durationMs] fade. */
    motion: (from: T, to: T) -> androidx.compose.animation.core.AnimationSpec<Float>? = { _, _ -> null },
    /** Told when a picture is fully in and the one before it gone. */
    onShown: (T) -> Unit = {},
    /** Told when the fade itself starts: the new picture is built and drawn, and the motion begins. */
    onFadeStart: (T) -> Unit = {},
    content: @Composable (T) -> Unit,
) {
    var shown by remember { mutableStateOf(target) }
    var leaving by remember { mutableStateOf<List<T>>(emptyList()) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(target) {
        if (target == shown) return@LaunchedEffect
        if (cut(shown, target)) {
            leaving = emptyList()
            shown = target
            progress.snapTo(1f)
            onFadeStart(target)
            onShown(target)
            return@LaunchedEffect
        }
        val from = shown
        leaving = listOf(shown)
        shown = target
        progress.snapTo(0f)
        if (prepare) {
            if (settleFirst(from, target)) settle() else repeat(PREPARE_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
            ready(from, target)
        }
        onFadeStart(target)
        progress.animateTo(1f, motion(from, target) ?: tween(durationMs))
        leaving = emptyList()
        onShown(target)
    }
    Box(modifier) {
        // One keyed loop, so a picture keeps its state when it starts to leave.
        for (item in leaving + listOf(shown)) {
            key(item) {
                val fadingOut = item != shown
                Box(Modifier.fillMaxSize().graphicsLayer {
                    val p = progress.value
                    // Alpha 0 is skipped when drawing, so the hidden picture costs nothing.
                    // Unseen but drawn only before the fade starts (its pictures reach the graphics chip then); once the
                    // old picture is fading, the new one is left out until its half, so two screens are never drawn at once.
                    alpha = if (fadingOut) (1f - 2f * p).coerceAtLeast(0f) else (2f * p - 1f).coerceAtLeast(if (prepare && p == 0f) UNSEEN else 0f)
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                }) { content(item) }
            }
        }
    }
}

private const val PREPARE_FRAMES = 4
private const val THROUGH_OUT_MS = 120
private const val THROUGH_IN_MS = 140

/** Waits for frames to come on time again (two in a row), after a few at least and at most [SETTLE_MAX_FRAMES]. */
internal suspend fun settle(calmFrames: Int = 2, maxFrames: Int = SETTLE_MAX_FRAMES) {
    var last = androidx.compose.runtime.withFrameNanos { it }
    var calm = 0
    for (frame in 1..maxFrames) {
        val now = androidx.compose.runtime.withFrameNanos { it }
        calm = if (now - last < CALM_FRAME_NS) calm + 1 else 0
        last = now
        if (frame >= PREPARE_FRAMES && calm >= calmFrames) return
    }
}

private const val SETTLE_MAX_FRAMES = 16
private const val CROSS_CALM_FRAMES = 4
private const val CROSS_SETTLE_MAX_FRAMES = 40
/** The longest a cross holds the still picture before it fades, so opening always answers at once. */
private const val CROSS_WAIT_MAX_MS = 450L
private const val CALM_FRAME_NS = 22_000_000L
/** Too faint to see, but still drawn, so pictures are ready on the GPU before they fade in. */
private const val UNSEEN = 0.002f

/**
 * Scrolls a page to whatever takes focus with the side menu's motion, keeping [margin] of room around it so the
 * heading above a row shows too. Compose's own scrolling into view is a spring that cannot be given another motion:
 * this spec leaves it nothing to do and runs the scroll itself. A new focus while it runs takes over from where the
 * page is, so quick presses glide on instead of stopping and starting. Give it with LocalBringIntoViewSpec.
 */
@Composable
fun rememberSoftScroll(state: androidx.compose.foundation.ScrollState, margin: androidx.compose.ui.unit.Dp): androidx.compose.foundation.gestures.BringIntoViewSpec {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val marginPx = with(androidx.compose.ui.platform.LocalDensity.current) { margin.toPx() }
    return remember(state, scope, marginPx) { SoftScrollSpec(state, scope, marginPx) }
}

private class SoftScrollSpec(
    private val state: androidx.compose.foundation.ScrollState,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val margin: Float,
) : androidx.compose.foundation.gestures.BringIntoViewSpec {
    private var running: kotlinx.coroutines.Job? = null

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val distance = softScrollDistance(offset, size, containerSize, margin)
        if (distance != 0f) {
            running?.cancel()
            running = scope.launch { state.animateScrollBy(distance, railMotion()) }
        }
        return 0f
    }
}

/**
 * How far to scroll so an item at [offset] (from the top of what is in view) of [size] shows whole, with [margin]
 * of room before and after it where the view has it; 0 when it already does.
 */
internal fun softScrollDistance(offset: Float, size: Float, containerSize: Float, margin: Float): Float {
    val room = margin.coerceAtMost(((containerSize - size) / 2f).coerceAtLeast(0f))
    val leading = offset - room
    val trailing = offset + size + room
    return when {
        leading < 0f -> leading
        trailing > containerSize -> trailing - containerSize
        else -> 0f
    }
}

/** How long a page takes to fade in when it replaces another, in milliseconds. */
const val PAGE_FADE_MS = 260

/**
 * Fades content in each time [key] changes, the cheap way: the new page simply comes up from clear, so only
 * one page is ever drawn. The first key shows at once. Apply it with [pageFade].
 */
@Composable
fun rememberPageFade(key: Any?, enabled: Boolean = true, through: Boolean = false): Animatable<Float, *> {
    val alpha = remember { Animatable(1f) }
    val first = remember { booleanArrayOf(true) }
    LaunchedEffect(key) {
        if (first[0]) { first[0] = false; return@LaunchedEffect }
        if (!enabled || AppGraph.settings.reduceMotion) { alpha.snapTo(1f); return@LaunchedEffect }
        alpha.snapTo(0f)
        if (through) {
            // Out, then in: the picture of the page left fades away first, so only one page is ever drawn.
            androidx.compose.runtime.snapshotFlow { ScreenLeave.shown == null }.first { it }
            settle()
            alpha.animateTo(1f, tween(THROUGH_IN_MS, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
            return@LaunchedEffect
        }
        // The new page's first frame is its heaviest; the fade starts after it so no step of the fade is lost.
        androidx.compose.runtime.withFrameNanos { }
        alpha.animateTo(1f, tween(PAGE_FADE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing))
    }
    return alpha
}

/** Draws content at the fade's current strength. */
fun Modifier.pageFade(fade: Animatable<Float, *>): Modifier = graphicsLayer {
    alpha = fade.value
    compositingStrategy = CompositingStrategy.ModulateAlpha
}

/**
 * Leaving a screen with Back or for another tab: a picture of the screen as it was stays on top and fades away
 * over the next one, so nothing ever cuts. The page that comes back is built while the picture still covers it,
 * so its heavy first frames are never seen.
 */
object ScreenLeave {
    internal var layer: androidx.compose.ui.graphics.layer.GraphicsLayer? = null
    /** The page beside the side menu alone: a change of tab fades a picture of the page only, under the menu. */
    internal var pageLayer: androidx.compose.ui.graphics.layer.GraphicsLayer? = null
    /** True while the picture shown is of the page alone, drawn under the side menu rather than over everything. */
    internal var inPage by mutableStateOf(false)
    /** True while a tab's new page is built and drawn, unseen, under the still picture of the page left. */
    var warming by mutableStateOf(false)
        internal set
    internal var scope: kotlinx.coroutines.CoroutineScope? = null
    internal var shown by mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
    internal val alpha = Animatable(0f)
    private var busy = false

    /** True while a change of screen runs under the picture: the new screen needs no fade of its own then. */
    val running: Boolean get() = busy

    /**
     * True while a screen opened with [run]'s cross comes in: it is drawn whole at once under the picture, which then
     * fades straight into it (Home into a title, a catalog's See all, and back), never through the page colour.
     */
    var crossing by mutableStateOf(false)
        private set

    /**
     * Runs [action], the change of screen, under a picture of the screen it leaves. With [through] the picture fades
     * away first and the new page (faded by [rememberPageFade]) comes in after it; otherwise the two cross.
     */
    fun run(through: Boolean = false, page: Boolean = false, cross: Boolean = false, onShown: (() -> Unit)? = null, action: () -> Unit) {
        val picture = (if (page) pageLayer else null) ?: layer
        val pageOnly = page && pageLayer != null
        val launcher = scope
        if (picture == null || launcher == null || busy || AppGraph.settings.reduceMotion) { action(); return }
        busy = true
        crossing = cross
        launcher.launch {
            try {
                val bitmap = runCatching { picture.toImageBitmap() }.getOrNull()
                if (bitmap != null) {
                    alpha.snapTo(1f)
                    inPage = pageOnly
                    shown = bitmap
                    // The picture is drawn once over the screen as it is (nothing changes) before the screen changes
                    // under it, so the new page's first frame, half built, is never seen.
                    if (pageOnly) androidx.compose.runtime.withFrameNanos { }
                }
                action()
                if (bitmap != null && through && pageOnly) {
                    // A change of tab: the new page is drawn under the still picture (its pictures sent to the GPU,
                    // its heavy first frames over) while only the menu moves; then the picture fades away.
                    // Then the picture fades straight into the new page, never through black.
                    warming = true
                    try { settle() } finally { warming = false }
                    onShown?.invoke()
                    alpha.animateTo(0f, tween(PAGE_FADE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                } else if (bitmap != null && through) {
                    // A page opened for the first time is built in the next frame or two, its heaviest. The picture
                    // stays whole over them (a still screen shows no hitch), and only then fades.
                    repeat(2) { androidx.compose.runtime.withFrameNanos { } }
                    alpha.animateTo(0f, tween(THROUGH_OUT_MS, easing = androidx.compose.animation.core.FastOutLinearInEasing))
                } else if (bitmap != null) {
                    // A cross waits until the new screen has truly calmed (its pictures in, its focus placed), so
                    // the fade, once started, never stops halfway.
                    if (cross) kotlinx.coroutines.withTimeoutOrNull(CROSS_WAIT_MAX_MS) { settle(CROSS_CALM_FRAMES, CROSS_SETTLE_MAX_FRAMES) } else settle()
                    alpha.animateTo(0f, tween(PAGE_FADE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                }
            } finally {
                shown = null
                inPage = false
                warming = false
                crossing = false
                busy = false
            }
        }
    }
}

/** Draws the picture of a screen being left, fading, above everything else. */
@Composable
fun ScreenLeaveOverlay(modifier: Modifier = Modifier, page: Boolean = false, backdrop: androidx.compose.ui.graphics.Color? = null) {
    val bitmap = ScreenLeave.shown ?: return
    if (ScreenLeave.inPage != page) return
    androidx.compose.foundation.Image(
        bitmap = bitmap,
        contentDescription = null,
        contentScale = androidx.compose.ui.layout.ContentScale.FillBounds,
        // With [backdrop] the picture is whole (its page colour under it), so the new page never shows through it
        // at once: the two pages truly cross.
        modifier = modifier.fillMaxSize().graphicsLayer { alpha = ScreenLeave.alpha.value }
            .then(if (backdrop != null) Modifier.drawBehind { drawRect(backdrop) } else Modifier),
    )
}

/** How many times the screen around has come back from under another one; a page can put its focus back then. */
val LocalReturns = androidx.compose.runtime.compositionLocalOf { 0 }

/** True while another screen covers this one: things that start by themselves (trailers, the hero) wait. */
val LocalCovered = androidx.compose.runtime.compositionLocalOf { false }

/**
 * A screen that stays built while another covers it: hidden (and costing nothing to draw) once the cover has faded
 * in, closed to focus, and given its focus back, where it was, when the cover goes. A new one fades in over the
 * screen under it; a new [key] fades in again.
 */
@Composable
fun CoverLayer(covered: Boolean, key: Any? = null, fadeIn: Boolean = true, hideAtOnce: Boolean = false, entry: androidx.compose.ui.focus.FocusRequester? = null, content: @Composable () -> Unit) {
    val fade = remember { Animatable(if (fadeIn) UNSEEN else 1f) }
    // [entry] lets the screen around send focus into this layer, where it last was.
    val requester = entry ?: remember { androidx.compose.ui.focus.FocusRequester() }
    val focused = remember { booleanArrayOf(false) }
    // A screen that comes in with nothing to focus yet (sources still loading) holds focus here, so no key reaches
    // the screen under it. Once focus moves on it can never be focused again.
    val holder = remember { androidx.compose.ui.focus.FocusRequester() }
    var holding by remember(key) { mutableStateOf(fadeIn) }
    val wasHeld = remember(key) { booleanArrayOf(false) }
    LaunchedEffect(key) {
        if (!fadeIn) return@LaunchedEffect
        // Opened under the picture of the screen left, it is there whole at once; the picture fades into it.
        if (ScreenLeave.crossing) { fade.snapTo(1f); holding = false; return@LaunchedEffect }
        launch {
            repeat(2) { androidx.compose.runtime.withFrameNanos { } }
            if (!focused[0] && !covered) runCatching { holder.requestFocus() } else holding = false
        }
        if (AppGraph.settings.reduceMotion) { fade.snapTo(1f); return@LaunchedEffect }
        fade.snapTo(UNSEEN)
        // Built and drawn unseen first: the fade starts once the screen's heavy first frames are over, so every
        // step of it is seen. A slow box waits a little longer, never more than about a quarter of a second.
        settle()
        fade.animateTo(1f, tween(PAGE_FADE_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing))
    }
    var hidden by remember { mutableStateOf(false) }
    LaunchedEffect(covered, hideAtOnce) {
        hidden = when {
            !covered -> false
            hideAtOnce -> true
            else -> { kotlinx.coroutines.delay(PAGE_FADE_MS + 200L); true }
        }
    }
    val wasCovered = remember { booleanArrayOf(covered) }
    var returns by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    // A layer inside another (a tab inside the main screen) passes on the returns of the one around it too.
    val outerReturns = LocalReturns.current
    // While covered, a return of the screen around (a title closing over a page that See all still hides) is held
    // back: the page could not take focus then, and gets the return when it is shown again.
    val shownReturns = remember { intArrayOf(0) }
    if (!covered) shownReturns[0] = outerReturns + returns
    LaunchedEffect(covered) {
        if (wasCovered[0] && !covered) {
            // The page may put focus back itself (Home does, on the card it had); only if it has not, the layer does.
            returns++
            repeat(4) { androidx.compose.runtime.withFrameNanos { } }
            if (!focused[0]) runCatching { requester.requestFocus() }
        }
        wasCovered[0] = covered
    }
    Box(
        Modifier.fillMaxSize()
            .graphicsLayer {
                alpha = if (covered && hidden) 0f else fade.value
                compositingStrategy = CompositingStrategy.ModulateAlpha
            }
            // Covered, nothing in it can take focus: Down or a page asking for focus stays on the screen in front.
            .focusProperties { onEnter = { if (covered) cancelFocusChange() } }
            .focusGroup(),
    ) {
        // A group of its own, inside the one that keeps focus out, so the two do not overrule each other.
        Box(
            Modifier.fillMaxSize()
                .focusRequester(requester)
                .focusRestorer()
                .onFocusChanged { focused[0] = it.hasFocus }
                .focusGroup(),
        ) {
            if (holding) {
                Box(
                    Modifier.size(1.dp)
                        .focusRequester(holder)
                        .onFocusChanged { state ->
                            if (state.isFocused) wasHeld[0] = true else if (wasHeld[0]) holding = false
                        }
                        .focusable(),
                )
            }
            androidx.compose.runtime.CompositionLocalProvider(LocalReturns provides shownReturns[0], LocalCovered provides covered) { content() }
        }
    }
}

/**
 * The root fade between whole screens: which screen's fade last started, and how many have. A page can wait for its
 * own fade to start, so its motion runs while it is seen, after its heavy first frames are over.
 */
object RootFade {
    var screen by mutableStateOf<Any?>(null)
        private set
    var starts by androidx.compose.runtime.mutableIntStateOf(0)
        private set

    /** True from the moment a fade starts until its screen is fully in. */
    var fading by mutableStateOf(false)
        private set

    /** The screen the last fade brought fully in; null until one has. */
    var shown by mutableStateOf<Any?>(null)
        private set

    fun started(to: Any?) {
        screen = to
        starts++
        fading = true
    }

    fun finished(to: Any?) {
        shown = to
        fading = false
    }

    /** Waits (at most [timeoutMs]) until a fade after the [after]th starts toward a screen that [matches]. */
    suspend fun await(after: Int, timeoutMs: Long = 1500L, matches: (Any?) -> Boolean) {
        kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            androidx.compose.runtime.snapshotFlow { starts to screen }.first { (n, s) -> n > after && matches(s) }
        }
    }
}
