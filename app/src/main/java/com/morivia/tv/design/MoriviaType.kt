package com.morivia.tv.design

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.sp
import com.morivia.tv.R

@OptIn(ExperimentalTextApi::class)
private fun weighted(res: Int, weight: Int) = Font(
    resId = res,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

/** The profile's typeface choice, set by its settings; text styles read it so a change redraws the app. */
object MoriviaFonts {
    var choice by mutableStateOf("morivia")
}

private val JakartaHeadings = FontFamily(
    weighted(R.font.plus_jakarta_sans, 600),
    weighted(R.font.plus_jakarta_sans, 700),
    weighted(R.font.plus_jakarta_sans, 800),
)

private val JakartaBody = FontFamily(
    weighted(R.font.plus_jakarta_sans, 400),
    weighted(R.font.plus_jakarta_sans, 500),
    weighted(R.font.plus_jakarta_sans, 600),
    weighted(R.font.plus_jakarta_sans, 700),
)

/** Plus Jakarta Sans: the wordmark and headings; the device's own typeface when the viewer chose it. */
val JakartaSans: FontFamily
    get() = if (MoriviaFonts.choice == "device") FontFamily.SansSerif else JakartaHeadings

/** Inter: body text, buttons and labels; Plus Jakarta Sans or the device's typeface when the viewer chose one. */
val Inter: FontFamily
    get() = when (MoriviaFonts.choice) {
        "device" -> FontFamily.SansSerif
        "jakarta" -> JakartaBody
        else -> InterFamily
    }

private val InterFamily = FontFamily(
    weighted(R.font.inter, 400),
    weighted(R.font.inter, 500),
    weighted(R.font.inter, 600),
    weighted(R.font.inter, 700),
)

/** Without contextual forms: Inter would otherwise show the x in "8x8" as a times sign, wrong in addresses and codes. */
// No joined letters either: "fi" as one sign hides the dot of the i.
private const val PLAIN = "calt 0, liga 0, clig 0"

object MoriviaText {
    val Display: TextStyle get() = TextStyle(fontFamily = JakartaSans, fontWeight = FontWeight.Bold, fontSize = 28.sp, fontFeatureSettings = PLAIN)
    val Title: TextStyle get() = TextStyle(fontFamily = JakartaSans, fontWeight = FontWeight.Bold, fontSize = 24.sp, fontFeatureSettings = PLAIN)
    val Heading: TextStyle get() = TextStyle(fontFamily = JakartaSans, fontWeight = FontWeight.Bold, fontSize = 18.sp, fontFeatureSettings = PLAIN)
    val RowTitle: TextStyle get() = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, fontFeatureSettings = PLAIN)
    val Body: TextStyle get() = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 14.sp, fontFeatureSettings = PLAIN)
    /** Text that comes from add-ons: it reads in its own direction, also when the app is right to left. */
    val Content: TextStyle get() = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 14.sp, fontFeatureSettings = PLAIN, textDirection = TextDirection.Content)
    val Small: TextStyle get() = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 13.sp, fontFeatureSettings = PLAIN)
    val Button: TextStyle get() = TextStyle(fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, fontFeatureSettings = PLAIN)
}

/** Joins short facts with dots. Each one is isolated, so "57 min" keeps its order in a right-to-left line. */
fun joinFacts(parts: List<String>): String = parts.joinToString("  ·  ") { "\u2068$it\u2069" }

/**
 * Reads the app's typefaces in every weight it uses and lays out [words] with them once, away from the screen's
 * thread: done as the app starts, the first screens' text no longer loads its typeface while the loading line moves.
 */
fun warmFonts(context: android.content.Context, words: List<String>) {
    val resolver = androidx.compose.ui.text.font.createFontFamilyResolver(context)
    listOf(JakartaHeadings to listOf(600, 700, 800), InterFamily to listOf(400, 500, 600, 700)).forEach { (family, weights) ->
        weights.forEach { weight ->
            runCatching {
                val typeface = resolver.resolve(family, FontWeight(weight)).value as? android.graphics.Typeface ?: return@runCatching
                val paint = android.graphics.Paint().apply { this.typeface = typeface; textSize = WARM_TEXT_PX }
                words.forEach { paint.measureText(it) }
            }
        }
    }
}

private const val WARM_TEXT_PX = 36f
