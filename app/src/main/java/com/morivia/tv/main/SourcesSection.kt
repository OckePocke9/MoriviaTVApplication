package com.morivia.tv.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.Pick
import com.morivia.tv.data.Release
import com.morivia.tv.data.ReleasePart
import com.morivia.tv.data.SourceRules
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.ChoiceRow
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaDialog
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.TextEntryDialog

private sealed interface SourceDialog {
    data object Max : SourceDialog
    data object Sort : SourceDialog
    data object PerResolution : SourceDialog
    data object PerQuality : SourceDialog
    data object Largest : SourceDialog
    data object Smallest : SourceDialog
    data object Words : SourceDialog
    data object Pattern : SourceDialog
    data object Name : SourceDialog
    data object Details : SourceDialog
    data class Part(val part: ReleasePart) : SourceDialog
    data object NewGroup : SourceDialog
}

/** What a value does in the list: nothing, sorted first, required, or hidden. */
private enum class PickState { None, Prefer, Require, Hide }

private fun Pick.stateOf(value: String): PickState = when (value) {
    in preferred -> PickState.Prefer
    in required -> PickState.Require
    in excluded -> PickState.Hide
    else -> PickState.None
}

/** OK moves a value on: as it comes → prefer → require → hide → as it comes. */
private fun Pick.cycled(value: String): Pick {
    val next = PickState.entries[(stateOf(value).ordinal + 1) % PickState.entries.size]
    return Pick(
        preferred = (preferred - value).let { if (next == PickState.Prefer) it + value else it },
        required = (required - value).let { if (next == PickState.Require) it + value else it },
        excluded = (excluded - value).let { if (next == PickState.Hide) it + value else it },
    )
}

/**
 * Settings → Integrations: which sources are listed, in what order, and how they read. Kept for this
 * profile; "Show hidden" in the source list still shows everything.
 */
