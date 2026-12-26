package com.morivia.tv.main

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaText

/**
 * "Welcome back, name" for a profile that was on the account at sign-in, "Welcome, name" for one made later (395). A
 * long name makes the whole line smaller until it fits; it keeps the height of its full size, so nothing under it moves.
 */
@Composable
private fun WelcomeHeading() {
    val graph = AppGraph
    // The profile the page came for: while the page fades out after Sign out its words stay.
    val shown = remember { arrayOfNulls<Pair<String, Boolean>>(1) }
    graph.profiles.active?.let { shown[0] = it.name to graph.welcome.isBack(it.id) }
    val (name, back) = shown[0] ?: ("" to false)
    // The name keeps its own direction, whichever way the language around it reads.
    val text = stringResource(if (back) R.string.welcome_back_name else R.string.welcome_name, com.morivia.tv.design.ownDirection(name))
    val style = MoriviaText.Display.copy(color = Color.White)
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val height = with(androidx.compose.ui.platform.LocalDensity.current) {
        remember(text, style, this) { measurer.measure(text, style, softWrap = false, maxLines = 1).size.height.toDp() }
    }
    Box(Modifier.fillMaxWidth().height(height), contentAlignment = Alignment.CenterStart) {
        BasicText(
            text,
            modifier = Modifier.semantics { heading() },
            style = style,
            maxLines = 1,
            softWrap = false,
            autoSize = com.morivia.tv.design.fitText(HEADING_SMALLEST, MoriviaText.Display.fontSize),
        )
    }
}

/** The longest name in the longest language still fits at this size. */
private val HEADING_SMALLEST = 12.sp

/**
 * The first time a profile is opened with an account (385): after the loading screen, what the account keeps for this
 * profile (add-ons, plugins, Library, in progress), in the very look of the Account connected page it replaces after
 * sign-in. The numbers fade in when known; when the account cannot be asked they stay dashes. Continue goes on to
 * Essential or Advanced, Back to Who's watching (395). Since 386 it also names the account (its email) and has Sign out next to Continue, which
 * asks first and signs out exactly as Settings > Account does; every profile has it, as there (390).
 */
