package com.morivia.tv.data

/**
 * Bringing the titles on the connected services' lists into the profile's own Library (389). Only adds, never
 * removes. A title is brought in once: when the viewer takes it out of the Library later it stays out, as it is
 * kept in the profile's brought-in keys. Pure rules here; the store and the services do the rest.
 */
object LibraryImport {
    /** A Library title's key, as the account knows it: "type:id". */
    fun key(title: MetaPreview) = "${title.type}:${title.id}"

    /** The most titles the account keeps in one profile's Library. */
    const val LIMIT = 5_000

    /** What comes in, and what was left out for want of room (key → the service it came from). */
    data class Fit(val added: List<SavedTitle>, val leftOut: Map<String, String>, val addedBy: Map<String, Int> = emptyMap())

    /**
     * Services in the order given, each whole: only what the Library never had, at most [room] titles. Within each
     * service its newest first; what does not fit is left out. A title on two services counts for the first.
     */
    fun fit(reads: List<Pair<String, ServiceLibrary>>, inLibrary: Set<String>, broughtIn: Set<String>, libraryTimes: Collection<Long>, room: Int): Fit {
        val added = ArrayList<SavedTitle>()
        val leftOut = LinkedHashMap<String, String>()
        val seen = HashSet(inLibrary)
        var left = room.coerceAtLeast(0)
        val times = ArrayList(libraryTimes)
        val addedBy = LinkedHashMap<String, Int>()
        reads.forEach { (service, read) ->
            val plan = plan(listOf(read), seen, broughtIn, times).sortedByDescending { it.addedAt }
            plan.forEach { t ->
                val k = key(t.title)
                seen += k
                if (left > 0) { added += t; times += t.addedAt; left--; addedBy[service] = (addedBy[service] ?: 0) + 1 } else leftOut[k] = service
            }
        }
        return Fit(added, leftOut, addedBy)
    }

    /** Used for undated titles when nothing in the Library has a time: 1 January 2000. */
    private const val OLDEST = 946_684_800_000L

    /**
     * What to add from one or more whole service reads: each "type:id" once, nothing the Library has or had brought
     * in before. A title listed on several services takes its earliest time. Titles with no time go after every
     * dated one (in the order they came), so nothing old looks just added.
     */
    fun plan(reads: List<ServiceLibrary>, inLibrary: Set<String>, broughtIn: Set<String>, libraryTimes: Collection<Long>): List<SavedTitle> {
        val first = LinkedHashMap<String, ServiceTitle>()
        reads.forEach { read ->
            read.titles.forEach { t ->
                val k = key(t.title)
                if (k in inLibrary || k in broughtIn) return@forEach
                val had = first[k]
                if (had == null) first[k] = t
                else if (t.listedAt != null && (had.listedAt == null || t.listedAt < had.listedAt)) first[k] = had.copy(listedAt = t.listedAt)
            }
        }
        if (first.isEmpty()) return emptyList()
        val dated = first.values.mapNotNull { it.listedAt } + libraryTimes.filter { it > 0 }
        val base = dated.minOrNull() ?: OLDEST
        var undated = 0
        return first.values.map { t -> SavedTitle(t.title, t.listedAt ?: (base - 1 - undated++)) }
    }
}
