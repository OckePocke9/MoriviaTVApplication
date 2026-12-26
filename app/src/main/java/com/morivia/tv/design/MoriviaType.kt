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
    get() = familyFor(MoriviaFonts.choice, heading = true)

/** Inter: body text, buttons and labels; Plus Jakarta Sans or the device's typeface when the viewer chose one. */
val Inter: FontFamily
    get() = familyFor(MoriviaFonts.choice, heading = false)

/** The typeface of headings ([heading]) or of all other text for a typeface [choice]. */
internal fun familyFor(choice: String, heading: Boolean): FontFamily = when {
    choice == "device" -> FontFamily.SansSerif
    heading -> JakartaHeadings
    choice == "jakarta" -> JakartaBody
    else -> InterFamily
}

/**
 * The typeface the text under it keeps, whatever profile's settings come in meanwhile (384); null follows the
 * profile's. Set by [HoldText].
 */
val LocalHeldFont = androidx.compose.runtime.staticCompositionLocalOf<String?> { null }

/** [style] in the typeface held by [HoldText], for headings ([heading]) or other text; as it is where none is held. */
@androidx.compose.runtime.Composable
@androidx.compose.runtime.ReadOnlyComposable
fun heldStyle(style: TextStyle, heading: Boolean): TextStyle =
    LocalHeldFont.current?.let { style.copy(fontFamily = familyFor(it, heading)) } ?: style

/** [family] or, where [HoldText] holds a typeface, that one's for headings ([heading]) or other text. */
@androidx.compose.runtime.Composable
@androidx.compose.runtime.ReadOnlyComposable
fun heldFamily(family: FontFamily, heading: Boolean): FontFamily =
    LocalHeldFont.current?.let { familyFor(it, heading) } ?: family

/**
 * Keeps the text of [content] in the typeface and size it had when it first showed (384): the next profile's settings
 * are read while Who's watching is still on screen (the screen after it is built unseen under it), and its text
 * then grew or changed typeface before it faded. The screen after it takes the new settings as before.
 */
@androidx.compose.runtime.Composable
fun HoldText(content: @androidx.compose.runtime.Composable () -> Unit) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val held = androidx.compose.runtime.remember { MoriviaFonts.choice to density.fontScale }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalHeldFont provides held.first,
        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, held.second),
        content = content,
    )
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

/**
 * A name somebody chose, set apart from the words and the page around it (395): it reads in the direction of its own first
 * letter, a Hebrew name in an English app as well as an English one in a Yiddish app. Where it stands does not change.
 */
fun ownDirection(name: String): String = if (name.isBlank()) name else "\u2068$name\u2069"
