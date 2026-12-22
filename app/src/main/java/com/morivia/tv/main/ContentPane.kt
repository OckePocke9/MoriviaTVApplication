package com.morivia.tv.main

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.Addon
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaDialog
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.SettingToggle
import kotlinx.coroutines.delay
import com.morivia.tv.design.TextEntryDialog
import kotlinx.coroutines.launch

/** Settings → Content & discovery: the installed add-ons and their order. */
@Composable
internal fun ContentPane() {
    val store = AppGraph.addons
    val scope = rememberCoroutineScope()
    var installing by remember { mutableStateOf(false) }
    var phone by remember { mutableStateOf(false) }
    var installBusy by remember { mutableStateOf(false) }
    var installError by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var openAddonId by remember { mutableStateOf<String?>(null) }
    val installFailed = stringResource(R.string.addons_install_failed)
    var removed by remember { mutableIntStateOf(0) }
    val installRow = remember { FocusRequester() }
    FocusAfterRemoval(removed, installRow)

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PaneTitle(stringResource(R.string.settings_content))
        BasicText(stringResource(R.string.addons_title), style = MoriviaText.RowTitle.copy(color = Color.White))
        BasicText(stringResource(R.string.addons_intro), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
        Spacer(Modifier.height(6.dp))
        // Profiles 2–6 only: add-ons of the profile's own, or the first profile's (379).
        val profiles = AppGraph.profiles
        val profileId = profiles.activeId
        if (profileId != null && profileId != profiles.primaryId) {
            val own = profiles.ownsAddons(profileId)
            SettingToggle(
                title = stringResource(R.string.addons_own),
                checked = own,
                onChange = { AppGraph.changeOwnAddons(it) },
                subtitle = if (own) stringResource(R.string.addons_own_on) else stringResource(R.string.addons_own_off, profiles.profiles.firstOrNull()?.name.orEmpty()),
                softSubtitle = true,
            )
        }
        SettingRow(
            title = stringResource(R.string.addons_install),
            modifier = Modifier.focusRequester(installRow),
            subtitle = stringResource(R.string.addons_install_sub),
            onClick = {
                installError = null
                installing = true
            },
        )
        SettingRow(
            title = stringResource(R.string.addons_refresh),
            subtitle = stringResource(if (refreshing) R.string.addons_refreshing else R.string.addons_refresh_sub),
            onClick = {
                if (!refreshing) {
                    refreshing = true
                    scope.launch {
                        store.refreshAll()
                        AppGraph.showNotice(R.string.addons_refreshed)
                        refreshing = false
                    }
                }
            },
        ) { if (refreshing) MoriviaSpinner(size = 22.dp) }
        SettingRow(
            title = stringResource(R.string.phone_title),
            subtitle = stringResource(R.string.phone_sub),
            onClick = { phone = true },
        )
        Spacer(Modifier.height(8.dp))
        if (store.addons.isEmpty()) {
            BasicText(stringResource(R.string.addons_none), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        }
        store.addons.forEachIndexed { index, addon ->
            SettingRow(
                title = addon.name,
                subtitle = addonSummary(addon),
                onClick = { openAddonId = addon.id },
                leading = { AddonLogo(addon) },
            ) { focused ->
                BasicText(
                    "${index + 1}",
                    style = MoriviaText.Small.copy(color = if (focused) MoriviaColors.InkDark.copy(alpha = 0.6f) else MoriviaColors.TextTertiary),
                )
            }
        }
        if (!AppGraph.experience.essential) {
            if (com.morivia.tv.design.paneRow() != null) MediaServersSection()
            if (com.morivia.tv.design.paneRow() != null) PluginsSection()
            if (com.morivia.tv.design.paneRow() != null) CollectionsSection()
            if (com.morivia.tv.design.paneRow() != null) CatalogArrangement()
        }
    }

    if (installing) {
        TextEntryDialog(
            title = stringResource(R.string.addons_install),
            message = stringResource(R.string.addons_install_message),
            hint = stringResource(R.string.addons_install_hint),
            confirmLabel = stringResource(R.string.addons_install_button),
            busy = installBusy,
            error = installError,
            onConfirm = { url ->
                installBusy = true
                installError = null
                scope.launch {
                    val result = runCatching { store.install(url, byUser = true) }
                    installBusy = false
                    if (result.isSuccess) {
                        installing = false
                        AppGraph.showNotice(R.string.addons_installed)
                    } else {
                        installError = installFailed
                    }
                }
            },
            onDismiss = { installing = false },
        )
    }

    if (phone) PhoneDialog { phone = false }

    val open = store.addons.firstOrNull { it.id == openAddonId }
    if (open != null) {
        AddonDialog(
            addon = open,
            position = store.addons.indexOf(open),
            count = store.addons.size,
            onMove = { store.move(open, it) },
            onRemove = {
                store.removeByUser(open)
                openAddonId = null
                removed++
            },
            onDismiss = { openAddonId = null },
        )
    }
}

@Composable
private fun addonSummary(addon: Addon): String {
    val parts = buildList {
        if (addon.version.isNotBlank()) add("v${addon.version}")
        addon.resources.mapNotNull { r ->
            when (r.name) {
                "catalog" -> R.string.addons_res_catalogs
                "meta" -> R.string.addons_res_details
                "stream" -> R.string.addons_res_streams
                "subtitles" -> R.string.addons_res_subtitles
                "addon_catalog" -> R.string.addons_res_addon_lists
                else -> null
            }
        }.distinct().forEach { add(stringResource(it)) }
    }
    return parts.joinToString(" · ")
}

/** A removed row takes the focus with it; once the dialog has closed, [requester] gets it. */
@Composable
internal fun FocusAfterRemoval(removals: Int, requester: FocusRequester) {
    LaunchedEffect(removals) {
        if (removals > 0) {
            delay(120)
            runCatching { requester.requestFocus() }
        }
    }
}

@Composable
private fun AddonLogo(addon: Addon) {
    Box(
        Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = 0.55f)),
        contentAlignment = Alignment.Center,
    ) {
        // The initial stands in until the logo has loaded, so a see-through logo never shows it behind.
        var loaded by remember(addon.logo) { mutableStateOf(false) }
        if (!loaded) BasicText(addon.name.take(1).uppercase(), style = MoriviaText.RowTitle.copy(color = Color.White))
        if (addon.logo != null) {
            AsyncImage(
                model = addon.logo,
                contentDescription = null,
                onSuccess = { loaded = true },
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(40.dp),
            )
        }
    }
}

