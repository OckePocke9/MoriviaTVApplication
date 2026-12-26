package com.morivia.tv.design

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** One choice in a [ChoiceDialog]: what is picked, what is shown and an optional second line. */
data class Choice(val key: String, val label: String, val detail: String? = null)

/**
 * A glass capsule that shows what is chosen and opens a list of choices.
 * The small heading above the value says what is being chosen.
 */
@Composable
fun FilterChip(label: String, value: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val light = focusLight(focused)
    val ink = androidx.compose.ui.graphics.lerp(Color.White, MoriviaColors.InkDark, light)
    Row(
        modifier
            .height(60.dp)
            .clip(RoundedCornerShape(50))
            .drawBehind { drawRect(androidx.compose.ui.graphics.lerp(MoriviaColors.GlassButton, Color.White, light)) }
            .clickable(interactionSource = interaction, indication = null, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(start = 26.dp, end = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            BasicText(
                label,
                maxLines = 1,
                style = MoriviaText.Small.copy(color = androidx.compose.ui.graphics.lerp(MoriviaColors.TextTertiary, MoriviaColors.InkDark.copy(alpha = 0.6f), light)),
            )
            BasicText(value, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Body.copy(color = ink))
        }
        Spacer(Modifier.width(14.dp))
        Image(MoriviaIcons.ChevronDown, contentDescription = null, modifier = Modifier.size(20.dp), colorFilter = ColorFilter.tint(ink))
    }
}

/** A list of choices in a dialog. It opens on the chosen one; picking closes it. */
@Composable
fun ChoiceDialog(
    title: String,
    choices: List<Choice>,
    selected: String?,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    /** False for a menu: [selected] only says where focus starts, without a tick. */
    mark: Boolean = true,
    /** The choice Morivia starts with; "(Default)" stands in front of it. */
    default: String? = null,
    /** Opened by a key that may still be held: OK picks nothing until it is pressed anew (see [ignoreHeldEnter]). */
    ignoreHeldKey: Boolean = false,
    /** How the page behind is dimmed (see [DialogDim]). */
    dim: DialogDim = DialogDim.Window,
    /** Called as the card starts to fade out, with the choice picked, or null when it was closed with Back. */
    onClosing: ((picked: String?) -> Unit)? = null,
    /** Runs before the card starts to fade, with the choice picked (see [MoriviaDialog]'s beforeClose). */
    beforeClose: (suspend (picked: String?) -> Unit)? = null,
    /** The window is drawn unseen first, then the card opens (see [MoriviaDialog]'s drawnFirst). */
    drawnFirst: Boolean = false,
    /** Called as the card starts to open, so a page's own dim can start with it. */
    onOpening: (() -> Unit)? = null,
    /** Choices that act in place: picking one leaves the dialog open, so its new name shows at once. */
    stays: Set<String> = emptySet(),
    /** A few quiet lines under the title, such as what a deletion takes with it (382); none when null. */
    message: String? = null,
    /** What the choices are about is gone (see [MoriviaDialog]'s gone). */
    gone: Boolean = false,
) {
    val start = choices.indexOfFirst { it.key == selected }.coerceAtLeast(0)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (start - 2).coerceAtLeast(0))
    val requester = remember { FocusRequester() }
    // The choice that closes the dialog, known before the card fades so the screen behind can follow at once.
    val picking = remember { arrayOfNulls<String>(1) }
    MoriviaDialog(
        onDismiss = onDismiss,
        width = 560.dp,
        ignoreHeldKey = ignoreHeldKey,
        dim = dim,
        onClosing = onClosing?.let { closing -> { closing(picking[0]) } },
        beforeClose = if (beforeClose == null) null else ({ beforeClose(picking[0]) }),
        drawnFirst = drawnFirst,
        onOpening = onOpening,
        gone = gone,
    ) {
        LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
        val close = LocalDialogClose.current
        BasicText(title, style = MoriviaText.Title.copy(color = Color.White))
        if (message != null) {
            Spacer(Modifier.height(10.dp))
            BasicText(message, style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
        }
        Spacer(Modifier.height(18.dp))
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 372.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(choices, key = { _, c -> c.key }) { index, choice ->
                ChoiceRow(
                    choice,
                    isDefault = default?.let { choice.key == it },
                    chosen = mark && choice.key == selected,
                    modifier = if (index == start) Modifier.focusRequester(requester) else Modifier,
                    onClick = { if (choice.key in stays) onPick(choice.key) else { picking[0] = choice.key; close { onPick(choice.key) } } },
                )
            }
        }
    }
}

