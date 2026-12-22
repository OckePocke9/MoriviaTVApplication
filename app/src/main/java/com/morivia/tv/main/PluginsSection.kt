package com.morivia.tv.main

import androidx.compose.foundation.layout.Spacer
import com.morivia.tv.design.Reveal
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.MetaDetail
import com.morivia.tv.data.MetaPreview
import com.morivia.tv.data.PluginException
import com.morivia.tv.data.PluginProvider
import com.morivia.tv.data.PluginRepository
import com.morivia.tv.data.Video
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.SettingToggle
import com.morivia.tv.design.TextEntryDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Settings → Content: plugin repositories and their providers. */
@Composable
internal fun PluginsSection() {
    val store = AppGraph.plugins
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var openUrl by remember { mutableStateOf<String?>(null) }
    var openProvider by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    val badAddress = stringResource(R.string.plugins_bad_address)
    val badFormat = stringResource(R.string.plugins_bad_format)
    val failed = stringResource(R.string.plugins_failed)
    val onWord = stringResource(R.string.plugins_on)
    val offWord = stringResource(R.string.plugins_off)
    var removed by remember { mutableIntStateOf(0) }
    val addRow = remember { FocusRequester() }
    FocusAfterRemoval(removed, addRow)

    Spacer(Modifier.height(14.dp))
    BasicText(stringResource(R.string.plugins_title), style = MoriviaText.RowTitle.copy(color = Color.White))
    BasicText(stringResource(R.string.plugins_intro), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
    OwnDataToggle(com.morivia.tv.data.OwnData.PLUGINS, R.string.plugins_own, R.string.plugins_own_on, R.string.plugins_own_off)
    Reveal(store.repositories.isNotEmpty()) {
        SettingToggle(stringResource(R.string.plugins_use), default = true, checked = store.enabled, onChange = store::changeEnabled)
    }
    store.repositories.forEach { repository ->
        SettingRow(
            title = repository.name,
            subtitle = stringResource(R.string.plugins_summary, repository.version, repository.providers.count { store.isOn(repository, it) }, repository.providers.size),
            onClick = { openUrl = repository.url },
        )
    }
    SettingRow(title = stringResource(R.string.plugins_add), modifier = Modifier.focusRequester(addRow), onClick = { error = null; adding = true })

    fun addRepository(address: String, done: () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try {
                store.add(address)
                done()
            } catch (e: CancellationException) {
                throw e
            } catch (e: PluginException) {
                error = when (e.message) {
                    "address" -> badAddress
                    "format", "empty" -> badFormat
                    else -> "$failed (${e.message})"
                }
            } catch (e: Exception) {
                error = failed
            }
            busy = false
        }
    }

    if (adding) {
        TextEntryDialog(
            title = stringResource(R.string.plugins_add),
            message = stringResource(R.string.plugins_add_message),
            hint = "https://…/manifest.json",
            confirmLabel = stringResource(R.string.plugins_add_button),
            busy = busy,
            error = error,
            onConfirm = { text -> addRepository(text) { adding = false } },
            onDismiss = { adding = false },
        )
    }

    val repository = store.repositories.firstOrNull { it.url == openUrl } ?: return
    val provider = repository.providers.firstOrNull { it.id == openProvider }

    fun test(r: PluginRepository, p: PluginProvider) {
        testing = p.name
        result = null
        AppGraph.scope.launch {
            // Public-domain titles: a film, or for series-only providers an old series episode.
            val series = p.types.isNotEmpty() && "movie" !in p.types
            val preview = if (series) {
                MetaPreview(id = "tt0055662", type = "series", name = "The Beverly Hillbillies", poster = null, releaseInfo = "1962")
            } else {
                MetaPreview(id = "tt0063350", type = "movie", name = "Night of the Living Dead", poster = null, releaseInfo = "1968")
            }
            val video = if (series) Video("tt0055662:1:1", "", 1, 1, null, null, null) else null
            result = try {
                val found = store.streams(r, p, MetaDetail.from(preview), video)
                AppGraph.text(R.string.count_label, preview.name + "  ·  " + AppGraph.text(R.string.player_sources), found.size)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppGraph.text(R.string.plugins_test_failed, e.message.orEmpty().take(200))
            }
        }
    }

    if (testing != null) {
        ChoiceDialog(
            testing.orEmpty(),
            listOf(Choice("close", result ?: stringResource(R.string.plugins_testing))),
            "",
            onPick = { testing = null },
            onDismiss = { testing = null },
        )
        return
    }

    if (provider != null) {
        val on = store.isOn(repository, provider)
        ChoiceDialog(
            provider.name,
            listOf(
                Choice("toggle", stringResource(if (on) R.string.plugins_turn_off else R.string.plugins_turn_on), provider.description.ifBlank { "v${provider.version}" }),
                Choice("test", stringResource(R.string.plugins_test)),
            ),
            "",
            onPick = { picked ->
                if (picked == "toggle") {
                    store.setOn(repository, provider, !on)
                    openProvider = null
                } else {
                    openProvider = null
                    test(repository, provider)
                }
            },
            onDismiss = { openProvider = null },
        )
        return
    }

    ChoiceDialog(
        repository.name,
        buildList {
            repository.providers.forEach { p ->
                add(Choice("p:${p.id}", p.name, if (store.isOn(repository, p)) onWord else offWord))
            }
            add(Choice("refresh", stringResource(if (busy) R.string.plugins_refreshing else R.string.plugins_refresh), error))
            add(Choice("remove", stringResource(R.string.plugins_remove), repository.url))
        },
        "",
        // Refresh shows "Refreshing…" and then any error in place, so the menu stays open for it.
        stays = setOf("refresh"),
        onPick = { picked ->
            when {
                picked.startsWith("p:") -> openProvider = picked.removePrefix("p:")
                picked == "refresh" -> if (!busy) addRepository(repository.url) {}
                picked == "remove" -> {
                    store.remove(repository)
                    openUrl = null
                    removed++
                }
            }
        },
        onDismiss = {
            openUrl = null
            error = null
        },
    )
}
