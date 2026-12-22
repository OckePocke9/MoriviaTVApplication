package com.morivia.tv.design

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.luminance
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Morivia's own drawn profile pictures, by the name that is stored with a profile. */
val MORIVIA_AVATARS = listOf(
    "cat", "dog", "fox", "bear", "panda", "rabbit", "owl", "penguin", "robot", "alien", "ghost", "rocket", "star",
)

private val FLAME = Color(0xFFFFA23A)

/** Draws the picture called [name] inside a circle already filled with the profile's colours. */
@Composable
fun AvatarPicture(name: String, ink: Color, modifier: Modifier = Modifier) {
    val detail = if (ink.luminance() > 0.4f) Color(0xFF191A21) else Color.White
    // A picture from the account server's catalog (379) is drawn from its steps; the built-in ones as always.
    val steps = com.morivia.tv.data.AvatarCatalog.drawing(name)
    Canvas(modifier) {
        if (steps != null) drawCatalogArt(steps, ink, detail) else Pen(this, ink, detail).draw(name)
    }
}

/** Draws a catalog picture's steps (already checked and kept inside the picture) at this canvas's size. */
private fun DrawScope.drawCatalogArt(steps: List<com.morivia.tv.data.ArtOp>, ink: Color, detail: Color) {
    val s = size.minDimension
    for (op in steps) {
        val base = when (op.color) {
            com.morivia.tv.data.ArtColor.INK -> ink
            com.morivia.tv.data.ArtColor.DETAIL -> detail
            com.morivia.tv.data.ArtColor.FLAME -> FLAME
        }
        val color = base.copy(alpha = base.alpha * op.alpha)
        rotate(op.turn, Offset(op.pivotX * s, op.pivotY * s)) {
            when (op) {
                is com.morivia.tv.data.ArtOp.Dot -> drawCircle(color, op.r * s, Offset(op.x * s, op.y * s))
                is com.morivia.tv.data.ArtOp.Oval -> drawOval(color, Offset(op.left * s, op.top * s), Size(op.width * s, op.height * s))
                is com.morivia.tv.data.ArtOp.Box ->
                    drawRoundRect(color, Offset(op.left * s, op.top * s), Size(op.width * s, op.height * s), CornerRadius(op.corner * s))
                is com.morivia.tv.data.ArtOp.Line ->
                    drawLine(color, Offset(op.x1 * s, op.y1 * s), Offset(op.x2 * s, op.y2 * s), op.width * s, StrokeCap.Round)
                is com.morivia.tv.data.ArtOp.Arc -> drawArc(
                    color, op.start, op.sweep, false, Offset(op.left * s, op.top * s), Size(op.width * s, op.height * s),
                    style = Stroke(op.stroke * s, cap = StrokeCap.Round),
                )
                is com.morivia.tv.data.ArtOp.Shape -> {
                    val path = Path()
                    op.points.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x * s, y * s) else path.lineTo(x * s, y * s) }
                    path.close()
                    drawPath(path, color)
                }
                is com.morivia.tv.data.ArtOp.Path -> {
                    val path = Path()
                    for ((kind, v) in op.steps) when (kind) {
                        'M' -> path.moveTo(v[0] * s, v[1] * s)
                        'L' -> path.lineTo(v[0] * s, v[1] * s)
                        'C' -> path.cubicTo(v[0] * s, v[1] * s, v[2] * s, v[3] * s, v[4] * s, v[5] * s)
                        'Q' -> path.quadraticTo(v[0] * s, v[1] * s, v[2] * s, v[3] * s)
                        'Z' -> path.close()
                    }
                    drawPath(path, color)
                }
            }
        }
    }
}

/** Shapes given as fractions of the picture's side, so one drawing fits every size. */
private class Pen(private val scope: DrawScope, private val ink: Color, private val detail: Color) {
    private val s = scope.size.minDimension

    private fun at(x: Float, y: Float) = Offset(x * s, y * s)

    private fun dot(x: Float, y: Float, r: Float, color: Color = ink) = scope.drawCircle(color, r * s, at(x, y))

    private fun oval(left: Float, top: Float, width: Float, height: Float, color: Color = ink) =
        scope.drawOval(color, at(left, top), Size(width * s, height * s))

    private fun box(left: Float, top: Float, width: Float, height: Float, corner: Float, color: Color = ink) =
        scope.drawRoundRect(color, at(left, top), Size(width * s, height * s), CornerRadius(corner * s))

