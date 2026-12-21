package com.morivia.tv.design

import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Morivia's own line icons, drawn on a 24 × 24 grid with a 2-unit round stroke. */
object MoriviaIcons {
    private fun icon(name: String, mirrored: Boolean = false, block: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = mirrored).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = block,
            )
        }.build()

    private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
        moveTo(cx + r, cy)
        arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = cx - r, y1 = cy)
        arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = cx + r, y1 = cy)
        close()
    }

    val Home = icon("home") {
        moveTo(4f, 10.5f); lineTo(12f, 4f); lineTo(20f, 10.5f)
        moveTo(6f, 9f); verticalLineTo(20f); horizontalLineTo(10f); verticalLineTo(14.5f)
        horizontalLineTo(14f); verticalLineTo(20f); horizontalLineTo(18f); verticalLineTo(9f)
    }

    val Search = icon("search") {
        circle(10.5f, 10.5f, 6f)
        moveTo(15f, 15f); lineTo(20f, 20f)
    }

    val Mic = icon("mic") {
        moveTo(9f, 6f); arcTo(3f, 3f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 15f, y1 = 6f)
        verticalLineTo(11f); arcTo(3f, 3f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 9f, y1 = 11f); close()
        moveTo(5.5f, 11f); arcTo(6.5f, 6.5f, 0f, isMoreThanHalf = false, isPositiveArc = false, x1 = 18.5f, y1 = 11f)
        moveTo(12f, 17.5f); verticalLineTo(21f)
    }

    val Check = icon("check") {
        moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 7f)
    }

    val ChevronDown = icon("chevron_down") {
        moveTo(6f, 9.5f); lineTo(12f, 15.5f); lineTo(18f, 9.5f)
    }

    val People = icon("people") {
        circle(9f, 8.5f, 3.5f)
        moveTo(3f, 20f); arcTo(6f, 6f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 15f, y1 = 20f)
        moveTo(16f, 5.2f); arcTo(3.5f, 3.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 16f, y1 = 11.8f)
        moveTo(17.5f, 14.5f); arcTo(6f, 6f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 21f, y1 = 20f)
    }

    val Play = icon("play") {
        moveTo(8f, 5.5f); lineTo(18.5f, 12f); lineTo(8f, 18.5f); close()
    }

    val Pause = icon("pause") {
        moveTo(9f, 5.5f); verticalLineTo(18.5f)
        moveTo(15f, 5.5f); verticalLineTo(18.5f)
    }

    val Next = icon("next") {
        moveTo(6f, 5.5f); lineTo(15f, 12f); lineTo(6f, 18.5f); close()
        moveTo(18.5f, 5.5f); verticalLineTo(18.5f)
    }

    val Subtitles = icon("subtitles") {
        moveTo(5f, 5f); horizontalLineTo(19f)
        arcTo(2f, 2f, 0f, false, true, 21f, 7f); verticalLineTo(17f)
        arcTo(2f, 2f, 0f, false, true, 19f, 19f); horizontalLineTo(5f)
        arcTo(2f, 2f, 0f, false, true, 3f, 17f); verticalLineTo(7f)
        arcTo(2f, 2f, 0f, false, true, 5f, 5f); close()
        moveTo(7f, 12.5f); horizontalLineTo(10f); moveTo(13f, 12.5f); horizontalLineTo(17f)
        moveTo(7f, 15.5f); horizontalLineTo(13f); moveTo(16f, 15.5f); horizontalLineTo(17f)
    }

    val Audio = icon("audio") {
        moveTo(4f, 9.5f); horizontalLineTo(7.5f); lineTo(12f, 5.5f); verticalLineTo(18.5f); lineTo(7.5f, 14.5f)
        horizontalLineTo(4f); close()
        moveTo(15.5f, 9f); arcTo(4f, 4f, 0f, false, true, 15.5f, 15f)
        moveTo(18f, 6.5f); arcTo(7.5f, 7.5f, 0f, false, true, 18f, 17.5f)
    }

    val Speed = icon("speed") {
        moveTo(4.5f, 17f); arcTo(8.5f, 8.5f, 0f, true, true, 19.5f, 17f)
        moveTo(12f, 14f); lineTo(16f, 9.5f)
        circle(12f, 14f, 1f)
    }

    val Chapters = icon("chapters") {
        moveTo(6f, 4f); horizontalLineTo(18f); verticalLineTo(20f); lineTo(12f, 16f); lineTo(6f, 20f); close()
    }

    val Aspect = icon("aspect") {
        moveTo(3.5f, 9f); verticalLineTo(5.5f); horizontalLineTo(7.5f)
        moveTo(16.5f, 5.5f); horizontalLineTo(20.5f); verticalLineTo(9f)
        moveTo(20.5f, 15f); verticalLineTo(18.5f); horizontalLineTo(16.5f)
        moveTo(7.5f, 18.5f); horizontalLineTo(3.5f); verticalLineTo(15f)
    }

    val Sources = icon("sources") {
        moveTo(12f, 4f); lineTo(20.5f, 8.5f); lineTo(12f, 13f); lineTo(3.5f, 8.5f); close()
        moveTo(3.5f, 12.5f); lineTo(12f, 17f); lineTo(20.5f, 12.5f)
        moveTo(3.5f, 16f); lineTo(12f, 20.5f); lineTo(20.5f, 16f)
    }

    val Episodes = icon("episodes") {
        moveTo(4f, 6f); horizontalLineTo(5f); moveTo(9f, 6f); horizontalLineTo(20f)
        moveTo(4f, 12f); horizontalLineTo(5f); moveTo(9f, 12f); horizontalLineTo(20f)
        moveTo(4f, 18f); horizontalLineTo(5f); moveTo(9f, 18f); horizontalLineTo(20f)
    }

    val Discover = icon("discover") {
        circle(12f, 12f, 9f)
        moveTo(15.5f, 8.5f); lineTo(13.4f, 13.4f); lineTo(8.5f, 15.5f); lineTo(10.6f, 10.6f); close()
    }

    val Movies = icon("movies") {
        moveTo(5f, 5f); horizontalLineTo(19f); verticalLineTo(19f); horizontalLineTo(5f); close()
        moveTo(9f, 5f); verticalLineTo(19f)
        moveTo(15f, 5f); verticalLineTo(19f)
        moveTo(5f, 9.5f); horizontalLineTo(9f); moveTo(5f, 14.5f); horizontalLineTo(9f)
        moveTo(15f, 9.5f); horizontalLineTo(19f); moveTo(15f, 14.5f); horizontalLineTo(19f)
    }

    val Series = icon("series") {
        moveTo(4f, 8f); horizontalLineTo(20f); verticalLineTo(19f); horizontalLineTo(4f); close()
        moveTo(8.5f, 3.5f); lineTo(12f, 8f); lineTo(15.5f, 3.5f)
    }

    val Live = icon("live") {
        moveTo(3.5f, 6f); horizontalLineTo(20.5f); verticalLineTo(17.5f); horizontalLineTo(3.5f); close()
        moveTo(9f, 21f); horizontalLineTo(15f)
        circle(12f, 11.75f, 2.5f)
    }

    val Library = icon("library") {
        moveTo(6.5f, 4f); horizontalLineTo(17.5f); verticalLineTo(20f); lineTo(12f, 16f); lineTo(6.5f, 20f); close()
    }

    val Settings = icon("settings") {
        moveTo(4f, 7f); horizontalLineTo(7.5f); moveTo(12.5f, 7f); horizontalLineTo(20f)
        circle(10f, 7f, 2.5f)
        moveTo(4f, 17f); horizontalLineTo(11.5f); moveTo(16.5f, 17f); horizontalLineTo(20f)
        circle(14f, 17f, 2.5f)
    }

    val Lock = icon("lock") {
        moveTo(6f, 11f); horizontalLineTo(18f); verticalLineTo(20f); horizontalLineTo(6f); close()
        moveTo(8.5f, 11f); verticalLineTo(8f); arcTo(3.5f, 3.5f, 0f, false, true, 15.5f, 8f); verticalLineTo(11f)
    }

    val Backspace = icon("backspace") {
        moveTo(9f, 5f); horizontalLineTo(20f); verticalLineTo(19f); horizontalLineTo(9f); lineTo(3f, 12f); close()
        moveTo(12f, 9f); lineTo(17f, 15f); moveTo(17f, 9f); lineTo(12f, 15f)
    }

    val Plus = icon("plus") {
        moveTo(12f, 4f); verticalLineTo(20f)
        moveTo(4f, 12f); horizontalLineTo(20f)
    }

    val Close = icon("close") {
        moveTo(6f, 6f); lineTo(18f, 18f)
        moveTo(18f, 6f); lineTo(6f, 18f)
    }

    val More = icon("more") {
        circle(5f, 12f, 1.2f)
        circle(12f, 12f, 1.2f)
        circle(19f, 12f, 1.2f)
    }

    val Info = icon("info") {
        circle(12f, 12f, 9f)
        moveTo(12f, 11f); verticalLineTo(16.5f)
        moveTo(12f, 7.6f); lineTo(12f, 7.7f)
    }

    val ChevronRight = icon("chevron_right", mirrored = true) {
        moveTo(9.5f, 5.5f); lineTo(16f, 12f); lineTo(9.5f, 18.5f)
    }

    val Refresh = icon("refresh") {
        moveTo(19.5f, 12f)
        arcTo(7.5f, 7.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 16.8f, y1 = 6.2f)
        moveTo(19.5f, 4.5f); verticalLineTo(9f); horizontalLineTo(15f)
    }
}
