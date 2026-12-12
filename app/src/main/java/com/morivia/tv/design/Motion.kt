package com.morivia.tv.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import com.morivia.tv.AppGraph

/** How long focus takes to grow or shrink a card, in milliseconds. */
const val FOCUS_MS = 160

/**
 * The animation for focus moving onto or off an item. With "Fast navigation" on,
 * focus jumps without zooming.
 */
fun <T> focusMotion(durationMs: Int = FOCUS_MS): FiniteAnimationSpec<T> =
    if (AppGraph.settings.reduceMotion) snap() else tween(durationMs)

/** How much a focused item grows; with "Fast navigation" on it keeps its size. */
fun focusZoom(focused: Boolean, amount: Float): Float =
    if (focused && !AppGraph.settings.reduceMotion) amount else 1f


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
    content: @Composable (T) -> Unit,
) {
    var shown by remember { mutableStateOf(target) }
    var leaving by remember { mutableStateOf<List<T>>(emptyList()) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(target) {
        if (target == shown) return@LaunchedEffect
        leaving = listOf(shown)
        shown = target
        progress.snapTo(0f)
        if (prepare) repeat(PREPARE_FRAMES) { androidx.compose.runtime.withFrameNanos { } }
        progress.animateTo(1f, tween(durationMs))
        leaving = emptyList()
    }
    Box(modifier) {
        // One keyed loop, so a picture keeps its state when it starts to leave.
        for (item in leaving + listOf(shown)) {
            key(item) {
                val fadingOut = item != shown
                Box(Modifier.fillMaxSize().graphicsLayer {
                    val p = progress.value
                    // Alpha 0 is skipped when drawing, so the hidden picture costs nothing.
                    alpha = if (fadingOut) (1f - 2f * p).coerceAtLeast(0f) else (2f * p - 1f).coerceAtLeast(if (prepare) UNSEEN else 0f)
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                }) { content(item) }
            }
        }
    }
}

private const val PREPARE_FRAMES = 4
/** Too faint to see, but still drawn, so pictures are ready on the GPU before they fade in. */
private const val UNSEEN = 0.002f
