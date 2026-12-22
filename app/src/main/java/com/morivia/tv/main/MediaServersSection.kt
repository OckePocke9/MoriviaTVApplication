package com.morivia.tv.main

import androidx.compose.foundation.text.BasicText
import com.morivia.tv.design.Reveal
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.MediaServer
import com.morivia.tv.data.MediaStore
import com.morivia.tv.data.PlexPin
import com.morivia.tv.data.PlexServer
import com.morivia.tv.data.PlexUser
import com.morivia.tv.data.ServerCode
import com.morivia.tv.data.ServerKind
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.SettingToggle
import com.morivia.tv.design.TextEntryDialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The step of adding (or looking after) a server that is on screen. */
private sealed interface ServerDialog {
    data object Kind : ServerDialog
    data class Address(val kind: ServerKind, val initial: String = "") : ServerDialog
    data class How(val kind: ServerKind, val address: String) : ServerDialog
    data class Quick(val kind: ServerKind, val address: String) : ServerDialog
    data class User(val kind: ServerKind, val address: String) : ServerDialog
    data class Password(val kind: ServerKind, val address: String, val user: String) : ServerDialog
    data object PlexCode : ServerDialog
    data class PlexPeople(val token: String, val users: List<PlexUser>) : ServerDialog
    data class PlexPinEntry(val token: String, val user: PlexUser) : ServerDialog
    data class PlexPick(val token: String) : ServerDialog
    data class Manage(val id: String) : ServerDialog
}

/** Settings → Content & discovery → Media servers. */
@Composable
internal fun MediaServersSection() {
    val media = AppGraph.media
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<ServerDialog?>(null) }
    val close = { dialog = null }

    Heading(stringResource(R.string.media_title))
    BasicText(stringResource(R.string.media_intro), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
    OwnDataToggle(com.morivia.tv.data.OwnData.MEDIA, R.string.media_own, R.string.media_own_on, R.string.media_own_off)
    media.servers.forEach { server ->
        val on = server.libraries.count { it.enabled }
        SettingRow(
            title = server.name,
            subtitle = "${server.kind.label}  ·  ${stringResource(R.string.media_libraries, on, server.libraries.size)}",
            onClick = { dialog = ServerDialog.Manage(server.id) },
        )
    }
    SettingRow(title = stringResource(R.string.media_add), onClick = { dialog = ServerDialog.Kind })
    Reveal(media.servers.isNotEmpty()) {
        SettingToggle(
            stringResource(R.string.media_addon_metadata),
            media.addonMetadata,
            { media.changeAddonMetadata(it) },
            subtitle = stringResource(R.string.media_addon_metadata_sub),
            default = true,
        )
    }

    when (val open = dialog) {
        null -> Unit
        ServerDialog.Kind -> ChoiceDialog(
            stringResource(R.string.media_add),
            ServerKind.entries.map { Choice(it.name, it.label) },
            ServerKind.Jellyfin.name,
            mark = false,
            onPick = {
                val kind = ServerKind.valueOf(it)
                dialog = if (kind == ServerKind.Plex) ServerDialog.PlexCode else ServerDialog.Address(kind)
            },
            onDismiss = close,
        )
        is ServerDialog.Address -> TextEntryDialog(
            title = open.kind.label,
            hint = "http://192.168.1.10:8096",
            confirmLabel = stringResource(R.string.media_next),
            busy = false,
            error = null,
            initial = open.initial,
            message = stringResource(R.string.media_address),
            onConfirm = { address ->
                dialog = if (open.kind == ServerKind.Emby) ServerDialog.User(open.kind, address) else ServerDialog.How(open.kind, address)
            },
            onDismiss = close,
        )
        is ServerDialog.How -> ChoiceDialog(
            open.kind.label,
            listOf(
                Choice("quick", stringResource(R.string.media_quick), stringResource(R.string.media_quick_sub)),
                Choice("password", stringResource(R.string.media_password_way)),
            ),
            "quick",
            mark = false,
            onPick = {
                dialog = if (it == "quick") ServerDialog.Quick(open.kind, open.address) else ServerDialog.User(open.kind, open.address)
            },
            onDismiss = close,
        )
        is ServerDialog.Quick -> QuickConnectDialog(open.kind, open.address, close)
        is ServerDialog.User -> TextEntryDialog(
            title = open.kind.label,
            hint = stringResource(R.string.media_user),
            confirmLabel = stringResource(R.string.media_next),
            busy = false,
            error = null,
            onConfirm = { dialog = ServerDialog.Password(open.kind, open.address, it) },
            onDismiss = close,
        )
        is ServerDialog.Password -> PasswordDialog(open, close)
        ServerDialog.PlexCode -> PlexCodeDialog(
            onToken = { token, users -> dialog = if (users.size > 1) ServerDialog.PlexPeople(token, users) else ServerDialog.PlexPick(token) },
            onDone = close,
        )
        is ServerDialog.PlexPeople -> ChoiceDialog(
            stringResource(R.string.media_who),
            open.users.map { Choice(it.uuid, it.name) },
            open.users.first().uuid,
            onPick = { uuid ->
                val user = open.users.first { it.uuid == uuid }
                if (user.protected) {
                    dialog = ServerDialog.PlexPinEntry(open.token, user)
                } else {
                    close()
                    scope.launch {
                        val token = runCatching { media.plexSwitch(open.token, user, null) }.getOrNull()
                        if (token == null) AppGraph.showNotice(R.string.media_failed) else dialog = ServerDialog.PlexPick(token)
                    }
                }
            },
            onDismiss = close,
        )
        is ServerDialog.PlexPinEntry -> {
            var busy by remember { mutableStateOf(false) }
            var error by remember { mutableStateOf<String?>(null) }
            val failed = stringResource(R.string.media_failed)
            TextEntryDialog(
                title = open.user.name,
                hint = "PIN",
                confirmLabel = stringResource(R.string.media_next),
                busy = busy,
                error = error,
                password = true,
                onConfirm = { pin ->
                    busy = true
                    scope.launch {
                        val token = runCatching { media.plexSwitch(open.token, open.user, pin) }.getOrNull()
                        busy = false
                        if (token == null) error = failed else dialog = ServerDialog.PlexPick(token)
                    }
                },
                onDismiss = close,
            )
        }
        is ServerDialog.PlexPick -> PlexServerDialog(open.token, close)
        is ServerDialog.Manage -> {
            val server = media.servers.firstOrNull { it.id == open.id }
            if (server != null) {
                ManageServerDialog(
                    server,
                    onSignIn = {
                        dialog = if (server.kind == ServerKind.Plex) ServerDialog.PlexCode else ServerDialog.Address(server.kind, server.url)
                    },
                    onDismiss = close,
                )
            }
        }
    }
}

