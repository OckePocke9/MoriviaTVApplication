package com.morivia.tv.main

import androidx.compose.foundation.background
import com.morivia.tv.design.Reveal
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.PhonePageTexts
import com.morivia.tv.data.PhoneServer
import com.morivia.tv.data.ProfileSettings
import com.morivia.tv.data.SubtitleFont
import com.morivia.tv.data.SubtitleStyle
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaDialog
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.QrCode
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.SettingToggle

private val TEXT_COLORS = listOf(
    ProfileSettings.SUBTITLE_WHITE to R.string.color_white,
    ProfileSettings.SUBTITLE_YELLOW to R.string.color_yellow,
    ProfileSettings.SUBTITLE_CYAN to R.string.color_cyan,
    ProfileSettings.SUBTITLE_GREEN to R.string.color_green,
    "grey" to R.string.color_grey,
)
private val EDGE_COLORS = listOf("black" to R.string.color_black, "grey" to R.string.color_grey, "white" to R.string.color_white)
private val BACK_COLORS = listOf("black" to R.string.color_black, "grey" to R.string.color_grey, "blue" to R.string.color_blue)
private val FONTS = listOf(
    SubtitleStyle.FONT_APP to R.string.subtitle_font_app,
    SubtitleStyle.FONT_SERIF to R.string.subtitle_font_serif,
    SubtitleStyle.FONT_MONO to R.string.subtitle_font_mono,
)
private val OUTLINE_WIDTHS = listOf(1 to R.string.subtitle_thin, 2 to R.string.player_normal, 3 to R.string.subtitle_thick)

/** The colour a name in the subtitle settings stands for. */
internal fun subtitleColor(name: String): Color = when (name) {
    ProfileSettings.SUBTITLE_YELLOW -> Color(0xFFFFE066)
    ProfileSettings.SUBTITLE_CYAN -> Color(0xFF7FE9FF)
    ProfileSettings.SUBTITLE_GREEN -> Color(0xFF9CF59C)
    "grey" -> Color(0xFF9A9A9F)
    "blue" -> Color(0xFF0D1B3D)
    "black" -> Color.Black
    else -> Color.White
}

/** Subtitle words as the viewer wants them. [hdr] is set while the picture behind them is HDR. */
@Composable
internal fun SubtitleText(text: String, scale: Float, hdr: Boolean, modifier: Modifier = Modifier) {
    val settings = AppGraph.settings
    val style = settings.subtitleStyle
    var ink = subtitleColor(if (hdr && style.hdrColor.isNotEmpty()) style.hdrColor else settings.subtitleColor)
    if (hdr) {
        val level = style.hdrBrightness / 100f
        ink = Color(ink.red * level, ink.green * level, ink.blue * level)
    }
    val alpha = style.textAlpha / 100f
    val base = MoriviaText.Body.copy(
        fontSize = 22.sp * scale,
        lineHeight = 29.sp * scale,
        textAlign = TextAlign.Center,
        fontWeight = if (settings.subtitleBold) FontWeight.Bold else FontWeight.Normal,
    ).let {
        when (style.font) {
            SubtitleStyle.FONT_SERIF -> it.copy(fontFamily = FontFamily.Serif)
            SubtitleStyle.FONT_MONO -> it.copy(fontFamily = FontFamily.Monospace)
            SubtitleStyle.FONT_OWN -> SubtitleFont.typeface?.let { face -> it.copy(fontFamily = FontFamily(face)) } ?: it
            else -> it
        }
    }
    Box(
        modifier.then(
            if (settings.subtitleBackground) {
                Modifier
                    .background(subtitleColor(style.backColor).copy(alpha = style.backAlpha / 100f), RoundedCornerShape(style.corner.dp))
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            } else Modifier,
        ),
    ) {
        if (settings.subtitleOutline) {
            val width = when (style.outlineWidth) { 1 -> 3f; 3 -> 8f; else -> 5f }
            BasicText(text, style = base.copy(color = subtitleColor(style.outlineColor).copy(alpha = alpha), drawStyle = Stroke(width = width, join = StrokeJoin.Round)))
        }
        BasicText(
            text,
            style = base.copy(color = ink.copy(alpha = alpha), shadow = if (style.shadow) Shadow(Color.Black.copy(alpha = 0.6f * alpha), Offset(0f, 2f), 6f) else null),
        )
    }
}

