package com.morivia.tv.main

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.PhoneChange
import com.morivia.tv.data.PhoneEntry
import com.morivia.tv.data.PhonePageTexts
import com.morivia.tv.data.PhoneServer
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaDialog
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.QrCode
import kotlinx.coroutines.launch

/** Shows the address for the phone, then asks the TV to confirm or reject what the phone sent. */
@Composable
internal fun PhoneDialog(onDone: () -> Unit) {
    val addons = AppGraph.addons
    val collections = AppGraph.collections
    val plugins = AppGraph.plugins
    val texts = PhonePageTexts(
        title = "Morivia",
        addons = stringResource(R.string.addons_title),
        address = stringResource(R.string.phone_page_url),
        add = stringResource(R.string.phone_page_add),
        collections = stringResource(R.string.phone_page_collections),
        import = stringResource(R.string.phone_page_import),
        send = stringResource(R.string.phone_page_send),
        sent = stringResource(R.string.phone_page_sent),
        stale = stringResource(R.string.phone_page_stale),
        plugins = stringResource(R.string.phone_page_plugins),
    )
    var change by remember { mutableStateOf<PhoneChange?>(null) }
    var failed by remember { mutableStateOf<List<String>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var round by remember { mutableIntStateOf(0) }
    // A new page after every answer, so the phone always sees the current lists. The page is plain http on the home
    // network and an address can hold a key, so it shows only each one's name and host, and its rows come back by
    // an id made for this page alone, never by the address and never by a place that could have shifted (388).
    val server = remember(round) {
        val shownAddons = rowIds(ROW_ADDON, addons.addons.map { it.manifestUrl })
        val shownRepositories = rowIds(ROW_PLUGIN, plugins.repositories.map { it.url })
        PhoneServer(
            texts,
            addons.addons.mapIndexed { i, it -> PhoneEntry(shownAddons.keys.elementAt(i), shownName(it.name, it.manifestUrl)) },
            collections.collections.map { PhoneEntry(it.id, it.title) },
            plugins.repositories.mapIndexed { i, it -> PhoneEntry(shownRepositories.keys.elementAt(i), shownName(it.name, it.url)) },
            // Rows from another page (an old tab on the phone) change nothing, and the phone says the page is out of date.
            accepts = { sent -> !unknownRow(sent.addons, ROW_ADDON, shownAddons) && !unknownRow(sent.plugins, ROW_PLUGIN, shownRepositories) },
        ) { sent ->
            change = sent.copy(
                addons = sent.addons.map { fromRow(it, ROW_ADDON, shownAddons) }.filter { it.isNotEmpty() },
                plugins = sent.plugins.map { fromRow(it, ROW_PLUGIN, shownRepositories) }.filter { it.isNotEmpty() },
            )
        }
    }
    DisposableEffect(server) { onDispose { server.close() } }
    val scope = rememberCoroutineScope()
    val button = remember { FocusRequester() }
    val pending = change

    MoriviaDialog(onDismiss = onDone, width = 640.dp) {
        LaunchedEffect(pending != null, failed.isNotEmpty()) { runCatching { button.requestFocus() } }
        if (failed.isNotEmpty()) {
            BasicText(stringResource(R.string.phone_title), style = MoriviaText.Title.copy(color = Color.White))
            Spacer(Modifier.height(14.dp))
            BasicText(stringResource(R.string.phone_failed, failed.joinToString("\n")), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
            Spacer(Modifier.height(22.dp))
            CapsuleButton(stringResource(R.string.addons_close), onClick = onDone, modifier = Modifier.focusRequester(button), primary = true)
        } else if (pending == null) {
            BasicText(stringResource(R.string.phone_title), style = MoriviaText.Title.copy(color = Color.White))
            Spacer(Modifier.height(14.dp))
            BasicText(stringResource(R.string.addons_tv_page_here), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
            Spacer(Modifier.height(18.dp))
            val url = server.url
            if (url == null) {
                BasicText(stringResource(R.string.phone_no_network), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(190.dp).clip(RoundedCornerShape(14.dp)).background(Color.White).padding(14.dp)) {
                        QrCode(url, Modifier.fillMaxSize())
                    }
                    Spacer(Modifier.width(24.dp))
                    BasicText(url, style = MoriviaText.Small.copy(color = Color.White))
                }
            }
            Spacer(Modifier.height(18.dp))
            BasicText(stringResource(R.string.addons_tv_page_account), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
            Spacer(Modifier.height(22.dp))
            CapsuleButton(stringResource(R.string.addons_close), onClick = onDone, modifier = Modifier.focusRequester(button))
        } else {
            val installed = addons.addons
            val added = pending.addons.filter { url -> installed.none { it.manifestUrl == url } }
            val removed = installed.filter { it.manifestUrl !in pending.addons }.map { it.name }
            val dropped = collections.collections.filter { it.id !in pending.collections }.map { it.title }
            val kept = installed.map { it.manifestUrl }.filter { it in pending.addons }
            val keptCollections = collections.collections.map { it.id }.filter { it in pending.collections }
            val repositories = plugins.repositories
            // A typed short form or address counts as the repository it stands for.
            val wanted = pending.plugins.map { typed -> runCatching { plugins.address(typed) }.getOrDefault(typed) }
            val newRepositories = wanted.filter { url -> repositories.none { it.url == url } }
            val goneRepositories = repositories.filter { it.url !in wanted }
            val keptRepositories = repositories.map { it.url }.filter { it in wanted }
            val reordered = kept != pending.addons.filter { it in kept } || keptCollections != pending.collections.filter { it in keptCollections } ||
                keptRepositories != wanted.filter { it in keptRepositories }
            val lines = listOfNotNull(
                (added + newRepositories).takeIf { it.isNotEmpty() }?.let { stringResource(R.string.phone_adds, it.joinToString(", ")) },
                (removed + dropped + goneRepositories.map { it.name }).takeIf { it.isNotEmpty() }?.let { stringResource(R.string.phone_removes, it.joinToString(", ")) },
                if (reordered) stringResource(R.string.phone_order) else null,
                if (pending.imported.isNotBlank()) stringResource(R.string.phone_imports) else null,
            )
            BasicText(stringResource(R.string.phone_confirm_title), style = MoriviaText.Title.copy(color = Color.White))
            Spacer(Modifier.height(14.dp))
            if (lines.isEmpty()) {
                BasicText(stringResource(R.string.phone_no_changes), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
            }
            lines.forEach {
                BasicText(it, maxLines = 5, overflow = TextOverflow.Ellipsis, style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
                Spacer(Modifier.height(6.dp))
            }
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // "Reject" has the focus, so a stray press changes nothing.
                CapsuleButton(
                    stringResource(R.string.phone_reject),
                    onClick = {
                        if (!busy) {
                            change = null
                            round++
                        }
                    },
                    modifier = Modifier.focusRequester(button),
                    primary = true,
                )
                CapsuleButton(
                    stringResource(R.string.phone_confirm),
                    onClick = {
                        if (busy) return@CapsuleButton
                        busy = true
                        scope.launch {
                            val problems = addons.arrange(pending.addons, byUser = true).toMutableList()
                            collections.arrange(pending.collections)
                            goneRepositories.forEach(plugins::remove)
                            newRepositories.forEach { url -> if (runCatching { plugins.add(url) }.isFailure) problems += url }
                            plugins.arrange(wanted)
                            if (pending.imported.isNotBlank() && runCatching { collections.importJson(pending.imported) }.isFailure) {
                                problems += "JSON"
                            }
                            busy = false
                            if (problems.isEmpty()) {
                                AppGraph.showNotice(R.string.phone_done)
                                onDone()
                            } else {
                                failed = problems
                            }
                        }
                    },
                )
                if (busy) MoriviaSpinner(size = 22.dp)
            }
        }
    }
}

/** What a row of the phone's page sends back for an add-on or repository already here: an id made for that page. */
internal const val ROW_ADDON = "#addon-"
internal const val ROW_PLUGIN = "#plugin-"

private val rowRandom = java.security.SecureRandom()

/** Each address under a short random id of its own, in the list's order; the ids hold nothing of the address. */
internal fun rowIds(prefix: String, addresses: List<String>): LinkedHashMap<String, String> {
    val ids = LinkedHashMap<String, String>()
    for (address in addresses) {
        var id: String
        do {
            id = prefix + (1..8).map { "abcdefghjkmnpqrstuvwxyz23456789"[rowRandom.nextInt(31)] }.joinToString("")
        } while (id in ids)
        ids[id] = address
    }
    return ids
}

/** The name and the host of an address, without anything after the host (where a key may be). */
internal fun shownName(name: String, address: String): String {
    val host = runCatching { java.net.URI(address.trim()).host }.getOrNull()?.removePrefix("www.")
    return if (host.isNullOrBlank() || host == name) name else "$name · $host"
}

/** A row from the page as the address it stands for: an id in [shown], or what was typed on the phone. */
internal fun fromRow(value: String, prefix: String, shown: Map<String, String>): String =
    if (value.startsWith(prefix)) shown[value] ?: "" else value

/** Whether the page sent a row it never showed, as a page from before would: then none of what it sent is taken. */
internal fun unknownRow(values: List<String>, prefix: String, shown: Map<String, String>): Boolean =
    values.any { it.startsWith(prefix) && it !in shown }