@Composable
private fun ManageServerDialog(server: MediaServer, onSignIn: () -> Unit, onDismiss: () -> Unit) {
    val media = AppGraph.media
    val choices = buildList {
        server.libraries.forEach { add(Choice(it.id, (if (it.enabled) "✓  " else "     ") + it.name, typeLabel(it.type))) }
        add(Choice("\u0000import", stringResource(R.string.media_import), stringResource(R.string.media_import_sub)))
        add(Choice("\u0000refresh", stringResource(R.string.media_refresh)))
        add(Choice("\u0000again", stringResource(R.string.media_again)))
        add(Choice("\u0000remove", stringResource(R.string.media_remove)))
    }
    ChoiceDialog(
        server.name,
        choices,
        "",
        // A library switches on or off in place, so the list stays open with its new mark.
        stays = server.libraries.map { it.id }.toSet(),
        onPick = { picked ->
            when (picked) {
                "\u0000import" -> {
                    onDismiss()
                    AppGraph.scope.launch {
                        val done = AppGraph.importMediaHistory(server)
                        AppGraph.showNotice(if (done) R.string.media_imported else R.string.media_failed)
                    }
                }
                "\u0000refresh" -> {
                    onDismiss()
                    AppGraph.scope.launch {
                        val done = runCatching { media.refresh(server) }.isSuccess
                        AppGraph.showNotice(if (done) R.string.media_refreshed else R.string.media_failed)
                    }
                }
                "\u0000again" -> onSignIn()
                "\u0000remove" -> {
                    media.remove(server)
                    onDismiss()
                }
                else -> media.toggle(server, picked)
            }
        },
        onDismiss = onDismiss,
    )
}

