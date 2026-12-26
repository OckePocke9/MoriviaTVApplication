package com.morivia.tv.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import com.morivia.tv.AppGraph
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

/** The most one frame moves a steady motion on, in milliseconds: two frames' worth. */
private const val LONGEST_STEP_MS = 34f

/**
 * Moves to [target] as an eased motion of [durationMs], but only as fast as frames are drawn. The first time a page is
 * shown the graphics chip can need a quarter of a second for a frame; a motion that follows the clock has then leapt
 * almost to its end when the picture comes back. This one goes on from where the picture stood.
 */
internal suspend fun Animatable<Float, AnimationVector1D>.steadyTo(
    target: Float,
    durationMs: Int,
    easing: Easing = FastOutSlowInEasing,
    /** Told the value of every step. */
    onStep: (Float) -> Unit = {},
) {
    // The TV's own animation speed counts here as it does for every other motion; off means at once.
    val total = durationMs * (coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f)
    val from = value
    var passed = 0f
    var last = withFrameNanos { it }
    while (passed < total) {
        val now = withFrameNanos { it }
        passed = steadyStep(passed, now - last, total)
        last = now
        snapTo(from + (target - from) * easing.transform(passed / total))
        onStep(value)
    }
    snapTo(target)
    onStep(target)
}

/** How far a steady motion of [totalMs] has come after a frame that took [frameNs], from [passedMs]. */
internal fun steadyStep(passedMs: Float, frameNs: Long, totalMs: Float): Float =
    (passedMs + (frameNs / 1_000_000f).coerceIn(0f, LONGEST_STEP_MS)).coerceAtMost(totalMs)

/** So faint that nobody sees it, yet drawn: a page at 0 is left out, and its first real frame is then the heavy one. */
internal const val BARELY_THERE = 0.002f

/**
 * The change from one whole screen to the next: the old one fades out, then the new one fades in, one screen drawn at a
 * time as in [PictureCrossfade], but at a steady pace ([steadyTo]). The first time a screen is shown after the app has
 * started, the graphics chip can need a few frames' time for it; the old screen then went out in a single frame.
 */
@Composable
internal fun <T> ScreenCrossfade(
    target: T,
    modifier: Modifier = Modifier,
    /** How long the change takes, in milliseconds. */
    durationMs: (from: T, to: T) -> Int,
    /** True for a change that is shown at once, because a picture of the screen left lies above and does the fade. */
    cut: () -> Boolean,
    /** Waits, with the new screen built unseen under the old one, until frames come on time again. */
    settleFirst: (from: T, to: T) -> Boolean,
    /** Waits, after that, until the new screen is worth showing. */
    ready: suspend (from: T, to: T) -> Unit,
    /** Told when the new screen is built and the change itself begins. */
    onFadeStart: (T) -> Unit,
    /** Told when the new screen is fully in and the one before it gone. */
    onShown: (T) -> Unit,
    content: @Composable (T) -> Unit,
) {
    var shown by remember { mutableStateOf(target) }
    var leaving by remember { mutableStateOf<List<T>>(emptyList()) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(target) {
        val from = shown
        if (target == from) return@LaunchedEffect
        if (cut()) {
            leaving = emptyList()
            shown = target
            progress.snapTo(1f)
            onFadeStart(target)
            onShown(target)
            return@LaunchedEffect
        }
        leaving = listOf(from)
        shown = target
        progress.snapTo(0f)
        if (settleFirst(from, target)) settle() else repeat(BUILD_FRAMES) { withFrameNanos { } }
        ready(from, target)
        onFadeStart(target)
        progress.steadyTo(1f, durationMs(from, target))
        leaving = emptyList()
        onShown(target)
    }
    Box(modifier) {
        // One keyed loop, so a screen keeps its state when it starts to leave.
        for (item in leaving + listOf(shown)) {
            key(item) {
                val goes = item != shown
                Box(
                    Modifier.fillMaxSize().graphicsLayer {
                        val p = progress.value
                        alpha = when {
                            goes -> (1f - 2f * p).coerceAtLeast(0f)
                            // Drawn unseen until the change begins, so its pictures reach the graphics chip then.
                            p == 0f -> BARELY_THERE
                            else -> (2f * p - 1f).coerceAtLeast(0f)
                        }
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                    },
                ) { content(item) }
            }
        }
    }
}

/** The frames a new screen is built and drawn in, unseen, when it is not waited for until frames come on time. */
private const val BUILD_FRAMES = 4

/**
 * One page fading into another in the same place, both seen at once, with the side menu's length and easing. The new
 * page is first built and drawn unseen, and the fade then goes at a steady pace ([steadyTo]): the first time a page is
 * shown its building takes longer than the whole fade, which on the clock was then over in one frame.
 */
@Composable
internal fun <T : Any> SteadyCrossfade(target: T, content: @Composable (T) -> Unit) {
    val pages = remember { mutableStateListOf(target) }
    val light = remember { mutableStateMapOf(target to 1f) }
    LaunchedEffect(target) {
        if (pages.size == 1 && pages[0] == target) return@LaunchedEffect
        if (target !in pages) {
            light[target] = 0f
            pages += target
            repeat(BUILD_FRAMES) { withFrameNanos { } }
        }
        // From where each page stands: a press back in the middle of a fade turns it round without a jump.
        val from = pages.associateWith { light[it] ?: 0f }
        val along = Animatable(0f)
        val length = if (AppGraph.settings.reduceMotion) 0 else RAIL_MS
        along.steadyTo(1f, length) { p ->
            for ((page, start) in from) light[page] = start + ((if (page == target) 1f else 0f) - start) * p
        }
        pages.removeAll { it != target }
        light.keys.retainAll { it == target }
    }
    Box {
        for (page in pages) {
            key(page) {
                Box(Modifier.graphicsLayer { alpha = (light[page] ?: 0f).coerceAtLeast(BARELY_THERE) }) { content(page) }
            }
        }
    }
}

/**
 * Leaves a screen as [ScreenLeave.run] does when it crosses: a picture of it fades over the next one. The picture fades
 * at a steady pace ([steadyTo]), for a way that is most often gone the first time after the app was put on the TV.
 */
internal fun ScreenLeave.crossSteadily(action: () -> Unit) {
    val picture = layer
    val launcher = scope
    if (picture == null || launcher == null || running || shown != null || AppGraph.settings.reduceMotion) return action()
    launcher.launch {
        val bitmap = runCatching { picture.toImageBitmap() }.getOrNull()
        if (bitmap != null) {
            alpha.snapTo(1f)
            inPage = false
            crossingSteadily = true
            shown = bitmap
        }
        try {
            action()
            if (bitmap != null) {
                withTimeoutOrNull(CROSS_BUILD_MS) { settle(calmFrames = 4, maxFrames = 40) }
                alpha.steadyTo(0f, PAGE_FADE_MS)
            }
        } finally {
            if (shown === bitmap) shown = null
            crossingSteadily = false
        }
    }
}

/** True while [crossSteadily] runs: its picture is then whole, with the page colour under it, so the next page never shows through. */
internal var crossingSteadily by mutableStateOf(false)
    private set

/** The longest the picture stands still over the next screen while that is built, in milliseconds. */
private const val CROSS_BUILD_MS = 450L
