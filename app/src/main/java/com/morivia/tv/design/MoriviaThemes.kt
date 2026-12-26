package com.morivia.tv.design

import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import com.morivia.tv.R

/** Morivia's 12 themes. Original is the default; the rest are named "Morivia <name>". */
enum class MoriviaTheme(val key: String, val label: String, val accent: Color) {
    AMBER("amber", "Amber", Color(0xFFF28A1A)),
    AQUA("aqua", "Aqua", Color(0xFF16C5E0)),
    CRIMSON("crimson", "Crimson", Color(0xFFDC2342)),
    FOREST("forest", "Forest", Color(0xFF2F8F3E)),
    INDIGO("indigo", "Indigo", Color(0xFF4F57D8)),
    MAGENTA("magenta", "Magenta", Color(0xFFCC2FD6)),
    OCEAN("ocean", "Ocean", Color(0xFF1A6FD8)),
    OLIVE("olive", "Olive", Color(0xFF7D8C17)),
    ORIGINAL("original", "Original", Color(0xFF2F5BF0)),
    PEACH("peach", "Peach", Color(0xFFFFBAA2)),
    PLUM("plum", "Plum", Color(0xFF9C2F7C)),
    PURPLE("purple", "Purple", Color(0xFF7536E8));

    /** Translated colour name shown on screen; [label] stays English for launcher alias names. */
    val nameRes: Int
        get() = when (this) {
            AMBER -> R.string.theme_amber
            AQUA -> R.string.theme_aqua
            CRIMSON -> R.string.theme_crimson
            FOREST -> R.string.theme_forest
            INDIGO -> R.string.theme_indigo
            MAGENTA -> R.string.theme_magenta
            OCEAN -> R.string.theme_ocean
            OLIVE -> R.string.theme_olive
            ORIGINAL -> R.string.theme_original
            PEACH -> R.string.theme_peach
            PLUM -> R.string.theme_plum
            PURPLE -> R.string.theme_purple
        }

    /** The colour name in the app language, e.g. "Amber". */
    val localName: String
        @Composable get() = stringResource(nameRes)

    /** The full theme name in the app language, e.g. "Morivia Amber". */
    val displayName: String
        @Composable get() = stringResource(R.string.theme_display_name, localName)

    /** Peach is light, so text and marks that stand on its colour are near-black. */
    val isLight: Boolean get() = this == PEACH

    /** Text colour on a full-screen theme backdrop. */
    val ink: Color get() = if (isLight) MoriviaColors.InkDark else Color.White

    /** Full-screen backdrop for the loading screen and Who's watching. */
    val backdrop: Brush
        get() = if (this == ORIGINAL) {
            Brush.horizontalGradient(
                0f to OriginalViolet,
                0.2f to OriginalViolet,
                0.5f to OriginalBlue,
                0.8f to OriginalCyan,
                1f to OriginalCyan,
            )
        } else {
            SolidColor(accent)
        }

    /** Profile picture fill: darker at the top left, lighter at the bottom right. */
    val avatarBrush: Brush
        get() = if (this == ORIGINAL) {
            Brush.linearGradient(listOf(OriginalViolet, OriginalBlue, OriginalCyan))
        } else {
            Brush.linearGradient(
                listOf(lerp(accent, Color.Black, 0.28f), lerp(accent, Color.White, 0.28f)),
            )
        }

    /** A single colour that stands for the theme (swatches, rings, selected tabs). */
    val swatch: Brush
        get() = if (this == ORIGINAL) {
            Brush.linearGradient(listOf(OriginalViolet, OriginalBlue, OriginalCyan))
        } else {
            SolidColor(accent)
        }

    companion object {
        val OriginalViolet = Color(0xFF8A1CF8)
        val OriginalBlue = Color(0xFF2F5BF0)
        val OriginalCyan = Color(0xFF00D0FA)

        /** A theme that is gone (Bronze, Cerulean, Cocoa, Coral, Emerald, Gold, Lavender, Lime, Midnight, Mint, Rose, Scarlet, Sky,
         *  Slate, Teal, White, Wine) or unknown is Original. */
        fun fromKey(key: String?): MoriviaTheme = entries.firstOrNull { it.key == key } ?: ORIGINAL

        /** The launcher tiles of themes that were removed; they stay in the manifest, switched off, so a TV that
         *  showed one of them keeps a tile until the app starts and moves it to the profile's theme. */
        val RETIRED_LAUNCHERS = listOf(
            "Bronze", "Coral", "Lavender", "Lime", "Mint", "Rose", "Sky", "Slate",
            "Cerulean", "Cocoa", "Emerald", "Gold", "Midnight", "Scarlet", "Teal", "Wine",
            "White",
        )
    }
}

object MoriviaColors {
    val Background = Color(0xFF0E0E11)
    val Dialog = Color(0xFF1A1A1D)
    val InkDark = Color(0xFF121317)
    val GlassRest = Color.White.copy(alpha = 0.06f)
    val GlassFocus = Color.White.copy(alpha = 0.15f)
    val GlassButton = Color.White.copy(alpha = 0.12f)
    val TextSecondary = Color.White.copy(alpha = 0.62f)
    val TextTertiary = Color.White.copy(alpha = 0.45f)
}

/** The theme of the profile in use; screens read their accent colour from here. */
val LocalMoriviaTheme = staticCompositionLocalOf { MoriviaTheme.ORIGINAL }

/** Page and card colours: neutral dark grey and glass, or pure black when the profile chooses it. */
data class MoriviaSurfaces(val background: Color, val cardRest: Color, val black: Boolean = false) {
    /** Dialogs, menus and panels: pure black with AMOLED black on (black background or black cards), dark grey off. */
    val dialog: Color get() = if (black) Color.Black else MoriviaColors.Dialog

    /** A black panel on a black page gets a faint edge, so it can still be told apart. */
    val edge: Color get() = if (black) Color.White.copy(alpha = 0.12f) else Color.Transparent

    companion object {
        fun of(blackBackground: Boolean, blackCards: Boolean) = MoriviaSurfaces(
            background = if (blackBackground) Color.Black else MoriviaColors.Background,
            cardRest = if (blackCards) Color.Black else MoriviaColors.GlassRest,
            black = blackBackground || blackCards,
        )
    }
}

val LocalMoriviaSurfaces = androidx.compose.runtime.compositionLocalOf { MoriviaSurfaces.of(false, false) }

/**
 * A side-to-side fade whose stops count from the side where text starts, so the dark end
 * stays under the words in right-to-left languages too.
 */
@Composable
fun startToEnd(vararg stops: Pair<Float, Color>): Brush =
    if (LocalLayoutDirection.current == LayoutDirection.Rtl) {
        Brush.horizontalGradient(*stops.map { 1f - it.first to it.second }.reversed().toTypedArray())
    } else {
        Brush.horizontalGradient(*stops)
    }
