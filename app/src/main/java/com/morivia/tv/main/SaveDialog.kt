package com.morivia.tv.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.MetaPreview
import com.morivia.tv.data.TrackList
import com.morivia.tv.data.TrackSource
import com.morivia.tv.data.WATCHLIST
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceRow
import com.morivia.tv.design.MoriviaDialog
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private data class Target(val service: TrackSource?, val list: TrackList)

/** The lists of a service a title can be put on: Trakt's watchlist and own lists, Simkl's statuses, MDBList's watchlist. */
private suspend fun targetsOf(service: TrackSource): List<Target> {
    if (service === AppGraph.mdblist) return listOf(Target(service, TrackList(WATCHLIST, AppGraph.text(R.string.list_watchlist))))
    val lists = try {
        service.lists()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        listOf(TrackList(WATCHLIST, AppGraph.text(R.string.list_watchlist)))
    }
    return lists.map { Target(service, it) }
}

/**
 * Where to keep a title when tracking services are connected. Every list is a tick that can be
 * set or cleared on its own, so one visit can put the title on several.
 */
@Composable
internal fun SaveDialog(title: MetaPreview, onDone: () -> Unit) {
    val history = AppGraph.history
    var targets by remember { mutableStateOf(listOf(Target(null, TrackList("local", "")))) }
    var loading by remember { mutableStateOf(true) }
    val on = remember { mutableStateMapOf<String, Boolean>() }
    fun keyOf(t: Target) = "${t.service?.label}/${t.list.id}"

    LaunchedEffect(title.id) {
        AppGraph.trackSources.forEach { service ->
            val found = targetsOf(service)
            targets = targets + found
            found.forEach { target ->
                val inside = try {
                    service.items(target.list.id).any { it.id == title.id }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
                on[keyOf(target)] = inside
            }
        }
        loading = false
    }

    fun toggle(target: Target) {
        val service = target.service
        if (service == null) {
            history.toggleLibrary(title)
            return
        }
        val key = keyOf(target)
        val was = on[key] ?: return
        // Simkl keeps one status per title, and clearing any but Plan to Watch would erase its history.
        if (service === AppGraph.simkl && was && target.list.id != "plantowatch") {
            AppGraph.showNotice(R.string.simkl_one_status)
            return
        }
        on[key] = !was
        AppGraph.scope.launch {
            val done = runCatching {
                when {
                    service === AppGraph.simkl && !was -> AppGraph.simkl.moveTo(title, target.list.id)
                    service === AppGraph.trakt && target.list.id != WATCHLIST -> AppGraph.trakt.listItem(target.list.id, title, !was)
                    else -> service.watchlist(title, !was)
                }
            }.isSuccess
            if (!done) {
                on[key] = was
                AppGraph.showNotice(R.string.tracking_sync_failed)
            } else if (service === AppGraph.simkl && !was) {
                on.keys.filter { it.startsWith("${service.label}/") && it != key }.forEach { on[it] = false }
            }
        }
    }

    val first = remember { FocusRequester() }
    MoriviaDialog(onDismiss = onDone, width = 560.dp) {
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        BasicText(title.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(18.dp))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(targets, key = { _, t -> keyOf(t) }) { index, target ->
                val label = target.service?.let { "${it.label} · ${target.list.name}" } ?: MORIVIA_LIBRARY
                val chosen = if (target.service == null) history.inLibrary(title.id) else on[keyOf(target)] == true
                ChoiceRow(
                    Choice(keyOf(target), label),
                    chosen = chosen,
                    modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
                    onClick = { toggle(target) },
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            CapsuleButton(stringResource(R.string.save_done), onClick = onDone, primary = true)
            if (loading) MoriviaSpinner(size = 24.dp)
        }
    }
}
