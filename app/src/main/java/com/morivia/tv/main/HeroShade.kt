package com.morivia.tv.main

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import coil3.size.Dimension
import coil3.size.Size
import coil3.transform.Transformation

/**
 * Paints the hero's shading (dark at the start edge and along the bottom) into the
 * picture once, when it is decoded off the main thread. Drawn as overlays they were
 * two more full-screen layers every frame, which held a Google TV Streamer's GPU
 * to about 40 frames a second whenever the hero changed.
 *
 * The picture is cropped to the box's shape first (top centre, like the old
 * ContentScale.Crop with TopCenter), so the shading lands where it did before.
 */
class HeroShade(
    private val background: Int,
    private val bottomAlpha: Float,
    private val rtl: Boolean,
    // Position and opacity of the page colour across the picture, from the start edge.
    private val across: List<Pair<Float, Float>> = listOf(0f to 1f, 0.28f to 0.86f, 0.62f to 0.2f, 1f to 0f),
    // Keep the top of a tall picture (the hero) or its middle (the details page).
    private val keepTop: Boolean = true,
) : Transformation() {

    override val cacheKey: String = "heroShade:$background:$bottomAlpha:$rtl:$across:$keepTop"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val width = (size.width as? Dimension.Pixels)?.px
        val height = (size.height as? Dimension.Pixels)?.px
        val aspect = if (width != null && height != null && width > 0 && height > 0) {
            width.toFloat() / height
        } else {
            input.width.toFloat() / input.height
        }
        val source = if (input.width.toFloat() / input.height > aspect) {
            // Wider than the box: keep the middle.
            val w = (input.height * aspect).toInt().coerceIn(1, input.width)
            val left = (input.width - w) / 2
            Rect(left, 0, left + w, input.height)
        } else {
            // Taller than the box: keep the top, or the middle.
            val h = (input.width / aspect).toInt().coerceIn(1, input.height)
            val top = if (keepTop) 0 else (input.height - h) / 2
            Rect(0, top, input.width, top + h)
        }
        val out = createBitmap(source.width(), source.height())
        val canvas = Canvas(out)
        val w = out.width.toFloat()
        val h = out.height.toFloat()
        canvas.drawBitmap(input, source, Rect(0, 0, out.width, out.height), Paint(Paint.FILTER_BITMAP_FLAG))

        fun tone(alpha: Float) = ColorUtils.setAlphaComponent(background, (alpha * 255).toInt())
        val sideways = Paint().apply {
            shader = LinearGradient(
                if (rtl) w else 0f, 0f, if (rtl) 0f else w, 0f,
                across.map { tone(it.second) }.toIntArray(),
                across.map { it.first }.toFloatArray(),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w, h, sideways)
        val top = h * 0.45f
        val down = Paint().apply {
            shader = LinearGradient(0f, top, 0f, h, tone(0f), tone(bottomAlpha), Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, top, w, h, down)
        return out
    }
}