/** A list where any number of choices can be ticked. It stays open until Back. */
@Composable
fun MultiChoiceDialog(
    title: String,
    choices: List<Choice>,
    chosen: Set<String>,
    onToggle: (String) -> Unit,
    onDismiss: () -> Unit,
    message: String? = null,
) {
    val requester = remember { FocusRequester() }
    MoriviaDialog(onDismiss = onDismiss, width = 560.dp) {
        LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
        BasicText(title, style = MoriviaText.Title.copy(color = Color.White))
        if (message != null) {
            Spacer(Modifier.height(6.dp))
            BasicText(message, style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
        }
        Spacer(Modifier.height(18.dp))
        if (choices.isEmpty()) {
            CapsuleButton(androidx.compose.ui.res.stringResource(com.morivia.tv.R.string.addons_close), onClick = onDismiss, primary = true, modifier = Modifier.focusRequester(requester))
            return@MoriviaDialog
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 340.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(choices, key = { _, c -> c.key }) { index, choice ->
                ChoiceRow(
                    choice,
                    chosen = choice.key in chosen,
                    modifier = if (index == 0) Modifier.focusRequester(requester) else Modifier,
                    onClick = { onToggle(choice.key) },
                )
            }
        }
    }
}

@Composable
fun ChoiceRow(choice: Choice, chosen: Boolean, modifier: Modifier, isDefault: Boolean? = null, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val light = focusLight(focused)
    val ink = androidx.compose.ui.graphics.lerp(Color.White, MoriviaColors.InkDark, light)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(16.dp))
            .drawBehind { drawRect(Color.White, alpha = light) }
            // Said only of the chosen one: a menu's rows (Cancel, Delete) are not "not selected" (395).
            .semantics { if (chosen) this.selected = true }
            .clickable(interactionSource = interaction, indication = null, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            BasicText(choice.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Body.copy(color = ink))
            if (choice.detail != null) {
                BasicText(
                    choice.detail,
                    maxLines = 1,
                    style = MoriviaText.Small.copy(color = androidx.compose.ui.graphics.lerp(MoriviaColors.TextTertiary, MoriviaColors.InkDark.copy(alpha = 0.6f), light)),
                )
            }
        }
        if (chosen) {
            Spacer(Modifier.width(12.dp))
            Image(MoriviaIcons.Check, contentDescription = null, modifier = Modifier.size(22.dp), colorFilter = ColorFilter.tint(ink))
        }
    }
}

/** A small capsule in a row of choices: the chosen one in the theme colour, white in focus. */
@Composable
fun SelectChip(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, opensList: Boolean = false) {
    val theme = LocalMoriviaTheme.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val light = focusLight(focused)
    val fill = androidx.compose.ui.graphics.lerp(if (selected) theme.accent else MoriviaColors.GlassButton, Color.White, light)
    val ink = androidx.compose.ui.graphics.lerp(if (selected && theme.isLight) MoriviaColors.InkDark else Color.White, MoriviaColors.InkDark, light)
    androidx.compose.foundation.layout.Box(
        modifier
            .height(44.dp)
            .clip(RoundedCornerShape(50))
            .background(fill)
            .semantics { if (selected || !opensList) this.selected = selected }
            .clickable(interactionSource = interaction, indication = null, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        // A chip that opens a list of choices carries the same arrow as the other pickers.
        androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText(text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Body.copy(color = ink))
            if (opensList) {
                androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                Image(MoriviaIcons.ChevronDown, contentDescription = null, modifier = Modifier.size(20.dp), colorFilter = ColorFilter.tint(ink))
            }
        }
    }
}
