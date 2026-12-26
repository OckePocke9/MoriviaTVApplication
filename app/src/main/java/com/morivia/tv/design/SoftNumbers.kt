package com.morivia.tv.design

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.LayoutDirection
import java.text.Bidi

/**
 * Words with their numbers on one line (395). A number that changes fades over to the new one where it stands, and what
 * comes after it glides aside if the new one is wider; the words and the other numbers stand still. The line runs from
 * the side its first word is read from, as one text would.
 */
@Composable
internal fun SoftNumbers(numbers: List<Pair<String, Int>>, between: String, style: TextStyle) {
    val fromLeft = Bidi(numbers.firstOrNull()?.first.orEmpty(), Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT).baseIsLeftToRight()
    @Composable fun Piece(text: String) = BasicText(text, style = style, softWrap = false, maxLines = 1)
    CompositionLocalProvider(LocalLayoutDirection provides if (fromLeft) LayoutDirection.Ltr else LayoutDirection.Rtl) {
        Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
            numbers.forEachIndexed { i, (word, number) ->
                if (i > 0) Piece(between)
                Piece(word)
                Piece("\u00A0")
                AnimatedContent(
                    targetState = number,
                    transitionSpec = {
                        fadeIn(railMotion()) togetherWith fadeOut(railMotion()) using SizeTransform(clip = false) { _, _ -> railMotion() }
                    },
                    contentAlignment = Alignment.CenterStart,
                    label = "number",
                ) { shown -> Piece(shown.toString()) }
            }
        }
    }
}