@Composable
internal fun ProfileNumbers() {
    val graph = AppGraph
    val go = remember { FocusRequester() }
    BackHandler { graph.firstPagesBack() }
    var focused by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf(false) }
    // Every profile of the account has it (390).
    val canSignOut = graph.profiles.activeId != null
    // Continue asks for focus until it has it, as on the Account connected page.
    LaunchedEffect(Unit) {
        repeat(20) {
            if (focused) return@LaunchedEffect
            runCatching { go.requestFocus() }
            kotlinx.coroutines.delay(50)
        }
    }
    // The card grows softly into place, as the sign-in pages' dialogs do; drawn only, nothing is laid out again.
    val grow = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        grow.animateTo(1f, tween(com.morivia.tv.start.PAGE_IN_MS, delayMillis = com.morivia.tv.start.PAGE_IN_DELAY_MS, easing = FastOutSlowInEasing))
    }
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .align(Alignment.Center)
                .graphicsLayer {
                    val t = grow.value
                    scaleX = 0.94f + 0.06f * t
                    scaleY = scaleX
                    translationY = (1f - t) * size.height / 14f
                }
                .clip(RoundedCornerShape(24.dp))
                .background(MoriviaColors.Dialog.copy(alpha = 0.97f))
                .padding(36.dp),
        ) {
            // Five numbers since 389: the card is wider, so each cell has room for its name ("Continue Watching").
            Column(Modifier.width(620.dp)) {
                WelcomeHeading()
                Spacer(Modifier.height(12.dp))
                BasicText(stringResource(R.string.welcome_body), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
                Spacer(Modifier.height(6.dp))
                // Which account it is (386); its line is kept also while no email is known, so nothing moves.
                val email = graph.account.email
                BasicText(
                    email?.let { stringResource(R.string.settings_account_signed_in, it) } ?: " ",
                    style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary),
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(22.dp))
                // Room for the five numbers from the first frame, each fading in when known; Continue works before they come.
                // What this TV has counted for the profile (389) comes first; until then the account's own numbers, and
                // a number counted later fades in where the account's stood. Hours watched: this TV's count, else the account's
                // own count read during loading (390). Continue Watching stays a dash until this TV has counted its row
                // (395): the account counts started episodes, the row shows each title once.
                val counts = graph.entryCounts
                val here = graph.profileTotals
                // The five stand with the same visible gap between them (390), each as wide as its own name or number.
                EvenGapRow(Modifier.fillMaxWidth()) {
                    listOf(
                        R.string.addons_title to (here.addons ?: counts?.addons),
                        R.string.plugins_title to (here.plugins ?: counts?.plugins),
                        R.string.tab_library to com.morivia.tv.data.ProfileTotals.libraryShown(
                            here.library, counts?.library, graph.entryGuestTitles,
                        ),
                        R.string.continue_title to here.progress,
                        R.string.numbers_hours_watched to com.morivia.tv.data.FirstEntry.hoursShown(
                            here.hours ?: graph.entryHours, counts?.watched, graph.history.watchedCount,
                            graph.trakt.connected || graph.simkl.connected || graph.mdblist.connected,
                        ),
                    ).forEach { (label, number) ->
                        // A screen reader says the number and its name together (395).
                        Column(Modifier.semantics(mergeDescendants = true) { }) {
                            Crossfade(number, animationSpec = com.morivia.tv.design.railMotion(), label = "profileCount") { shown ->
                                BasicText(
                                    shown?.toString() ?: "–",
                                    style = MoriviaText.Title.copy(color = if (shown == null) MoriviaColors.TextTertiary else Color.White),
                                )
                            }
                            Spacer(Modifier.height(2.dp))
                            // A long name in some languages takes a second line rather than being cut (389).
                            BasicText(stringResource(label), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary), maxLines = 2)
                        }
                    }
                }
                Spacer(Modifier.height(28.dp))
                Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp)) {
                    CapsuleButton(
                        stringResource(R.string.account_continue),
                        onClick = { graph.numbersDone() },
                        height = 44.dp,
                        fit = true,
                        // The two are equally wide and fill the card's text column (395).
                        modifier = (if (canSignOut) Modifier.weight(1f) else Modifier.width(320.dp)).focusRequester(go).onFocusChanged { focused = it.isFocused },
                    )
                    if (canSignOut) {
                        CapsuleButton(
                            stringResource(R.string.settings_sign_out),
                            onClick = { ask = true },
                            height = 44.dp,
                            fit = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
    if (ask) {
        com.morivia.tv.design.ChoiceDialog(
            // The same question as Sign out in Settings > Account: one press of OK never signs the TV out by itself.
            title = stringResource(R.string.account_sign_out_title),
            // What signing out means (386): one quiet line under the question.
            message = stringResource(R.string.account_sign_out_body),
            choices = listOf(
                com.morivia.tv.design.Choice("cancel", stringResource(R.string.editor_cancel)),
                com.morivia.tv.design.Choice("out", stringResource(R.string.settings_sign_out)),
            ),
            selected = "cancel",
            mark = false,
            dim = com.morivia.tv.design.DialogDim.Soft,
            drawnFirst = true,
            onDismiss = { ask = false },
            onPick = { picked ->
                ask = false
                if (picked == "out") graph.signOutHere()
            },
        )
    }
}

/** The least gap kept between two of the numbers when their names are long (390). */
private val MIN_NUMBER_GAP = 16.dp

/**
 * The numbers page's row (390): each cell as wide as it needs, the same gap between every two, the first at the start
 * and the last at the end. When the names do not fit side by side the widest give up width first and wrap.
 */
@Composable
private fun EvenGapRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(content, modifier) { measurables, constraints ->
        val total = constraints.maxWidth
        val natural = measurables.map { it.maxIntrinsicWidth(constraints.maxHeight) }
        val widths = evenGapWidths(natural, total, MIN_NUMBER_GAP.roundToPx(), measurables.map { it.minIntrinsicWidth(constraints.maxHeight) })
        val placeables = measurables.mapIndexed { i, m -> m.measure(androidx.compose.ui.unit.Constraints(maxWidth = widths[i])) }
        val height = placeables.maxOfOrNull { it.height } ?: 0
        val gap = if (placeables.size > 1) (total - placeables.sumOf { it.width }).coerceAtLeast(0) / (placeables.size - 1) else 0
        layout(total, height) {
            var x = 0
            placeables.forEach { p ->
                p.placeRelative(x, 0)
                x += p.width + gap
            }
        }
    }
}

/**
 * The cells' widths (390): their own [natural] widths when they fit in [total] with at least [minGap] between them;
 * else the widest are made narrower, all to one width, until they fit; none narrower than its longest word ([least],
 * 395) while the others can give the room.
 */
internal fun evenGapWidths(natural: List<Int>, total: Int, minGap: Int, least: List<Int> = natural.map { 0 }): List<Int> {
    if (natural.isEmpty()) return natural
    val room = (total - minGap * (natural.size - 1)).coerceAtLeast(natural.size)
    if (natural.sum() <= room) return natural
    if (least.sum() in 1..room) {
        fun widths(c: Int) = natural.mapIndexed { i, w -> maxOf(minOf(w, c), minOf(w, least[i])) }
        var c = natural.max()
        while (widths(c).sum() > room) c--
        return widths(c)
    }
    // The one width c the widest are cut to, so that the sum of min(width, c) is the room there is.
    val sorted = natural.sorted()
    var left = room
    var c = room / natural.size
    for ((i, w) in sorted.withIndex()) {
        val rest = natural.size - i
        if (w * rest <= left) { left -= w } else { c = left / rest; break }
    }
    return natural.map { minOf(it, c) }
}
