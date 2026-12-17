package com.morivia.tv.data

import android.content.Context
import androidx.core.content.edit
import com.morivia.tv.R
import org.json.JSONArray

/**
 * Every DC film and series: titles made by DC's companies or based on DC's comics, and those DC's characters
 * appear in (animated films, Elseworlds, Vertigo and guest appearances too), newest first. The list ships with the
 * app (assets/dc_titles.json, built from Wikidata and checked against Cinemeta); a title opens like any other.
 */
object DcTitles {
    const val SOURCE_ID = "morivia.dc"
    const val COLLECTION_ID = "morivia-dc"
    private const val LIST = "dc"

    @Volatile private var loaded: List<MetaPreview>? = null

    /** The two lists, shown only to collections: films and series. */
    fun source(context: Context): Addon {
        val texts = AppLanguage.texts(context)
        return Addon(
            manifestUrl = "$SOURCE_ID/manifest.json", id = SOURCE_ID, version = "1", name = "DC", description = "",
            logo = null, types = listOf("movie", "series"), idPrefixes = null, resources = emptyList(),
            catalogs = listOf(
                AddonCatalog("movie", LIST, texts.getString(R.string.tab_movies), emptyList()),
                AddonCatalog("series", LIST, texts.getString(R.string.tab_series), emptyList()),
            ),
            rawManifest = "",
        )
    }

    /** The catalog keys of both lists, as collections name catalogs. */
    private val keys = listOf("$SOURCE_ID/movie/$LIST", "$SOURCE_ID/series/$LIST")

    fun titles(context: Context, type: String): List<MetaPreview> = all(context).filter { it.type == type }

    private fun all(context: Context): List<MetaPreview> = loaded ?: synchronized(this) {
        loaded ?: read(context).also { loaded = it }
    }

    private fun read(context: Context): List<MetaPreview> {
        val text = context.assets.open("dc_titles.json").bufferedReader().use { it.readText() }
        val array = JSONArray(text)
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        // Out already, newest first; then what is still to come, soonest first; then titles without a date.
        val order = compareBy<MetaPreview>({ m -> m.released.let { if (it == null) 2 else if (it > today) 1 else 0 } })
            .thenComparator { a, b ->
                val x = a.released.orEmpty()
                val y = b.released.orEmpty()
                if (x > today || y > today) x.compareTo(y) else y.compareTo(x)
            }
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").takeIf { it.startsWith("tt") } ?: return@mapNotNull null
            val date = o.optString("date").takeIf { it.length == 10 }
            MetaPreview(
                id = id,
                type = if (o.optString("type") == "series") "series" else "movie",
                name = o.optString("name").ifBlank { return@mapNotNull null },
                poster = "https://images.metahub.space/poster/small/$id/img",
                background = "https://images.metahub.space/background/medium/$id/img",
                releaseInfo = date?.take(4),
                released = date,
            )
        }.sortedWith(order)
    }

    /**
     * Puts the DC collection among the viewer's collections once: it opens with a choice between films and
     * series, below the add-on rows on Home. Removed or changed afterwards, it stays as the viewer left it.
     */
    fun addOnce(context: Context, store: CollectionStore, profileId: String) {
        val marks = context.getSharedPreferences("morivia_dc_$profileId", Context.MODE_PRIVATE)
        if (marks.getBoolean("added", false)) return
        if (store.collections.none { it.id == COLLECTION_ID }) {
            store.addAll(
                listOf(
                    TitleCollection(
                        id = COLLECTION_ID, title = "DC", catalogs = keys, pinned = false,
                        view = TitleCollection.VIEW_TABS, combine = false,
                    ),
                ),
            )
        }
        marks.edit { putBoolean("added", true) }
    }
}
