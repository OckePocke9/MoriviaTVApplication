package com.morivia.tv.main

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.CollectionFolder
import com.morivia.tv.data.MoriviaHttp
import com.morivia.tv.data.TitleCollection
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.MultiChoiceDialog
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.TextEntryDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** Which window of the collection editor is open. */
private enum class Ask {
    None, Name, Menu, Catalogs, Folders, FolderMenu, FolderCatalogs, NewFolder, RenameFolder, View, Backdrop, Rename,
    ImportFrom, ImportText, ImportFile, Confirm,
}

/** Settings → Content: the viewer's collections, each a row on Home built from chosen catalogs. */
@Composable
internal fun CollectionsSection() {
    val store = AppGraph.collections
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var ask by remember { mutableStateOf(Ask.None) }
    var openId by remember { mutableStateOf<String?>(null) }
    var folderId by remember { mutableStateOf<String?>(null) }
    // Where focus goes when a menu shows again.
    var menuAt by remember { mutableStateOf("catalogs") }
    var folderAt by remember { mutableStateOf<String?>(null) }
    // Deleting takes two presses.
    var confirmDelete by remember(ask) { mutableStateOf(false) }
    var removed by remember { mutableIntStateOf(0) }
    val newRow = remember { FocusRequester() }
    FocusAfterRemoval(removed, newRow)
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<List<TitleCollection>>(emptyList()) }
    var files by remember { mutableStateOf<List<Pair<Uri, String>>>(emptyList()) }
    val importFailed = stringResource(R.string.collections_import_failed)

    fun read(source: suspend () -> String) {
        busy = true
        error = null
        scope.launch {
            val result = runCatching { store.readJson(source()) }
            busy = false
            result.onSuccess { pending = it; ask = Ask.Confirm }
            result.onFailure {
                if (ask == Ask.ImportText) error = importFailed else {
                    ask = Ask.None
                    AppGraph.showNotice(R.string.collections_import_failed)
                }
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) read { readUri(context, uri) }
    }

    Spacer(Modifier.height(14.dp))
    BasicText(stringResource(R.string.collections_title), style = MoriviaText.RowTitle.copy(color = Color.White))
    BasicText(stringResource(R.string.collections_intro), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
    OwnDataToggle(com.morivia.tv.data.OwnData.COLLECTIONS, R.string.collections_own, R.string.collections_own_on, R.string.collections_own_off)
    store.collections.forEach { c ->
        SettingRow(
            title = c.title,
            subtitle = listOfNotNull(
                countLabel(R.string.collections_catalogs, c.catalogs.size).takeIf { c.catalogs.isNotEmpty() || c.folders.isEmpty() },
                countLabel(R.string.collections_folders, c.folders.size).takeIf { c.folders.isNotEmpty() },
            ).joinToString("  ·  "),
            onClick = { openId = c.id; menuAt = "catalogs"; ask = Ask.Menu },
        )
    }
    SettingRow(title = stringResource(R.string.collections_new), modifier = Modifier.focusRequester(newRow), onClick = { ask = Ask.Name })
    SettingRow(title = stringResource(R.string.collections_import), onClick = { error = null; ask = Ask.ImportFrom })
    if (store.collections.isNotEmpty()) {
        SettingRow(
            title = stringResource(R.string.collections_export),
            onClick = {
                val saved = saveToDownloads(context, "morivia-collections.json", store.exportJson())
                AppGraph.showNotice(if (saved) R.string.collections_exported else R.string.collections_export_failed)
            },
        )
    }

    val open = store.collections.firstOrNull { it.id == openId }
    val folder = open?.folders?.firstOrNull { it.id == folderId }

    fun changeFolder(changed: CollectionFolder) {
        open?.let { c -> store.update(c.copy(folders = c.folders.map { if (it.id == changed.id) changed else it })) }
    }

    @Composable
    fun catalogChoices(): List<Choice> = AppGraph.collectionCatalogs().map { (addon, catalog) ->
        Choice(AppGraph.catalogKey(addon, catalog), catalog.name + "  ·  " + typeLabel(catalog.type), addon.name)
    }

    val confirmWord = stringResource(R.string.addons_remove_confirm)
    val on = stringResource(R.string.more_on)
    val off = stringResource(R.string.plugins_off)
    val viewNames = mapOf(
        TitleCollection.VIEW_GRID to stringResource(R.string.collections_view_grid),
        TitleCollection.VIEW_ROWS to stringResource(R.string.collections_view_rows),
        TitleCollection.VIEW_TABS to stringResource(R.string.collections_view_tabs),
    )

    // Each window is its own, so focus starts afresh when one replaces another.
    key(ask) {
        when {
            ask == Ask.Name -> NameDialog(stringResource(R.string.collections_new), "", onDismiss = { ask = Ask.None }) { name ->
                openId = store.add(name).id
                menuAt = "catalogs"
                ask = Ask.Menu
            }
            ask == Ask.Menu && open != null -> {
                val choices = buildList {
                    add(Choice("catalogs", stringResource(R.string.collections_catalogs), countLabel(R.string.collections_catalogs, open.catalogs.size)))
                    add(Choice("folders", stringResource(R.string.collections_folders), countLabel(R.string.collections_folders, open.folders.size)))
                    add(Choice("view", stringResource(R.string.collections_view), viewNames[open.view]))
                    if (open.view == TitleCollection.VIEW_TABS) add(Choice("combine", stringResource(R.string.collections_combine), if (open.combine) on else off))
                    add(Choice("backdrop", stringResource(R.string.collections_backdrop), open.backdrop ?: off))
                    add(Choice("glow", stringResource(R.string.collections_glow), if (open.glow) on else off))
                    add(Choice("pin", stringResource(if (open.pinned) R.string.collections_below else R.string.collections_above)))
                    add(Choice("rename", stringResource(R.string.collections_rename)))
                    add(Choice("delete", if (confirmDelete) confirmWord else stringResource(R.string.collections_delete)))
                }
                ChoiceDialog(
                    open.title,
                    choices,
                    menuAt,
                    mark = false,
                    // Switches change in place, and the first press on Delete only asks: the menu stays open for them.
                    stays = if (confirmDelete) IN_PLACE else IN_PLACE + "delete",
                    onPick = { picked ->
                        menuAt = picked
                        when (picked) {
                            "catalogs" -> ask = Ask.Catalogs
                            "folders" -> { folderAt = null; ask = Ask.Folders }
                            "view" -> ask = Ask.View
                            "combine" -> store.update(open.copy(combine = !open.combine))
                            "backdrop" -> ask = Ask.Backdrop
                            "glow" -> store.update(open.copy(glow = !open.glow))
                            "pin" -> store.update(open.copy(pinned = !open.pinned))
                            "rename" -> ask = Ask.Rename
                            "delete" -> if (confirmDelete) {
                                store.remove(open.id)
                                ask = Ask.None
                                removed++
                            } else {
                                confirmDelete = true
                            }
                        }
                    },
                    onDismiss = { ask = Ask.None },
                )
            }
            ask == Ask.Catalogs && open != null -> MultiChoiceDialog(
                stringResource(R.string.collections_catalogs),
                catalogChoices(),
                open.catalogs.toSet(),
                onToggle = { k -> store.update(open.copy(catalogs = if (k in open.catalogs) open.catalogs - k else open.catalogs + k)) },
                onDismiss = { ask = Ask.Menu },
            )
            ask == Ask.Folders && open != null -> ChoiceDialog(
                stringResource(R.string.collections_folders),
                open.folders.map { Choice(it.id, it.title, countLabel(R.string.collections_catalogs, it.catalogs.size)) } +
                    Choice("\u0000new", stringResource(R.string.collections_new_folder)),
                folderAt,
                mark = false,
                onPick = { picked ->
                    if (picked == "\u0000new") {
                        ask = Ask.NewFolder
                    } else {
                        folderId = picked
                        folderAt = picked
                        ask = Ask.FolderMenu
                    }
                },
                onDismiss = { ask = Ask.Menu },
            )
            ask == Ask.NewFolder && open != null -> NameDialog(stringResource(R.string.collections_new_folder), "", onDismiss = { ask = Ask.Folders }) { name ->
                val made = CollectionFolder(UUID.randomUUID().toString(), name)
                store.update(open.copy(folders = open.folders + made))
                folderId = made.id
                folderAt = made.id
                ask = Ask.FolderCatalogs
            }
            ask == Ask.FolderMenu && folder != null -> ChoiceDialog(
                folder.title,
                listOf(
                    Choice("catalogs", stringResource(R.string.collections_catalogs), countLabel(R.string.collections_catalogs, folder.catalogs.size)),
                    Choice("rename", stringResource(R.string.collections_rename)),
                    Choice("delete", if (confirmDelete) confirmWord else stringResource(R.string.collections_folder_delete)),
                ),
                "catalogs",
                mark = false,
                // The first press on Delete only asks, so the menu stays open for it.
                stays = if (confirmDelete) emptySet() else setOf("delete"),
                onPick = { picked ->
                    when (picked) {
                        "catalogs" -> ask = Ask.FolderCatalogs
                        "rename" -> ask = Ask.RenameFolder
                        else -> if (confirmDelete) {
                            open?.let { c -> store.update(c.copy(folders = c.folders.filterNot { it.id == folder.id })) }
                            folderAt = null
                            ask = Ask.Folders
                        } else {
                            confirmDelete = true
                        }
                    }
                },
                onDismiss = { ask = Ask.Folders },
            )
            ask == Ask.FolderCatalogs && folder != null -> MultiChoiceDialog(
                folder.title,
                catalogChoices(),
                folder.catalogs.toSet(),
                onToggle = { k -> changeFolder(folder.copy(catalogs = if (k in folder.catalogs) folder.catalogs - k else folder.catalogs + k)) },
                onDismiss = { ask = Ask.FolderMenu },
            )
            ask == Ask.RenameFolder && folder != null -> NameDialog(stringResource(R.string.collections_rename), folder.title, onDismiss = { ask = Ask.FolderMenu }) { name ->
                changeFolder(folder.copy(title = name))
                ask = Ask.FolderMenu
            }
            ask == Ask.View && open != null -> ChoiceDialog(
                stringResource(R.string.collections_view),
                TitleCollection.VIEWS.map { Choice(it, viewNames.getValue(it)) },
                open.view,
                onPick = { store.update(open.copy(view = it)); ask = Ask.Menu },
                onDismiss = { ask = Ask.Menu },
            )
            ask == Ask.Backdrop && open != null -> if (open.backdrop != null) {
                ChoiceDialog(
                    stringResource(R.string.collections_backdrop),
                    listOf(Choice("remove", stringResource(R.string.collections_backdrop_remove), open.backdrop)),
                    "remove",
                    mark = false,
                    onPick = { store.update(open.copy(backdrop = null)); ask = Ask.Menu },
                    onDismiss = { ask = Ask.Menu },
                )
            } else {
                TextEntryDialog(
                    title = stringResource(R.string.collections_backdrop),
                    message = stringResource(R.string.collections_backdrop_hint),
                    hint = "https://…",
                    confirmLabel = stringResource(R.string.playback_save),
                    busy = false,
                    error = null,
                    onConfirm = { url ->
                        if (url.startsWith("http")) store.update(open.copy(backdrop = url))
                        ask = Ask.Menu
                    },
                    onDismiss = { ask = Ask.Menu },
                )
            }
            ask == Ask.Rename && open != null -> NameDialog(stringResource(R.string.collections_rename), open.title, onDismiss = { ask = Ask.Menu }) { name ->
                store.update(open.copy(title = name))
                ask = Ask.Menu
            }
            ask == Ask.ImportFrom -> ChoiceDialog(
                stringResource(R.string.collections_import),
                listOf(
                    Choice("text", stringResource(R.string.collections_import_text)),
                    Choice("file", stringResource(R.string.collections_import_file)),
                ),
                "text",
                mark = false,
                onPick = { picked ->
                    if (picked == "text") {
                        ask = Ask.ImportText
                    } else if (hasFilePicker(context) &&
                        runCatching { picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }.isSuccess
                    ) {
                        ask = Ask.None
                    } else {
                        // Many TVs have no file picker: list the JSON files in Downloads that Morivia may read.
                        scope.launch {
                            files = jsonDownloads(context)
                            if (files.isEmpty()) {
                                ask = Ask.None
                                AppGraph.showNotice(R.string.collections_no_files)
                            } else {
                                ask = Ask.ImportFile
                            }
                        }
                    }
                },
                onDismiss = { ask = Ask.None },
            )
            ask == Ask.ImportText -> TextEntryDialog(
                title = stringResource(R.string.collections_import),
                message = stringResource(R.string.collections_import_message),
                hint = "https://…",
                confirmLabel = stringResource(R.string.collections_import),
                busy = busy,
                error = error,
                onConfirm = { text -> read { if (text.startsWith("http")) MoriviaHttp.getText(text) else text } },
                onDismiss = { ask = Ask.None },
            )
            ask == Ask.ImportFile -> ChoiceDialog(
                stringResource(R.string.collections_import_file),
                files.map { Choice(it.first.toString(), it.second) },
                files.firstOrNull()?.first?.toString(),
                mark = false,
                onPick = { picked -> read { readUri(context, picked.toUri()) } },
                onDismiss = { ask = Ask.None },
            )
            ask == Ask.Confirm -> ChoiceDialog(
                countLabel(R.string.collections_title, pending.size),
                listOf(
                    Choice("yes", stringResource(R.string.collections_import), pending.joinToString(", ") { it.title }),
                    Choice("no", stringResource(R.string.editor_cancel)),
                ),
                "yes",
                mark = false,
                onPick = { picked ->
                    if (picked == "yes") store.addAll(pending)
                    ask = Ask.None
                },
                onDismiss = { ask = Ask.None },
            )
        }
    }
}

/** "Catalogs: 3": reads right for every number in every language. */
@Composable
internal fun countLabel(name: Int, count: Int): String = stringResource(R.string.count_label, stringResource(name), count)

/** Many TVs only have a placeholder that says no app can open files. */
private fun hasFilePicker(context: Context): Boolean {
    val found = Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").resolveActivity(context.packageManager) ?: return false
    return !found.packageName.contains("stubs")
}

@Composable
private fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onName: (String) -> Unit) {
    TextEntryDialog(
        title = title,
        hint = stringResource(R.string.collections_name_hint),
        confirmLabel = stringResource(R.string.playback_save),
        busy = false,
        error = null,
        initial = initial,
        words = true,
        onConfirm = onName,
        onDismiss = onDismiss,
    )
}

private suspend fun readUri(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } ?: error("no file")
}

/** JSON files in Downloads that the app can see (its own exports without a storage permission). */
private suspend fun jsonDownloads(context: Context): List<Pair<Uri, String>> = withContext(Dispatchers.IO) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext emptyList()
    runCatching {
        val found = mutableListOf<Pair<Uri, String>>()
        context.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME),
            "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?",
            arrayOf("%.json"),
            "${MediaStore.Downloads.DATE_ADDED} DESC",
        )?.use { cursor ->
            while (cursor.moveToNext() && found.size < 40) {
                found += ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cursor.getLong(0)) to cursor.getString(1)
            }
        }
        found
    }.getOrDefault(emptyList())
}

/** Writes a text file to the Downloads folder (Android 10 and later). */
internal fun saveToDownloads(context: Context, name: String, text: String, type: String = "application/json"): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    return runCatching {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, type)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
        context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } ?: return false
        true
    }.getOrDefault(false)
}

/** A collection's menu choices that change it in place, so the menu stays open with their new state. */
private val IN_PLACE = setOf("combine", "glow", "pin")