@Composable
private fun AddonDialog(
    addon: Addon,
    position: Int,
    count: Int,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    var confirmRemove by remember(addon.id) { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    MoriviaDialog(onDismiss = onDismiss) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AddonLogo(addon)
            Spacer(Modifier.size(14.dp))
            Column {
                BasicText(addon.name, style = MoriviaText.Title.copy(color = Color.White))
                BasicText(addonSummary(addon), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
            }
        }
        if (addon.description.isNotBlank()) {
            Spacer(Modifier.height(14.dp))
            BasicText(
                addon.description,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                style = MoriviaText.Content.copy(color = MoriviaColors.TextSecondary),
            )
        }
        Spacer(Modifier.height(8.dp))
        BasicText(
            addon.manifestUrl,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary),
        )
        Spacer(Modifier.height(6.dp))
        BasicText(
            stringResource(R.string.addons_position, position + 1, count),
            style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary),
        )
        Spacer(Modifier.height(22.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CapsuleButton(
                stringResource(R.string.addons_move_up),
                onClick = { onMove(-1) },
                modifier = Modifier.fillMaxWidth().focusRequester(first),
            )
            CapsuleButton(stringResource(R.string.addons_move_down), onClick = { onMove(1) }, modifier = Modifier.fillMaxWidth())
            CapsuleButton(
                stringResource(if (confirmRemove) R.string.addons_remove_confirm else R.string.addons_remove),
                onClick = { if (confirmRemove) onRemove() else confirmRemove = true },
                modifier = Modifier.fillMaxWidth(),
            )
            CapsuleButton(stringResource(R.string.addons_close), onClick = onDismiss, modifier = Modifier.fillMaxWidth())
        }
    }
}