@Composable
internal fun SourceSettings() {
    val s = AppGraph.settings
    val rules = s.rules
    val d = AppGraph.defaults.rules
    var dialog by remember { mutableStateOf<SourceDialog?>(null) }
    // Reset removes its own row; focus moves up to the name line instead of falling out of the page.
    val nameRow = remember { FocusRequester() }
    var refocusName by remember { mutableStateOf(false) }
    LaunchedEffect(refocusName) { if (refocusName) { runCatching { nameRow.requestFocus() }; refocusName = false } }
    val close = { dialog = null }
    val all = stringResource(R.string.sources_all)
    val anything = stringResource(R.string.rules_any)
    val original = stringResource(R.string.sources_original)
    fun count(n: Int) = if (n == 0) all else n.toString()
    fun gigabytes(value: Int) = if (value == 0) anything else "$value GB"
    val sorts = listOf(
        SourceRules.SORT_SOURCE to stringResource(R.string.rules_sort_source),
        SourceRules.SORT_QUALITY to stringResource(R.string.rules_sort_quality),
        SourceRules.SORT_LARGEST to stringResource(R.string.rules_sort_largest),
        SourceRules.SORT_SMALLEST to stringResource(R.string.rules_sort_smallest),
    )
    val prefer = stringResource(R.string.pick_prefer)
    val require = stringResource(R.string.pick_require)
    val hide = stringResource(R.string.pick_hide)
    fun summary(pick: Pick): String = listOfNotNull(
        pick.preferred.size.takeIf { it > 0 }?.let { "$prefer $it" },
        pick.required.size.takeIf { it > 0 }?.let { "$require $it" },
        pick.excluded.size.takeIf { it > 0 }?.let { "$hide $it" },
    ).joinToString("  ·  ").ifBlank { anything }

    BasicText(stringResource(R.string.sources_intro), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
    Heading(stringResource(R.string.sources_results))
    SettingRow(stringResource(R.string.sources_max), subtitle = count(rules.maxResults), isDefault = rules.maxResults == d.maxResults, onClick = { dialog = SourceDialog.Max })
    SettingRow(stringResource(R.string.rules_sort), subtitle = sorts.firstOrNull { it.first == rules.sort }?.second, isDefault = rules.sort == d.sort, onClick = { dialog = SourceDialog.Sort })
    SettingRow(
        stringResource(R.string.sources_per_res),
        subtitle = count(rules.perResolution) + "  ·  " + stringResource(R.string.sources_limit_sub),
        isDefault = rules.perResolution == d.perResolution,
        onClick = { dialog = SourceDialog.PerResolution },
    )
    SettingRow(
        stringResource(R.string.sources_per_quality),
        subtitle = count(rules.perQuality) + "  ·  " + stringResource(R.string.sources_limit_sub),
        isDefault = rules.perQuality == d.perQuality,
        onClick = { dialog = SourceDialog.PerQuality },
    )
    SettingRow(stringResource(R.string.rules_smallest), subtitle = gigabytes(rules.minGb), isDefault = rules.minGb == d.minGb, onClick = { dialog = SourceDialog.Smallest })
    SettingRow(stringResource(R.string.rules_largest), subtitle = gigabytes(rules.maxGb), isDefault = rules.maxGb == d.maxGb, onClick = { dialog = SourceDialog.Largest })

    Heading(stringResource(R.string.sources_picks))
    BasicText(stringResource(R.string.sources_picks_sub), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
    ReleasePart.entries.forEach { part ->
        val pick = rules.pick(part)
        SettingRow(partName(part), subtitle = summary(pick), isDefault = pick.empty, onClick = { dialog = SourceDialog.Part(part) })
    }
    SettingRow(stringResource(R.string.rules_words), subtitle = rules.excludeWords.ifBlank { "—" }, isDefault = rules.excludeWords.isBlank(), onClick = { dialog = SourceDialog.Words })
    SettingRow(stringResource(R.string.rules_pattern), subtitle = rules.excludePattern.ifBlank { "—" }, isDefault = rules.excludePattern.isBlank(), onClick = { dialog = SourceDialog.Pattern })

    Heading(stringResource(R.string.sources_format))
    SettingRow(stringResource(R.string.sources_name), modifier = Modifier.focusRequester(nameRow), subtitle = rules.nameTemplate.ifBlank { original }, isDefault = rules.nameTemplate.isBlank(), onClick = { dialog = SourceDialog.Name })
    SettingRow(stringResource(R.string.sources_details), subtitle = rules.detailsTemplate.ifBlank { original }, isDefault = rules.detailsTemplate.isBlank(), onClick = { dialog = SourceDialog.Details })
    if (rules.nameTemplate.isNotBlank() || rules.detailsTemplate.isNotBlank()) {
        SettingRow(
            stringResource(R.string.sources_reset),
            subtitle = stringResource(R.string.sources_reset_sub),
            onClick = {
                refocusName = true
                s.changeRules(rules.copy(nameTemplate = "", detailsTemplate = ""))
            },
        )
    }

    val fields = stringResource(R.string.sources_fields, SourceRules.FIELDS.joinToString(" ") { "{$it}" })
    when (val open = dialog) {
        null -> Unit
        SourceDialog.Max -> NumberChoice(stringResource(R.string.sources_max), listOf(0, 5, 10, 20, 30, 50, 100), rules.maxResults, d.maxResults, ::count, close) {
            s.changeRules(rules.copy(maxResults = it))
        }
        SourceDialog.PerResolution -> NumberChoice(stringResource(R.string.sources_per_res), listOf(0, 1, 2, 3, 5, 10), rules.perResolution, d.perResolution, ::count, close) {
            s.changeRules(rules.copy(perResolution = it))
        }
        SourceDialog.PerQuality -> NumberChoice(stringResource(R.string.sources_per_quality), listOf(0, 1, 2, 3, 5, 10), rules.perQuality, d.perQuality, ::count, close) {
            s.changeRules(rules.copy(perQuality = it))
        }
        SourceDialog.Largest -> NumberChoice(stringResource(R.string.rules_largest), listOf(0, 2, 5, 10, 20, 40, 80), rules.maxGb, d.maxGb, ::gigabytes, close) {
            s.changeRules(rules.copy(maxGb = it))
        }
        SourceDialog.Smallest -> NumberChoice(stringResource(R.string.rules_smallest), listOf(0, 1, 2, 4, 8, 15), rules.minGb, d.minGb, ::gigabytes, close) {
            s.changeRules(rules.copy(minGb = it))
        }
        SourceDialog.Sort -> ChoiceDialog(
            stringResource(R.string.rules_sort),
            sorts.map { Choice(it.first, it.second) },
            rules.sort,
            default = d.sort,
            onPick = { s.changeRules(rules.copy(sort = it)); close() },
            onDismiss = close,
        )
        SourceDialog.Words -> TextEntryDialog(
            title = stringResource(R.string.rules_words),
            initial = rules.excludeWords,
            hint = stringResource(R.string.rules_words_hint),
            allowBlank = true,
            confirmLabel = stringResource(R.string.playback_save),
            busy = false,
            error = null,
            onConfirm = { s.changeRules(rules.copy(excludeWords = it.trim())); close() },
            onDismiss = close,
        )
        SourceDialog.Pattern -> TextEntryDialog(
            title = stringResource(R.string.rules_pattern),
            initial = rules.excludePattern,
            allowBlank = true,
            hint = stringResource(R.string.playback_rule_hint),
            confirmLabel = stringResource(R.string.playback_save),
            busy = false,
            error = null,
            onConfirm = { text ->
                if (runCatching { Regex(text) }.isSuccess) s.changeRules(rules.copy(excludePattern = text.trim()))
                close()
            },
            onDismiss = close,
        )
        SourceDialog.Name -> TextEntryDialog(
            title = stringResource(R.string.sources_name),
            initial = rules.nameTemplate,
            hint = "{resolution} {quality} {visual}",
            message = stringResource(R.string.sources_template_sub) + "\n" + fields,
            allowBlank = true,
            confirmLabel = stringResource(R.string.playback_save),
            busy = false,
            error = null,
            onConfirm = { s.changeRules(rules.copy(nameTemplate = it.trim())); close() },
            onDismiss = close,
        )
        SourceDialog.Details -> TextEntryDialog(
            title = stringResource(R.string.sources_details),
            initial = rules.detailsTemplate,
            hint = "{audio} {channels} · {size} · {group}",
            message = stringResource(R.string.sources_template_sub) + "\n" + fields,
            allowBlank = true,
            confirmLabel = stringResource(R.string.playback_save),
            busy = false,
            error = null,
            onConfirm = { s.changeRules(rules.copy(detailsTemplate = it.trim())); close() },
            onDismiss = close,
        )
        is SourceDialog.Part -> PickDialog(open.part, onAddGroup = { dialog = SourceDialog.NewGroup }, onDismiss = close)
        SourceDialog.NewGroup -> TextEntryDialog(
            title = stringResource(R.string.sources_add_group),
            hint = stringResource(R.string.sources_group_hint),
            confirmLabel = stringResource(R.string.playback_save),
            busy = false,
            error = null,
            onConfirm = { text ->
                val pick = rules.pick(ReleasePart.Group)
                val added = text.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
                // A new group starts as hidden, the most common wish; OK in the list changes it.
                if (added.isNotEmpty()) s.changeRules(rules.withPick(ReleasePart.Group, pick.copy(excluded = pick.excluded + added)))
                dialog = SourceDialog.Part(ReleasePart.Group)
            },
            onDismiss = { dialog = SourceDialog.Part(ReleasePart.Group) },
        )
    }
}

@Composable
private fun partName(part: ReleasePart): String = stringResource(
    when (part) {
        ReleasePart.Resolution -> R.string.part_resolution
        ReleasePart.Quality -> R.string.part_quality
        ReleasePart.Visual -> R.string.part_visual
        ReleasePart.Audio -> R.string.part_audio
        ReleasePart.Channels -> R.string.part_channels
        ReleasePart.Encode -> R.string.part_encode
        ReleasePart.Language -> R.string.part_language
        ReleasePart.Group -> R.string.part_group
    },
)

@Composable
private fun NumberChoice(title: String, values: List<Int>, current: Int, default: Int, label: (Int) -> String, close: () -> Unit, onPick: (Int) -> Unit) {
    ChoiceDialog(
        title,
        values.map { Choice(it.toString(), label(it)) },
        current.toString(),
        default = default.toString(),
        onPick = {
            onPick(it.toInt())
            close()
        },
        onDismiss = close,
    )
}

/** Every value of one part, each pressed through prefer, require, hide and back. Stays open until Back. */
@Composable
private fun PickDialog(part: ReleasePart, onAddGroup: () -> Unit, onDismiss: () -> Unit) {
    val s = AppGraph.settings
    val rules = s.rules
    val pick = rules.pick(part)
    val unknownLanguage = stringResource(R.string.player_unknown_language)
    val other = stringResource(R.string.rules_other)
    val labels = mapOf(
        PickState.Prefer to stringResource(R.string.pick_prefer),
        PickState.Require to stringResource(R.string.pick_require),
        PickState.Hide to stringResource(R.string.pick_hide),
    )
    val values: List<Pair<String, String>> = when (part) {
        ReleasePart.Language -> (languageChoices(unknownLanguage).map { it.key to it.label } + (SourceRules.MULTI to "Multi"))
        ReleasePart.Group -> (pick.preferred + pick.required + pick.excluded).sorted().map { it to it.uppercase() }
        else -> part.values.map { it to if (it == Release.UNKNOWN) other else it }
    }
    val first = remember { FocusRequester() }
    MoriviaDialog(onDismiss = onDismiss, width = 600.dp) {
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        BasicText(partName(part), style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(6.dp))
        BasicText(
            stringResource(R.string.sources_picks_sub) + if (part == ReleasePart.Language) "\n" + stringResource(R.string.pick_language_note) else "",
            style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary),
        )
        Spacer(Modifier.height(18.dp))
        val rows = (if (part == ReleasePart.Group) listOf(ADD to "+ " + stringResource(R.string.sources_add_group)) else emptyList()) + values
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 360.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(rows, key = { _, row -> row.first }) { index, (key, label) ->
                val state = if (key == ADD) PickState.None else pick.stateOf(key)
                ChoiceRow(
                    Choice(key, label, labels[state]),
                    chosen = state != PickState.None,
                    modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
                    onClick = {
                        if (key == ADD) onAddGroup() else s.changeRules(s.rules.withPick(part, s.rules.pick(part).cycled(key)))
                    },
                )
            }
        }
    }
}

private const val ADD = "\u0000add"