/** The rows under "Subtitle style" in Settings, with a picture of the result above them. */
@Composable
internal fun SubtitleStyleRows() {
    val s = AppGraph.settings
    val style = s.subtitleStyle
    val d = AppGraph.defaults
    val usual = d.subtitleStyle
    val off = stringResource(R.string.player_off)

    Box(
        Modifier
            .fillMaxWidth()
            .height(120.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF2B4A63), Color(0xFFB08A62), Color(0xFF1B1F2A)))),
        contentAlignment = Alignment.BottomCenter,
    ) {
        SubtitleText(stringResource(R.string.subtitle_preview), s.subtitleSize / 100f, hdr = false, modifier = Modifier.padding(bottom = (14 + s.subtitleRaise * 20).dp))
    }

    @Composable
    fun <T> cycle(title: Int, options: List<Pair<T, Int>>, current: T, default: T, pick: (T) -> Unit) {
        val index = options.indexOfFirst { it.first == current }.coerceAtLeast(0)
        SettingRow(stringResource(title), subtitle = stringResource(options[index].second), isDefault = options[index].first == default, onClick = { pick(options[(index + 1) % options.size].first) })
    }

    @Composable
    fun percent(title: Int, levels: List<Int>, current: Int, default: Int, pick: (Int) -> Unit) {
        SettingRow(stringResource(title), subtitle = "$current %", isDefault = current == default, onClick = { pick(levels[(levels.indexOf(current) + 1) % levels.size]) })
    }

    val own = SubtitleFont.name != null
    var sending by remember { mutableStateOf(false) }
    cycle(R.string.subtitle_font, if (own) FONTS + (SubtitleStyle.FONT_OWN to R.string.subtitle_font_own) else FONTS, style.font, usual.font) { s.changeSubtitleStyle(style.copy(font = it)) }
    SettingRow(
        stringResource(R.string.subtitle_font_phone),
        subtitle = SubtitleFont.name ?: stringResource(R.string.subtitle_font_none),
        onClick = { sending = true },
    )
    if (sending) {
        FontFromPhone(
            onSaved = {
                sending = false
                s.changeSubtitleStyle(s.subtitleStyle.copy(font = SubtitleStyle.FONT_OWN))
                AppGraph.showNotice(R.string.phone_font_done)
            },
            onDismiss = { sending = false },
            onRemove = {
                sending = false
                SubtitleFont.remove()
                if (s.subtitleStyle.font == SubtitleStyle.FONT_OWN) s.changeSubtitleStyle(s.subtitleStyle.copy(font = SubtitleStyle.FONT_APP))
            },
        )
    }
    cycle(R.string.playback_subtitle_color, TEXT_COLORS, s.subtitleColor, d.subtitleColor, s::changeSubtitleColor)
    percent(R.string.subtitle_text_opacity, listOf(100, 85, 70, 55), style.textAlpha, usual.textAlpha) { s.changeSubtitleStyle(style.copy(textAlpha = it)) }
    SettingToggle(stringResource(R.string.playback_subtitle_bold), default = d.subtitleBold, checked = s.subtitleBold, onChange = s::changeSubtitleBold)
    SettingToggle(stringResource(R.string.playback_subtitle_outline), default = d.subtitleOutline, checked = s.subtitleOutline, onChange = s::changeSubtitleOutline)
    if (s.subtitleOutline) {
        cycle(R.string.subtitle_outline_color, EDGE_COLORS, style.outlineColor, usual.outlineColor) { s.changeSubtitleStyle(style.copy(outlineColor = it)) }
        cycle(R.string.subtitle_outline_width, OUTLINE_WIDTHS, style.outlineWidth, usual.outlineWidth) { s.changeSubtitleStyle(style.copy(outlineWidth = it)) }
    }
    SettingToggle(stringResource(R.string.playback_subtitle_background), default = d.subtitleBackground, checked = s.subtitleBackground, onChange = s::changeSubtitleBackground)
    Reveal(s.subtitleBackground) {
        cycle(R.string.subtitle_back_color, BACK_COLORS, style.backColor, usual.backColor) { s.changeSubtitleStyle(style.copy(backColor = it)) }
        percent(R.string.subtitle_back_opacity, listOf(35, 50, 65, 80, 100), style.backAlpha, usual.backAlpha) { s.changeSubtitleStyle(style.copy(backAlpha = it)) }
        val corners = listOf(0, 4, 8, 14)
        SettingRow(
            stringResource(R.string.subtitle_corners),
            subtitle = if (style.corner == 0) off else "${style.corner} dp",
            isDefault = style.corner == usual.corner,
            onClick = { s.changeSubtitleStyle(style.copy(corner = corners[(corners.indexOf(style.corner) + 1) % corners.size])) },
        )
    }
    SettingToggle(stringResource(R.string.subtitle_shadow), default = usual.shadow, checked = style.shadow, onChange = { s.changeSubtitleStyle(style.copy(shadow = it)) })
    SettingRow(
        stringResource(R.string.playback_subtitle_position),
        subtitle = stringResource(listOf(R.string.position_low, R.string.position_middle, R.string.position_high)[s.subtitleRaise.coerceIn(0, 2)]),
        isDefault = s.subtitleRaise == d.subtitleRaise,
        onClick = { s.changeSubtitleRaise((s.subtitleRaise + 1) % 3) },
    )
    cycle(R.string.subtitle_hdr_color, listOf("" to R.string.subtitle_hdr_same) + TEXT_COLORS, style.hdrColor, usual.hdrColor) { s.changeSubtitleStyle(style.copy(hdrColor = it)) }
    percent(R.string.subtitle_hdr_brightness, listOf(100, 80, 65, 50), style.hdrBrightness, usual.hdrBrightness) { s.changeSubtitleStyle(style.copy(hdrBrightness = it)) }
    SettingRow(stringResource(R.string.subtitle_reset), onClick = s::resetSubtitleStyle)
}