@Composable
private fun PasswordDialog(open: ServerDialog.Password, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val wrong = stringResource(R.string.media_wrong)
    val failed = stringResource(R.string.media_failed)
    TextEntryDialog(
        title = open.user,
        hint = stringResource(R.string.media_password),
        confirmLabel = stringResource(R.string.debrid_connect),
        busy = busy,
        error = error,
        password = true,
        // Jellyfin and Emby users may have no password at all.
        allowBlank = true,
        message = stringResource(R.string.media_password_note),
        onConfirm = { password ->
            busy = true
            error = null
            scope.launch {
                val result = runCatching { AppGraph.media.signIn(open.kind, open.address, open.user, password) }
                busy = false
                val problem = result.exceptionOrNull()
                when {
                    problem == null -> onDone()
                    (problem as? com.morivia.tv.data.MediaServerException)?.code == 401 -> error = wrong
                    else -> error = failed
                }
            }
        },
        onDismiss = onDone,
    )
}

@Composable
private fun QuickConnectDialog(kind: ServerKind, address: String, onDone: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var code by remember { mutableStateOf<ServerCode?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(attempt) {
        code = null
        failed = false
        val started = runCatching { AppGraph.media.startQuickConnect(address) }.getOrNull()
        if (started == null) {
            failed = true
            return@LaunchedEffect
        }
        code = started
        repeat(60) {
            delay(5000)
            if (runCatching { AppGraph.media.checkQuickConnect(kind, address, started) }.getOrDefault(false)) {
                onDone()
                return@LaunchedEffect
            }
        }
        failed = true
    }
    CodeDialog(
        title = stringResource(R.string.media_quick),
        qr = code?.let { address },
        code = code?.code,
        page = code?.let { address },
        failed = failed,
        onRetry = { attempt++ },
        onDone = onDone,
    )
}

@Composable
private fun PlexCodeDialog(onToken: (String, List<PlexUser>) -> Unit, onDone: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var pin by remember { mutableStateOf<PlexPin?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(attempt) {
        pin = null
        failed = false
        val started = runCatching { AppGraph.media.startPlexPin() }.getOrNull()
        if (started == null) {
            failed = true
            return@LaunchedEffect
        }
        pin = started
        repeat(180) {
            delay(3000)
            val token = runCatching { AppGraph.media.checkPlexPin(started) }.getOrNull()
            if (token != null) {
                onToken(token, AppGraph.media.plexUsers(token))
                return@LaunchedEffect
            }
        }
        failed = true
    }
    CodeDialog(
        title = ServerKind.Plex.label,
        qr = pin?.let { MediaStore.PLEX_PAGE },
        code = pin?.code,
        page = MediaStore.PLEX_PAGE,
        failed = failed,
        onRetry = { attempt++ },
        onDone = onDone,
    )
}

@Composable
private fun PlexServerDialog(token: String, onDone: () -> Unit) {
    var found by remember { mutableStateOf<List<PlexServer>?>(null) }
    LaunchedEffect(token) { found = runCatching { AppGraph.media.plexServers(token) }.getOrDefault(emptyList()) }
    val list = found
    val choices = when {
        list == null -> listOf(Choice("", stringResource(R.string.media_looking)))
        list.isEmpty() -> listOf(Choice("", stringResource(R.string.media_no_servers)))
        else -> list.map { Choice(it.url, it.name, if (it.relayed) stringResource(R.string.media_relay) else it.url) }
    }
    ChoiceDialog(
        ServerKind.Plex.label,
        choices,
        "",
        // "Looking…" picks nothing, so it leaves the list open until the servers are found.
        stays = if (list == null) setOf("") else emptySet(),
        onPick = { url ->
            val server = list?.firstOrNull { it.url == url }
            if (server != null) {
                onDone()
                AppGraph.scope.launch {
                    if (runCatching { AppGraph.media.addPlex(server) }.isFailure) AppGraph.showNotice(R.string.media_failed)
                }
            } else if (list != null) {
                onDone()
            }
        },
        onDismiss = onDone,
    )
}
