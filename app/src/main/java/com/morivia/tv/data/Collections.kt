package com.morivia.tv.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A folder inside a collection, with its own catalogs. */
data class CollectionFolder(
    val id: String,
    val title: String,
    /** Catalog keys: add-on id, type and catalog id. */
    val catalogs: List<String> = emptyList(),
)

/** The viewer's own row: titles from several catalogs together, or a row of folders. */
data class TitleCollection(
    val id: String,
    val title: String,
    /** Catalog keys: add-on id, type and catalog id. */
    val catalogs: List<String>,
    /** Shown above the add-on rows instead of below them. */
    val pinned: Boolean = true,
    val folders: List<CollectionFolder> = emptyList(),
    /** How the collection or one of its folders opens: [VIEW_GRID], [VIEW_ROWS] or [VIEW_TABS]. */
    val view: String = VIEW_GRID,
    /** Tabs view: a first tab with every catalog together. */
    val combine: Boolean = true,
    /** Picture behind the collection's page and on its folder cards. */
    val backdrop: String? = null,
    /** A glow in the theme colour around the focused folder. */
    val glow: Boolean = false,
) {
    val allCatalogs: List<String> get() = (catalogs + folders.flatMap { it.catalogs }).distinct()

    companion object {
        const val VIEW_GRID = "grid"
        const val VIEW_ROWS = "rows"
        const val VIEW_TABS = "tabs"
        val VIEWS = listOf(VIEW_GRID, VIEW_ROWS, VIEW_TABS)
    }
}

/** One profile's collections, with JSON import and export. */
class CollectionStore(private val context: Context) {
    private var profileId: String? = null

    var collections by mutableStateOf<List<TitleCollection>>(emptyList())
        private set

    /** Changes whenever Home has to be rebuilt for the collections. */
    val signature: String get() = collections.joinToString(";") { it.toString() }

    private fun prefs(id: String) = context.getSharedPreferences("morivia_collections_$id", Context.MODE_PRIVATE)

    fun loadFor(id: String) {
        profileId = id
        collections = runCatching { parse(prefs(id).getString(KEY, null) ?: "[]") }.getOrDefault(emptyList())
    }

    fun deleteFor(id: String) {
        prefs(id).edit { clear() }
        if (id == profileId) collections = emptyList()
    }

    fun add(title: String): TitleCollection {
        val made = TitleCollection(UUID.randomUUID().toString(), title, emptyList())
        change(collections + made)
        return made
    }

    fun update(changed: TitleCollection) = change(collections.map { if (it.id == changed.id) changed else it })

    fun remove(id: String) = change(collections.filterNot { it.id == id })

    /** Keeps only the collections named in [ids], in that order. */
    fun arrange(ids: List<String>) = change(ids.mapNotNull { id -> collections.firstOrNull { it.id == id } })

    /** What a JSON text holds, without adding it. Throws when there is nothing usable in it. */
    fun readJson(text: String): List<TitleCollection> = parse(text).ifEmpty { error("nothing to import") }

    /** Adds the collections; one with a known id replaces it. */
    fun addAll(read: List<TitleCollection>) = change(collections.filterNot { old -> read.any { it.id == old.id } } + read)

    /** Adds the collections in a JSON text; one with a known id replaces it. Returns how many were read. */
    fun importJson(text: String): Int {
        val read = readJson(text)
        addAll(read)
        return read.size
    }

    fun exportJson(): String {
        val array = JSONArray()
        collections.forEach { c ->
            val folders = JSONArray()
            c.folders.forEach { folders.put(JSONObject().put("id", it.id).put("title", it.title).put("catalogs", JSONArray(it.catalogs))) }
            array.put(
                JSONObject().put("id", c.id).put("title", c.title).put("pinned", c.pinned).put("catalogs", JSONArray(c.catalogs))
                    .put("folders", folders).put("view", c.view).put("combine", c.combine).put("backdrop", c.backdrop.orEmpty()).put("glow", c.glow),
            )
        }
        return array.toString(2)
    }

    private fun change(next: List<TitleCollection>) {
        collections = next
        profileId?.let { prefs(it).edit { putString(KEY, exportJson()) } }
    }

    private fun parse(text: String): List<TitleCollection> {
        val array = JSONArray(text.trim())
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val title = o.optString("title").ifBlank { return@mapNotNull null }
            val folders = o.optJSONArray("folders") ?: JSONArray()
            TitleCollection(
                id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                title = title,
                catalogs = strings(o.optJSONArray("catalogs")),
                pinned = o.optBoolean("pinned", true),
                folders = (0 until folders.length()).mapNotNull { f ->
                    val folder = folders.optJSONObject(f) ?: return@mapNotNull null
                    val name = folder.optString("title").ifBlank { return@mapNotNull null }
                    CollectionFolder(folder.optString("id").ifBlank { UUID.randomUUID().toString() }, name, strings(folder.optJSONArray("catalogs")))
                }.distinctBy { it.id },
                view = o.optString("view").takeIf { it in TitleCollection.VIEWS } ?: TitleCollection.VIEW_GRID,
                combine = o.optBoolean("combine", true),
                backdrop = o.optString("backdrop").takeIf { it.startsWith("http") },
                glow = o.optBoolean("glow", false),
            )
        }.distinctBy { it.id }
    }

    private fun strings(array: JSONArray?): List<String> =
        if (array == null) emptyList() else (0 until array.length()).map { array.optString(it) }.filter { it.isNotBlank() }

    private companion object {
        const val KEY = "collections"
    }
}
