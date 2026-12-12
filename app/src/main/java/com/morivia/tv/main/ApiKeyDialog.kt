package com.morivia.tv.main

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.KeyLink
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.TextEntryDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Connects a service that only knows API keys the same way as the debrid services: first how, then either
 * a code to scan, where the phone pastes the key, or the key typed with the remote.
 * [connect] returns null when the key worked, otherwise what went wrong.
 */
@Composable
internal fun ApiKeyDialog(
    title: String,
    keyPage: String,
    onDone: () -> Unit,
    /** The way already picked ([KEY_WAY_WEB] or [KEY_WAY_TYPED]), or null to ask first. */
    way: String? = null,
    /** Typing with the remote, when it is not the plain key box: a field that may be left empty, say. */
    typed: (@Composable () -> Unit)? = null,
    connect: suspend (String) -> String?,
) {
    var picked by remember { mutableStateOf(way) }
    when (picked) {
        null -> ChoiceDialog(
            title,
            listOf(
                Choice(KEY_WAY_WEB, stringResource(R.string.key_with_web)),
                Choice(KEY_WAY_TYPED, stringResource(R.string.debrid_with_key)),
            ),
            KEY_WAY_WEB,
            mark = false,
            onPick = { picked = it },
            onDismiss = onDone,
        )
        KEY_WAY_WEB -> WebKeyDialog(title, keyPage, onDone, connect)
        else -> if (typed != null) typed() else TypedKeyDialog(title, keyPage, onDone, connect)
    }
}

/** The key typed with the remote. */
@Composable
internal fun TypedKeyDialog(title: String, keyPage: String, onDone: () -> Unit, connect: suspend (String) -> String?) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    TextEntryDialog(
        title = title,
        hint = stringResource(R.string.debrid_key_hint),
        confirmLabel = stringResource(R.string.debrid_connect),
        busy = busy,
        error = error,
        message = stringResource(R.string.debrid_key_message, keyPage),
        onConfirm = { key ->
            if (key.isBlank() || busy) return@TextEntryDialog
            busy = true
            error = null
            scope.launch {
                val problem = connect(key)
                if (problem == null) onDone() else error = problem
                busy = false
            }
        },
        onDismiss = onDone,
    )
}

/**
 * A code to scan or type on morivia.app, where the viewer pastes the key. The page locks it so only this TV
 * can read it; the TV tries it with the service and tells the page how it went. No sign-in is needed.
 */
@Composable
private fun WebKeyDialog(title: String, keyPage: String, onDone: () -> Unit, connect: suspend (String) -> String?) {
    var attempt by remember { mutableIntStateOf(0) }
    var link by remember { mutableStateOf<KeyLink?>(null) }
    var failed by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var worked by remember { mutableStateOf(false) }
    val current by rememberUpdatedState(connect)
    val done by rememberUpdatedState(onDone)
    LaunchedEffect(attempt) {
        failed = false
        problem = null
        link = null
        val made = try {
            KeyLink.start(AppGraph.account, title, keyPage)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
            return@LaunchedEffect
        }
        link = made
        val until = System.currentTimeMillis() + KEY_WAIT_MS
        while (System.currentTimeMillis() < until) {
            delay(1500)
            val key = try {
                made.take()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } ?: continue
            val wrong = current(key)
            if (wrong == null) {
                worked = true
                made.answer("ok")
                done()
                return@LaunchedEffect
            }
            // The page shows the same words, and the viewer can send another key at once.
            problem = wrong
            made.answer(wrong)
        }
        failed = true
    }
    // Closed without a key: the code goes from the server now rather than in ten minutes.
    DisposableEffect(Unit) { onDispose { if (!worked) link?.let { made -> AppGraph.scope.launch { made.drop() } } } }
    CodeDialog(
        title = title,
        qr = link?.webUrl,
        code = link?.code,
        page = link?.let { KeyLink.TYPE_PAGE },
        failed = failed,
        onRetry = { attempt++ },
        onDone = onDone,
        note = problem ?: stringResource(R.string.debrid_key_message, keyPage),
        noteIsError = problem != null,
    )
}

internal const val KEY_WAY_CODE = "code"
internal const val KEY_WAY_WEB = "web"
internal const val KEY_WAY_TYPED = "key"

private const val KEY_WAIT_MS = 10 * 60_000L