    private fun shape(color: Color, vararg points: Pair<Float, Float>) {
        val path = Path()
        points.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x * s, y * s) else path.lineTo(x * s, y * s) }
        path.close()
        scope.drawPath(path, color)
    }

    private fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, color: Color = detail) =
        scope.drawLine(color, at(x1, y1), at(x2, y2), width * s, StrokeCap.Round)

    private fun eyes(y: Float, apart: Float = 0.1f, r: Float = 0.035f, color: Color = detail) {
        dot(0.5f - apart, y, r, color)
        dot(0.5f + apart, y, r, color)
    }

    fun draw(name: String) {
        when (name) {
            "cat" -> {
                shape(ink, 0.24f to 0.52f, 0.25f to 0.19f, 0.47f to 0.33f)
                shape(ink, 0.76f to 0.52f, 0.75f to 0.19f, 0.53f to 0.33f)
                dot(0.5f, 0.56f, 0.265f)
                eyes(0.52f)
                shape(detail, 0.465f to 0.61f, 0.535f to 0.61f, 0.5f to 0.655f)
                listOf(0.62f, 0.69f).forEach {
                    line(0.27f, it, 0.39f, 0.65f, 0.012f)
                    line(0.73f, it, 0.61f, 0.65f, 0.012f)
                }
            }
            "dog" -> {
                dot(0.5f, 0.54f, 0.26f)
                scope.rotate(18f, at(0.27f, 0.47f)) { oval(0.18f, 0.28f, 0.18f, 0.40f, ink.copy(alpha = 0.7f)) }
                scope.rotate(-18f, at(0.73f, 0.47f)) { oval(0.64f, 0.28f, 0.18f, 0.40f, ink.copy(alpha = 0.7f)) }
                eyes(0.50f)
                oval(0.43f, 0.59f, 0.14f, 0.09f, detail)
                line(0.5f, 0.66f, 0.5f, 0.72f, 0.018f)
            }
            "fox" -> {
                shape(ink, 0.19f to 0.18f, 0.39f to 0.33f, 0.61f to 0.33f, 0.81f to 0.18f, 0.79f to 0.52f, 0.5f to 0.83f, 0.21f to 0.52f)
                shape(detail.copy(alpha = 0.16f), 0.21f to 0.52f, 0.43f to 0.62f, 0.5f to 0.83f)
                shape(detail.copy(alpha = 0.16f), 0.79f to 0.52f, 0.57f to 0.62f, 0.5f to 0.83f)
                eyes(0.50f, apart = 0.12f)
                dot(0.5f, 0.76f, 0.04f, detail)
            }
            "bear" -> {
                dot(0.29f, 0.32f, 0.115f)
                dot(0.71f, 0.32f, 0.115f)
                dot(0.29f, 0.32f, 0.05f, detail.copy(alpha = 0.3f))
                dot(0.71f, 0.32f, 0.05f, detail.copy(alpha = 0.3f))
                dot(0.5f, 0.56f, 0.28f)
                oval(0.37f, 0.56f, 0.26f, 0.20f, detail.copy(alpha = 0.16f))
                eyes(0.50f)
                oval(0.45f, 0.59f, 0.10f, 0.07f, detail)
            }
            "panda" -> {
                dot(0.28f, 0.31f, 0.12f, detail)
                dot(0.72f, 0.31f, 0.12f, detail)
                dot(0.5f, 0.56f, 0.28f)
                scope.rotate(35f, at(0.39f, 0.52f)) { oval(0.33f, 0.43f, 0.12f, 0.18f, detail) }
                scope.rotate(-35f, at(0.61f, 0.52f)) { oval(0.55f, 0.43f, 0.12f, 0.18f, detail) }
                eyes(0.52f, apart = 0.105f, r = 0.028f, color = ink)
                oval(0.455f, 0.64f, 0.09f, 0.055f, detail)
            }
            "rabbit" -> {
                scope.rotate(-9f, at(0.39f, 0.45f)) {
                    oval(0.32f, 0.11f, 0.14f, 0.40f)
                    oval(0.36f, 0.17f, 0.06f, 0.24f, detail.copy(alpha = 0.22f))
                }
                scope.rotate(9f, at(0.61f, 0.45f)) {
                    oval(0.54f, 0.11f, 0.14f, 0.40f)
                    oval(0.58f, 0.17f, 0.06f, 0.24f, detail.copy(alpha = 0.22f))
                }
                dot(0.5f, 0.62f, 0.23f)
                eyes(0.59f, apart = 0.09f)
                shape(detail, 0.47f to 0.67f, 0.53f to 0.67f, 0.5f to 0.705f)
                line(0.5f, 0.70f, 0.5f, 0.75f, 0.015f)
            }
            "owl" -> {
                shape(ink, 0.24f to 0.18f, 0.46f to 0.29f, 0.25f to 0.46f)
                shape(ink, 0.76f to 0.18f, 0.54f to 0.29f, 0.75f to 0.46f)
                box(0.24f, 0.25f, 0.52f, 0.58f, 0.25f)
                eyes(0.47f, apart = 0.125f, r = 0.11f)
                eyes(0.47f, apart = 0.125f, r = 0.042f, color = ink)
                shape(FLAME, 0.45f to 0.57f, 0.55f to 0.57f, 0.5f to 0.66f)
                listOf(0.72f, 0.77f).forEach { line(0.42f, it, 0.58f, it, 0.016f) }
            }
            "penguin" -> {
                oval(0.26f, 0.15f, 0.48f, 0.70f, detail)
                oval(0.33f, 0.39f, 0.34f, 0.42f)
                eyes(0.33f, apart = 0.085f, r = 0.055f, color = ink)
                eyes(0.33f, apart = 0.085f, r = 0.026f)
                shape(FLAME, 0.43f to 0.40f, 0.57f to 0.40f, 0.5f to 0.48f)
                oval(0.34f, 0.80f, 0.13f, 0.07f, FLAME)
                oval(0.53f, 0.80f, 0.13f, 0.07f, FLAME)
            }
            "robot" -> {
                line(0.5f, 0.19f, 0.5f, 0.30f, 0.035f, ink)
                dot(0.5f, 0.18f, 0.05f)
                box(0.16f, 0.43f, 0.08f, 0.18f, 0.03f)
                box(0.76f, 0.43f, 0.08f, 0.18f, 0.03f)
                box(0.25f, 0.29f, 0.50f, 0.47f, 0.10f)
                eyes(0.47f, r = 0.062f)
                box(0.37f, 0.61f, 0.26f, 0.065f, 0.03f, detail)
            }
            "alien" -> {
                oval(0.23f, 0.17f, 0.54f, 0.50f)
                shape(ink, 0.26f to 0.50f, 0.74f to 0.50f, 0.57f to 0.80f, 0.5f to 0.84f, 0.43f to 0.80f)
                scope.rotate(38f, at(0.38f, 0.49f)) { oval(0.32f, 0.38f, 0.12f, 0.22f, detail) }
                scope.rotate(-38f, at(0.62f, 0.49f)) { oval(0.56f, 0.38f, 0.12f, 0.22f, detail) }
                line(0.46f, 0.71f, 0.54f, 0.71f, 0.018f)
            }
            "ghost" -> {
                val body = Path().apply {
                    moveTo(0.27f * s, 0.82f * s)
                    lineTo(0.27f * s, 0.42f * s)
                    cubicTo(0.27f * s, 0.11f * s, 0.73f * s, 0.11f * s, 0.73f * s, 0.42f * s)
                    lineTo(0.73f * s, 0.82f * s)
                    quadraticTo(0.655f * s, 0.70f * s, 0.58f * s, 0.80f * s)
                    quadraticTo(0.50f * s, 0.70f * s, 0.42f * s, 0.80f * s)
                    quadraticTo(0.345f * s, 0.70f * s, 0.27f * s, 0.82f * s)
                    close()
                }
                scope.drawPath(body, ink)
                oval(0.37f, 0.38f, 0.09f, 0.13f, detail)
                oval(0.54f, 0.38f, 0.09f, 0.13f, detail)
                oval(0.455f, 0.57f, 0.09f, 0.08f, detail)
            }
            "rocket" -> {
                shape(FLAME, 0.43f to 0.69f, 0.57f to 0.69f, 0.5f to 0.87f)
                shape(ink.copy(alpha = 0.75f), 0.40f to 0.48f, 0.25f to 0.72f, 0.41f to 0.68f)
                shape(ink.copy(alpha = 0.75f), 0.60f to 0.48f, 0.75f to 0.72f, 0.59f to 0.68f)
                val body = Path().apply {
                    moveTo(0.5f * s, 0.12f * s)
                    cubicTo(0.70f * s, 0.28f * s, 0.66f * s, 0.54f * s, 0.60f * s, 0.70f * s)
                    lineTo(0.40f * s, 0.70f * s)
                    cubicTo(0.34f * s, 0.54f * s, 0.30f * s, 0.28f * s, 0.5f * s, 0.12f * s)
                    close()
                }
                scope.drawPath(body, ink)
                dot(0.5f, 0.38f, 0.08f, detail)
                dot(0.5f, 0.38f, 0.045f, ink.copy(alpha = 0.55f))
            }
            "star" -> {
                val points = Array(10) { i ->
                    val angle = -PI / 2 + i * PI / 5
                    val r = if (i % 2 == 0) 0.37f else 0.18f
                    (0.5f + r * cos(angle).toFloat()) to (0.54f + r * sin(angle).toFloat())
                }
                shape(ink, *points)
                eyes(0.52f, apart = 0.065f, r = 0.03f)
                scope.drawArc(detail, 20f, 140f, false, at(0.43f, 0.53f), Size(0.14f * s, 0.10f * s), style = Stroke(0.022f * s, cap = StrokeCap.Round))
            }
        }
    }
}
