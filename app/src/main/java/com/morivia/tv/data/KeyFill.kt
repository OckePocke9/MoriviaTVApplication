package com.morivia.tv.data

/**
 * Copy API keys fills in only what a profile is missing (391): a key the target profile has stays as it is, and
 * the other profile's key goes in only where the target has none.
 */
object KeyFill {
    /** What to write into the target's file, and how many keys were filled in. */
    data class Fill(val put: Map<String, Any?>, val filled: Int)

    /**
     * [unitOf] names the key an entry belongs to (a debrid service's token and name together, say), or null for an
     * entry that only goes with filled keys, such as a setting of the same file. [present] tells whether a map holds
     * a key. A key [skip] names (a debrid code sign-in) is never copied.
     */
    fun fill(
        source: Map<String, *>,
        target: Map<String, *>,
        unitOf: (String) -> String?,
        present: (Map<String, *>, String) -> Boolean,
        skip: (Map<String, *>, String) -> Boolean = { _, _ -> false },
    ): Fill {
        val put = LinkedHashMap<String, Any?>()
        var filled = 0
        source.keys.mapNotNull(unitOf).distinct().forEach { unit ->
            if (!present(source, unit) || present(target, unit) || skip(source, unit)) return@forEach
            // The target had none of this key: the whole of it comes, but never over an entry the target has (an
            // empty one is none).
            source.forEach { (key, value) -> if (unitOf(key) == unit && (key !in target || (target[key] as? String)?.isBlank() == true)) put[key] = value }
            filled++
        }
        if (filled > 0) source.forEach { (key, value) -> if (unitOf(key) == null && key !in target) put[key] = value }
        return Fill(put, filled)
    }

    private fun text(map: Map<String, *>, key: String) = (map[key] as? String)?.isNotBlank() == true

    /** A debrid service's entries start with its name; its token is the key. A code sign-in has a refresh. */
    fun debrid(source: Map<String, *>, target: Map<String, *>): Fill = fill(
        source, target,
        unitOf = { key -> DebridService.entries.firstOrNull { key.startsWith(it.key + "_") }?.key },
        present = { map, unit -> text(map, unit + "_token") },
        skip = { map, unit -> map[unit + "_refresh"] != null || map[unit + "_client"] != null },
    )

    /**
     * Whether a copy gives the target the first profile's debrid sign-in, as before 391: only when the keys the
     * source uses are the first profile's and hold a code sign-in (which is never copied), and the target has no
     * debrid of its own at all, neither a pasted key nor a sign-in.
     */
    fun takesFirstDebrid(sourceIsFirst: Boolean, sourceHasCodeSignIn: Boolean, target: Map<String, *>): Boolean =
        sourceIsFirst && sourceHasCodeSignIn && DebridService.entries.none { service ->
            text(target, service.key + "_token") || target[service.key + "_refresh"] != null || target[service.key + "_client"] != null
        }

    /** TMDB: the key, and the file's settings only with it. */
    fun tmdb(source: Map<String, *>, target: Map<String, *>): Fill = fill(
        source, target,
        unitOf = { key -> if (key == "key") "key" else null },
        present = { map, unit -> text(map, unit) },
    )

    /** Keys kept in the settings file, each one on its own; nothing else of that file. */
    fun single(source: Map<String, *>, target: Map<String, *>, keys: Set<String>): Fill = fill(
        source.filterKeys { it in keys }, target,
        unitOf = { key -> key },
        present = { map, unit -> text(map, unit) },
    )

    /** MDBList: the key with its user, nothing else of that file. */
    fun mdblist(source: Map<String, *>, target: Map<String, *>): Fill = fill(
        source.filterKeys { it == "key" || it == "user" }, target,
        unitOf = { "key" },
        present = { map, unit -> text(map, unit) },
    )
}
