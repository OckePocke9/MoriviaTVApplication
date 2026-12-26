package com.morivia.tv.design

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment

/** One line of a list that changes while it is seen ([softLines]). */
internal class SoftLineState<T>(val id: String, item: T, seen: Boolean) {
    /** What the line shows; a line on its way out keeps what it showed last. */
    var item by mutableStateOf(item)
    internal val open = MutableTransitionState(seen)
}

/**
 * [items] as lines that open and close with the side menu's motion when one comes or goes while the list is seen. A line
 * that has gone stays among the others, where it was, until it has closed. Draw each with [SoftLine], under its own key.
 */
@Composable
internal fun <T> softLines(items: List<T>, id: (T) -> String): List<SoftLineState<T>> {
    val known = remember { LinkedHashMap<String, SoftLineState<T>>() }
    val first = known.isEmpty()
    val before = known.keys.toList()
    val now = items.map { item ->
        val key = id(item)
        known.getOrPut(key) { SoftLineState(key, item, seen = first) }.also {
            it.item = item
            it.open.targetState = true
        }
    }
    val order = mergeLeaving(now.map { it.id }, before) { key ->
        val line = known.getValue(key)
        line.open.targetState = false
        line.open.currentState || !line.open.isIdle
    }
    known.keys.retainAll(order.toSet())
    return order.map { known.getValue(it) }
}

/** [now] in its order, with those of [before] that are gone but still [closing] put back where they stood. */
internal fun mergeLeaving(now: List<String>, before: List<String>, closing: (String) -> Boolean): List<String> {
    val merged = now.toMutableList()
    before.forEachIndexed { at, key -> if (key !in now && closing(key)) merged.add(at.coerceAtMost(merged.size), key) }
    return merged
}

/** Draws a line of [softLines]: it opens when it has come and closes when it has gone. */
@Composable
internal fun <T> SoftLine(line: SoftLineState<T>, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visibleState = line.open,
        enter = expandVertically(railMotion(), expandFrom = Alignment.Top) + fadeIn(railMotion()),
        exit = shrinkVertically(railMotion(), shrinkTowards = Alignment.Top) + fadeOut(railMotion()),
    ) { content() }
}
