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
import androidx.compose.runtime.mutableIntStateOf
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
import com.morivia.tv.data.OwnList
import com.morivia.tv.data.TrackList
import com.morivia.tv.data.TrackSource
import com.morivia.tv.data.WATCHLIST
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.ChoiceRow
import com.morivia.tv.design.MoriviaDialog
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.TextEntryDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private sealed interface ListStep {
    data class Menu(val list: TrackList) : ListStep
    data object New : ListStep
    data class Rename(val list: OwnList) : ListStep
    data class Describe(val list: OwnList) : ListStep
    data class Privacy(val list: OwnList) : ListStep
    data class Delete(val list: OwnList) : ListStep
}

/** The key a hidden list is remembered by. */
internal fun listKey(service: TrackSource, list: TrackList) = "${service.label}/${list.id}"

/**
 * Which of a service's lists the Library shows; on Trakt also making, renaming, describing,
 * ordering and deleting the viewer's own lists.
 */
@Composable
internal fun ManageListsDialog(service: TrackSource, onChanged: () -> Unit, onDismiss: () -> Unit) {
    val trakt = AppGraph.trakt.takeIf { service === it }
    val settings = AppGraph.settings
    var lists by remember { mutableStateOf<List<TrackList>?>(null) }
    var own by remember { mutableStateOf<List<OwnList>>(emptyList()) }
    var round by remember { mutableIntStateOf(0) }
    var step by remember { mutableStateOf<ListStep?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(round) {
        try {
            own = trakt?.ownLists().orEmpty()
            lists = service.lists()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lists = emptyList()
            AppGraph.showNotice(R.string.tracking_sync_failed)
        }
    }

    /** Runs a change on the service and then reads the lists again. */
    fun change(action: suspend () -> Unit) {
        busy = true
        AppGraph.scope.launch {
            val done = runCatching { action() }.isSuccess
            busy = false
            step = null
            if (done) {
                round++
                onChanged()
            } else {
                AppGraph.showNotice(R.string.tracking_sync_failed)
            }
        }
    }

    val shownWord = stringResource(R.string.lists_shown)
    val hiddenWord = stringResource(R.string.lists_hidden)
    val first = remember { FocusRequester() }
    MoriviaDialog(onDismiss = onDismiss, width = 560.dp, dim = com.morivia.tv.design.DialogDim.Soft) {
        BasicText(stringResource(R.string.lists_manage), style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(18.dp))
        val found = lists
        if (found == null) {
            MoriviaSpinner(size = 28.dp)
        } else {
            LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(found, key = { _, l -> l.id }) { index, list ->
                    val hidden = listKey(service, list) in settings.hiddenServiceLists
                    ChoiceRow(
                        Choice(list.id, list.name, if (hidden) hiddenWord else shownWord),
                        chosen = false,
                        modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
                        onClick = { step = ListStep.Menu(list) },
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        if (trakt != null) {
            CapsuleButton(stringResource(R.string.lists_new), onClick = { step = ListStep.New })
            Spacer(Modifier.height(10.dp))
        }
        CapsuleButton(stringResource(R.string.save_done), onClick = onDismiss, primary = true)
    }

    when (val now = step) {
        null -> Unit
        is ListStep.Menu -> {
            val key = listKey(service, now.list)
            val mine = own.firstOrNull { it.id == now.list.id }
            val index = own.indexOfFirst { it.id == now.list.id }
            val choices = buildList {
                // The watchlist is always in the Library.
                if (now.list.id != WATCHLIST) {
                    val hidden = key in settings.hiddenServiceLists
                    add(Choice("toggle", stringResource(if (hidden) R.string.lists_show else R.string.lists_hide)))
                }
                if (mine != null) {
                    add(Choice("rename", stringResource(R.string.lists_rename)))
                    add(Choice("describe", stringResource(R.string.lists_describe)))
                    add(Choice("privacy", stringResource(R.string.lists_privacy)))
                    if (index > 0) add(Choice("up", stringResource(R.string.lists_up)))
                    if (index < own.size - 1) add(Choice("down", stringResource(R.string.lists_down)))
                    add(Choice("delete", stringResource(R.string.lists_delete)))
                }
                if (isEmpty()) add(Choice("close", stringResource(R.string.lists_watchlist_fixed)))
            }
            ChoiceDialog(
                now.list.name,
                choices,
                "",
                onPick = { picked ->
                    step = null
                    when (picked) {
                        "toggle" -> {
                            settings.setServiceListHidden(key, key !in settings.hiddenServiceLists)
                            onChanged()
                        }
                        "rename" -> step = mine?.let { ListStep.Rename(it) }
                        "describe" -> step = mine?.let { ListStep.Describe(it) }
                        "privacy" -> step = mine?.let { ListStep.Privacy(it) }
                        "delete" -> step = mine?.let { ListStep.Delete(it) }
                        "up", "down" -> {
                            val other = index + if (picked == "up") -1 else 1
                            val ids = own.map { it.id }.toMutableList()
                            ids[index] = ids[other].also { ids[other] = ids[index] }
                            change { trakt?.reorderLists(ids) }
                        }
                    }
                },
                onDismiss = { step = null },
            )
        }
        ListStep.New -> TextEntryDialog(
            title = stringResource(R.string.lists_new),
            hint = stringResource(R.string.lists_name),
            confirmLabel = stringResource(R.string.lists_create),
            busy = busy,
            error = null,
            words = true,
            onConfirm = { name -> change { trakt?.saveList(OwnList("", name, "", "private")) } },
            onDismiss = { step = null },
        )
        is ListStep.Rename -> TextEntryDialog(
            title = stringResource(R.string.lists_rename),
            hint = stringResource(R.string.lists_name),
            confirmLabel = stringResource(R.string.save_done),
            busy = busy,
            error = null,
            initial = now.list.name,
            words = true,
            onConfirm = { name -> change { trakt?.saveList(now.list.copy(name = name)) } },
            onDismiss = { step = null },
        )
        is ListStep.Describe -> TextEntryDialog(
            title = stringResource(R.string.lists_describe),
            hint = stringResource(R.string.lists_description),
            confirmLabel = stringResource(R.string.save_done),
            busy = busy,
            error = null,
            initial = now.list.description,
            allowBlank = true,
            words = true,
            onConfirm = { text -> change { trakt?.saveList(now.list.copy(description = text)) } },
            onDismiss = { step = null },
        )
        is ListStep.Privacy -> ChoiceDialog(
            stringResource(R.string.lists_privacy),
            listOf(
                Choice("private", stringResource(R.string.lists_private)),
                Choice("friends", stringResource(R.string.lists_friends)),
                Choice("public", stringResource(R.string.lists_public)),
            ),
            now.list.privacy,
            onPick = { picked -> change { trakt?.saveList(now.list.copy(privacy = picked)) } },
            onDismiss = { step = null },
        )
        is ListStep.Delete -> ChoiceDialog(
            stringResource(R.string.lists_delete_ask, now.list.name),
            listOf(
                Choice("no", stringResource(R.string.pin_cancel)),
                Choice("yes", stringResource(R.string.lists_delete)),
            ),
            "",
            onPick = { picked -> if (picked == "yes") change { trakt?.deleteList(now.list.id) } else step = null },
            onDismiss = { step = null },
        )
    }
}
