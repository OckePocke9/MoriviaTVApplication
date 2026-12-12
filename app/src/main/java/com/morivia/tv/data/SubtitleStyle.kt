package com.morivia.tv.data

import org.json.JSONObject

/** The finer points of how Morivia draws subtitle words. Colours are names, see the player. */
data class SubtitleStyle(
    val font: String = FONT_APP,
    val textAlpha: Int = 100,
    val outlineColor: String = "black",
    /** 1 thin, 2 normal, 3 thick. */
    val outlineWidth: Int = 2,
    val backColor: String = "black",
    val backAlpha: Int = 65,
    val corner: Int = 8,
    val shadow: Boolean = true,
    /** The words' colour over HDR pictures; empty keeps the usual one. */
    val hdrColor: String = "",
    val hdrBrightness: Int = 100,
) {
    fun toJson(): String = JSONObject()
        .put("font", font).put("textAlpha", textAlpha)
        .put("outlineColor", outlineColor).put("outlineWidth", outlineWidth)
        .put("backColor", backColor).put("backAlpha", backAlpha)
        .put("corner", corner).put("shadow", shadow)
        .put("hdrColor", hdrColor).put("hdrBrightness", hdrBrightness)
        .toString()

    companion object {
        const val FONT_APP = "app"
        const val FONT_SERIF = "serif"
        const val FONT_MONO = "mono"
        /** The font sent from the phone, see [SubtitleFont]. */
        const val FONT_OWN = "own"

        fun fromJson(text: String?): SubtitleStyle {
            val o = text?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return SubtitleStyle()
            val d = SubtitleStyle()
            return SubtitleStyle(
                font = o.optString("font", d.font),
                textAlpha = o.optInt("textAlpha", d.textAlpha),
                outlineColor = o.optString("outlineColor", d.outlineColor),
                outlineWidth = o.optInt("outlineWidth", d.outlineWidth),
                backColor = o.optString("backColor", d.backColor),
                backAlpha = o.optInt("backAlpha", d.backAlpha),
                corner = o.optInt("corner", d.corner),
                shadow = o.optBoolean("shadow", d.shadow),
                hdrColor = o.optString("hdrColor", d.hdrColor),
                hdrBrightness = o.optInt("hdrBrightness", d.hdrBrightness),
            )
        }
    }
}
