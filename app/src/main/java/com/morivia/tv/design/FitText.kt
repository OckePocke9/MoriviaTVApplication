package com.morivia.tv.design

import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/** One step of a text that gets smaller to fit. */
private const val FIT_STEP = 0.5f

/**
 * A text on one line at its own size [largest], and only where that does not fit the largest size below it that does, down
 * to [smallest] (395). The own size is tried first: counted up from the smallest one in even steps it is never met when the
 * TV enlarges text, since small sizes then grow more than large ones, and words with room to spare came out smaller.
 */
fun fitText(smallest: TextUnit, largest: TextUnit): TextAutoSize = FitText(smallest.value, largest.value)

private data class FitText(val smallest: Float, val largest: Float) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        val steps = ((largest - smallest) / FIT_STEP).toInt().coerceAtLeast(0)
        return sizeAt(firstFitting(steps) { fits(performLayout(constraints, text, sizeAt(it))) })
    }

    private fun sizeAt(step: Int): TextUnit = (largest - step * FIT_STEP).sp

    private fun fits(laid: TextLayoutResult): Boolean =
        !laid.hasVisualOverflow && (0 until laid.lineCount).none { laid.isLineEllipsized(it) }
}

/** The first of the steps 0..[last] that [fits], where every step after one that fits does too; [last] when none does. */
internal fun firstFitting(last: Int, fits: (Int) -> Boolean): Int {
    if (last <= 0 || fits(0)) return 0
    var tooLarge = 0
    var good = last
    while (good - tooLarge > 1) {
        val middle = (tooLarge + good) / 2
        if (fits(middle)) good = middle else tooLarge = middle
    }
    return good
}
