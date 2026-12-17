package com.morivia.tv.main

import androidx.compose.runtime.Composable
import com.morivia.tv.design.Reveal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.ProfileSettings
import com.morivia.tv.data.SourceRules
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.MultiChoiceDialog
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.SettingToggle

private enum class RuleDialog { None, Scope, Allowed, Tries, Start, Keep }

/** Settings → Playback: how autoplay behaves once it is on, and what happens between episodes. */
@Composable
internal fun AutoplayRules() {
    val s = AppGraph.settings
    val rules = s.rules
    val d = AppGraph.defaults
    var dialog by remember { mutableStateOf(RuleDialog.None) }
    val close = { dialog = RuleDialog.None }
    val scopes = listOf(
        SourceRules.SCOPE_ALL to stringResource(R.string.rules_scope_all),
        SourceRules.SCOPE_ADDONS to stringResource(R.string.rules_scope_addons),
        SourceRules.SCOPE_PLUGINS to stringResource(R.string.rules_scope_plugins),
        SourceRules.SCOPE_CHOSEN to stringResource(R.string.rules_scope_chosen),
    )
    Reveal(s.autoplay != ProfileSettings.AUTOPLAY_MANUAL) {
        SettingRow(
            stringResource(R.string.rules_scope),
            subtitle = scopes.firstOrNull { it.first == rules.scope }?.second,
            isDefault = rules.scope == d.rules.scope,
            onClick = { dialog = RuleDialog.Scope },
        )
        Reveal(rules.scope == SourceRules.SCOPE_CHOSEN) {
            SettingRow(
                stringResource(R.string.rules_allowed),
                subtitle = rules.allowed.joinToString().ifBlank { stringResource(R.string.rules_none_chosen) },
                isDefault = rules.allowed.isEmpty(),
                onClick = { dialog = RuleDialog.Allowed },
            )
        }
        SettingRow(stringResource(R.string.rules_tries), subtitle = rules.tries.toString(), isDefault = rules.tries == d.rules.tries, onClick = { dialog = RuleDialog.Tries })
        SettingRow(
            stringResource(R.string.rules_start_time),
            subtitle = stringResource(R.string.playback_seconds, rules.startSeconds),
            isDefault = rules.startSeconds == d.rules.startSeconds,
            onClick = { dialog = RuleDialog.Start },
        )
    }
    SettingToggle(
        stringResource(R.string.rules_reuse),
        subtitle = stringResource(R.string.rules_reuse_sub),
        default = d.rules.reuseLast,
        checked = rules.reuseLast,
        onChange = { s.changeRules(rules.copy(reuseLast = it)) },
    )
    Reveal(rules.reuseLast) {
        SettingRow(stringResource(R.string.rules_keep), subtitle = keepLabel(rules.reuseHours), isDefault = rules.reuseHours == d.rules.reuseHours, onClick = { dialog = RuleDialog.Keep })
    }
    SettingToggle(
        stringResource(R.string.rules_binge),
        subtitle = stringResource(R.string.rules_binge_sub),
        default = d.rules.binge,
        checked = rules.binge,
        onChange = { s.changeRules(rules.copy(binge = it)) },
    )
    SettingToggle(
        stringResource(R.string.rules_preload),
        subtitle = stringResource(R.string.rules_preload_sub),
        default = d.rules.preloadNext,
        checked = rules.preloadNext,
        onChange = { s.changeRules(rules.copy(preloadNext = it)) },
    )

    when (dialog) {
        RuleDialog.Scope -> ChoiceDialog(
            stringResource(R.string.rules_scope),
            scopes.map { Choice(it.first, it.second) },
            rules.scope,
            default = d.rules.scope,
            onPick = { s.changeRules(rules.copy(scope = it)); close() },
            onDismiss = close,
        )
        RuleDialog.Allowed -> {
            val names = (
                AppGraph.addons.addons.filter { a -> a.resources.any { it.name == "stream" } }.map { it.name } +
                    AppGraph.plugins.repositories.flatMap { r -> r.providers.map { it.name } } +
                    rules.allowed
                ).distinct()
            MultiChoiceDialog(
                stringResource(R.string.rules_allowed),
                names.map { Choice(it, it) },
                rules.allowed,
                onToggle = { s.changeRules(rules.copy(allowed = rules.allowed.toggled(it))) },
                onDismiss = close,
            )
        }
        RuleDialog.Tries -> ChoiceDialog(
            stringResource(R.string.rules_tries),
            listOf(1, 2, 3, 5, 8).map { Choice(it.toString(), it.toString()) },
            rules.tries.toString(),
            default = d.rules.tries.toString(),
            onPick = { s.changeRules(rules.copy(tries = it.toInt())); close() },
            onDismiss = close,
        )
        RuleDialog.Start -> ChoiceDialog(
            stringResource(R.string.rules_start_time),
            listOf(10, 20, 30, 45, 60).map { Choice(it.toString(), stringResource(R.string.playback_seconds, it)) },
            rules.startSeconds.toString(),
            default = d.rules.startSeconds.toString(),
            onPick = { s.changeRules(rules.copy(startSeconds = it.toInt())); close() },
            onDismiss = close,
        )
        RuleDialog.Keep -> ChoiceDialog(
            stringResource(R.string.rules_keep),
            listOf(1, 12, 24, 72, 168, 720).map { Choice(it.toString(), keepLabel(it)) },
            rules.reuseHours.toString(),
            default = d.rules.reuseHours.toString(),
            onPick = { s.changeRules(rules.copy(reuseHours = it.toInt())); close() },
            onDismiss = close,
        )
        else -> Unit
    }
}

@Composable
private fun keepLabel(hours: Int): String =
    if (hours <= 24) stringResource(R.string.rules_hours, hours) else stringResource(R.string.rules_days, hours / 24)

private fun Set<String>.toggled(value: String): Set<String> = if (value in this) this - value else this + value
