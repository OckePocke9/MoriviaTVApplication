package com.morivia.tv.data

/**
 * The DC collection is gone from the app. One that an earlier version put among a viewer's collections is taken
 * away again, once, so Home no longer shows it.
 */
object DcTitles {
    private const val COLLECTION_ID = "morivia-dc"
    private const val SOURCE_ID = "morivia.dc"

    fun removeFrom(store: CollectionStore) {
        if (store.collections.any { it.id == COLLECTION_ID }) store.remove(COLLECTION_ID)
        // A collection of the viewer's own that also used the DC lists keeps its other catalogs.
        store.collections.filter { c -> c.catalogs.any { it.startsWith("$SOURCE_ID/") } || c.folders.any { f -> f.catalogs.any { it.startsWith("$SOURCE_ID/") } } }
            .forEach { c ->
                store.update(
                    c.copy(
                        catalogs = c.catalogs.filterNot { it.startsWith("$SOURCE_ID/") },
                        folders = c.folders.map { f -> f.copy(catalogs = f.catalogs.filterNot { it.startsWith("$SOURCE_ID/") }) },
                    ),
                )
            }
    }
}