/** A code to scan; the phone's page sends a font file to the TV. */
@Composable
private fun FontFromPhone(onSaved: () -> Unit, onDismiss: () -> Unit, onRemove: () -> Unit) {
    val texts = PhonePageTexts(
        title = "Morivia",
        addons = "",
        address = "",
        add = "",
        collections = "",
        import = "",
        send = stringResource(R.string.phone_page_send),
        sent = stringResource(R.string.phone_font_done),
        plugins = "",
        font = stringResource(R.string.phone_font_pick),
        fontBad = stringResource(R.string.phone_font_bad),
    )
    var saved by remember { mutableStateOf(false) }
    val server = remember {
        PhoneServer(texts, emptyList(), emptyList(), emptyList(), onFont = { bytes -> SubtitleFont.save(bytes).also { if (it) saved = true } }) {}
    }
    DisposableEffect(server) { onDispose { server.close() } }
    // The page's answer reaches the phone before the server goes.
    LaunchedEffect(saved) {
        if (saved) {
            kotlinx.coroutines.delay(800)
            onSaved()
        }
    }
    val button = remember { FocusRequester() }
    MoriviaDialog(onDismiss = onDismiss, width = 640.dp) {
        LaunchedEffect(Unit) { runCatching { button.requestFocus() } }
        BasicText(stringResource(R.string.subtitle_font_phone), style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(18.dp))
        val url = server.url
        if (url == null) {
            BasicText(stringResource(R.string.phone_no_network), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(190.dp).clip(RoundedCornerShape(14.dp)).background(Color.White).padding(14.dp)) {
                    QrCode(url, Modifier.fillMaxSize())
                }
                Spacer(Modifier.width(24.dp))
                Column {
                    BasicText(stringResource(R.string.phone_font_scan), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
                    Spacer(Modifier.height(12.dp))
                    BasicText(url, style = MoriviaText.Small.copy(color = Color.White))
                }
            }
        }
        Spacer(Modifier.height(22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CapsuleButton(stringResource(R.string.addons_close), onClick = onDismiss, modifier = Modifier.focusRequester(button))
            if (SubtitleFont.name != null) CapsuleButton(stringResource(R.string.subtitle_font_remove), onClick = onRemove)
        }
    }
}
