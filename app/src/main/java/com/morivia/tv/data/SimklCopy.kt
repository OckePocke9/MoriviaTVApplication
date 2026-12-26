package com.morivia.tv.data

import org.json.JSONObject

/** One title of the viewer's Simkl library as the TV keeps it (396): what the app shows and counts, nothing more. */
internal data class SimklRow(
    /** Simkl's own word for the sort of title: movies, shows or anime. */
    val kind: String,
    /** Simkl's own id; 0 when it is not known. */
    val id: Long,
    val imdb: String = "",
    val mal: String = "",
    val kitsu: String = "",
    val tvdb: String = "",
    val title: String = "",
    val year: Int = 0,
    val poster: String = "",
    val status: String = "",
    /** When it was put on the list and last watched, in milliseconds; 0 when Simkl gives no time. */
    val addedAt: Long = 0,
    val watchedAt: Long = 0,
    /** Minutes; 0 when Simkl gives none. */
    val runtime: Int = 0,
    /** The episodes watched, as [SimklEpisodes] writes them. */
    val episodes: String = "",
    /** Put here by this TV and not yet seen in an answer from Simkl. */
    val own: Boolean = false,
) {
    /** The id an anime goes by where the viewer chose [prefix]; null when it has none the app can use. */
    fun shownId(prefix: String): String? {
        if (kind == SimklCopy.ANIME) {
            val other = when (prefix) {
                "mal" -> mal
                "kitsu" -> kitsu
                "tvdb" -> tvdb
                else -> ""
            }
            if (other.isNotBlank() && other != "null") return "$prefix:$other"
        }
        return imdb.takeIf { it.startsWith("tt") }
    }

    /** As the app's own cards show it, with the id the viewer chose for anime; null when the app cannot use the title. */
    fun preview(animePrefix: String): MetaPreview? {
        val shown = shownId(animePrefix) ?: return null
        val card = trackedTitle(shown, kind == SimklCopy.MOVIES, title, year)
        return if (imdb.startsWith("tt")) card.copy(poster = posterFor(imdb)) else card.copy(poster = poster.takeIf { it.isNotBlank() }?.let { "https://simkl.in/posters/${it}_m.webp" })
    }

    /** Whether the app knows this title as [shown], whichever id the viewer chose for anime. */
    fun goesBy(shown: String): Boolean = shown.isNotBlank() &&
        (imdb == shown || (kind == SimklCopy.ANIME && shown in listOf("mal:$mal", "kitsu:$kitsu", "tvdb:$tvdb") && !shown.endsWith(":")))

    companion object {
        /** One title as Simkl sends it under [kind]; null when there is no title in it. */
        fun of(kind: String, row: JSONObject): SimklRow? {
            val item = row.optJSONObject("movie") ?: row.optJSONObject("show") ?: return null
            val ids = item.optJSONObject("ids")
            val seasons = LinkedHashMap<Int, MutableList<Int>>()
            row.optJSONArray("seasons").objectList().forEach { season ->
                val numbers = season.optJSONArray("episodes").objectList().mapNotNull { e -> (e.opt("number") as? Number)?.toInt() }
                seasons.getOrPut((season.opt("number") as? Number)?.toInt() ?: 1) { ArrayList() } += numbers
            }
            return SimklRow(
                kind = kind,
                id = idOf(ids),
                imdb = word(ids, "imdb"),
                mal = word(ids, "mal"),
                kitsu = word(ids, "kitsu"),
                tvdb = word(ids, "tvdb"),
                title = word(item, "title"),
                year = item.optInt("year"),
                poster = word(item, "poster"),
                status = SimklCopy.status(word(row, "status")),
                addedAt = time(row, "added_to_watchlist_at"),
                watchedAt = time(row, "last_watched_at"),
                runtime = item.optInt("runtime").takeIf { it > 0 } ?: row.optInt("runtime").coerceAtLeast(0),
                episodes = SimklEpisodes.write(seasons),
            )
        }

        /** Simkl's own id under either of the names it uses; 0 when there is none. */
        fun idOf(ids: JSONObject?): Long = ids?.let { o -> o.optLong("simkl").takeIf { it > 0 } ?: o.optLong("simkl_id") } ?: 0L

        private fun word(o: JSONObject?, key: String): String =
            if (o == null || !o.has(key) || o.isNull(key)) "" else o.optString(key).takeIf { it != "null" }.orEmpty()

        private fun time(o: JSONObject, key: String): Long = word(o, key).takeIf { it.isNotBlank() }?.let(::isoMillis) ?: 0L
    }
}

/** Watched episodes in short: "1:1-10,12;2:1-3" is season 1, episodes 1 to 10 and 12, and season 2, episodes 1 to 3. */
internal object SimklEpisodes {
    fun write(seasons: Map<Int, Collection<Int>>): String = seasons.entries.filter { it.value.any { n -> n >= 0 } }.joinToString(";") { (season, numbers) ->
        val parts = ArrayList<String>()
        var from: Int? = null
        var to = 0
        fun close() { from?.let { parts += if (it == to) "$it" else "$it-$to" } }
        for (n in numbers.filter { it >= 0 }.toSortedSet()) {
            if (from != null && n == to + 1) { to = n; continue }
            close()
            from = n
            to = n
        }
        close()
        "$season:${parts.joinToString(",")}"
    }

    /** Each episode as "season:number". */
    inline fun each(text: String, take: (String) -> Unit) {
        if (text.isEmpty()) return
        for (season in text.split(';')) {
            val number = season.substringBefore(':')
            for (part in season.substringAfter(':').split(',')) {
                val from = part.substringBefore('-').toInt()
                val to = part.substringAfter('-').toInt()
                for (n in from..to) take("$number:$n")
            }
        }
    }
}

/**
 * The profile's Simkl library as last read (396), with the [times] Simkl gave just before that read. Every reader in the
 * app answers from it, so Simkl is asked for its lists once and then only for what changed ([SimklLook]). Never changed
 * in place: a change gives a new copy.
 */
internal class SimklCopy private constructor(val rows: List<SimklRow>, val times: SimklTimes) {
    /** The titles on one of Simkl's five lists, films first, then series, then anime, as they were asked for before. */
    fun onList(status: String): List<SimklRow> = rows.filter { it.status == status }

    /** One of the five lists as the app's cards; two seasons of an anime under one id are one card. */
    fun cards(status: String, animePrefix: String): List<MetaPreview> = onList(status).mapNotNull { it.preview(animePrefix) }.distinctBy { it.id }

    /** Every title on the five lists for the Library, each with when it was put on its list or else last watched. */
    fun library(animePrefix: String, requests: Int): ServiceLibrary {
        val titles = rows.mapNotNull { row ->
            row.preview(animePrefix)?.let { ServiceTitle(it, row.addedAt.takeIf { at -> at > 0 } ?: row.watchedAt.takeIf { at -> at > 0 }) }
        }
        return ServiceLibrary(titles, skipped = rows.size - titles.size, requests = requests)
    }

    /** Every film and episode marked watched: "tt…" and "tt…:season:episode". */
    fun watched(): Set<String> {
        val out = HashSet<String>()
        eachWatched { key, _ -> out += key }
        return out
    }

    /** [watched] with the running time Simkl gives for the film or the series, where it gives one. */
    fun minutes(): Map<String, Int?> {
        val out = HashMap<String, Int?>()
        eachWatched { key, row -> out[key] = row.runtime.takeIf { it > 0 } }
        return out
    }

    private inline fun eachWatched(take: (String, SimklRow) -> Unit) {
        for (row in rows) {
            if (!row.imdb.startsWith("tt")) continue
            if (row.kind == MOVIES) {
                if (row.status == COMPLETED) take(row.imdb, row)
            } else {
                SimklEpisodes.each(row.episodes) { take("${row.imdb}:$it", row) }
            }
        }
    }

    /**
     * With what Simkl says has changed: a title already here is replaced where it stands, a new one comes first. What
     * this TV put here by itself is in such an answer too, so its own stand-in goes.
     */
    fun with(changed: List<SimklRow>): SimklCopy {
        if (changed.isEmpty() && rows.none { it.own }) return this
        val byId = LinkedHashMap<Long, SimklRow>()
        changed.forEach { if (it.id > 0) byId[it.id] = it }
        val without = changed.filter { it.id <= 0 }
        val kept = rows.mapNotNull { row ->
            when {
                row.own -> null
                row.id > 0 -> byId.remove(row.id) ?: row
                // A title without Simkl's id, which Simkl always gives: the same IMDb id is the same title.
                else -> row.takeIf { r -> changed.none { it.imdb == r.imdb } }
            }
        }
        return of(byId.values + without + kept, times)
    }

    /** The same titles, as they stood at [newer]. */
    fun asOf(newer: SimklTimes): SimklCopy = SimklCopy(rows, newer)

    /** Only the titles Simkl still has, by its own ids. */
    fun only(ids: Set<Long>): SimklCopy {
        val left = rows.filter { it.id <= 0 || it.id in ids }
        return if (left.size == rows.size) this else SimklCopy(left, times)
    }

    /**
     * With [title] on the list [placed] says, as Simkl has just confirmed. The seasons of an anime are titles of their own
     * at Simkl under one IMDb id: only the one Simkl named is touched, and when it named none the next look tells.
     */
    fun placed(title: MetaPreview, placed: SimklPlaced, at: Long): SimklCopy {
        val same = rows.indices.filter { rows[it].goesBy(title.id) }
        val here = when {
            placed.id > 0 -> rows.indexOfFirst { it.id == placed.id }.takeIf { it >= 0 } ?: same.firstOrNull { rows[it].id <= 0 }
            same.any { rows[it].kind == ANIME } -> return this
            else -> same.firstOrNull()
        }
        if (here != null) return SimklCopy(rows.toMutableList().also { it[here] = it[here].copy(status = placed.status) }, times)
        if (!title.id.startsWith("tt")) return this
        val new = SimklRow(
            kind = if (title.type == "movie") MOVIES else SHOWS,
            id = placed.id,
            imdb = title.id,
            title = title.name,
            year = title.releaseInfo?.take(4)?.toIntOrNull() ?: 0,
            status = placed.status,
            addedAt = at,
            own = true,
        )
        return of(listOf(new) + rows, times)
    }

    /** Without [title], as Simkl has just confirmed; where several go by its id (an anime's seasons) the next look tells which. */
    fun without(title: MetaPreview): SimklCopy {
        val gone = rows.singleOrNull { it.goesBy(title.id) } ?: return this
        return SimklCopy(rows.filter { it !== gone }, times)
    }

    /** As kept in a file: the form's number, Simkl's times, a line a title, and a last line that shows it is whole. */
    fun write(out: Appendable) {
        out.append(FORM).append('\n')
        escape(times.text, out)
        out.append('\n')
        for (r in rows) {
            out.append(r.kind)
            for (field in listOf(
                r.id.toString(), r.imdb, r.mal, r.kitsu, r.tvdb, r.title, r.year.toString(), r.poster, r.status,
                r.addedAt.toString(), r.watchedAt.toString(), r.runtime.toString(), r.episodes, if (r.own) "1" else "",
            )) {
                out.append('\t')
                escape(field, out)
            }
            out.append('\n')
        }
        out.append(END).append(rows.size.toString()).append('\n')
    }

    private fun escape(text: String, out: Appendable) {
        for (c in text) when (c) {
            '\\' -> out.append("\\\\")
            '\t' -> out.append("\\t")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            else -> out.append(c)
        }
    }

    companion object {
        const val MOVIES = "movies"
        const val SHOWS = "shows"
        const val ANIME = "anime"
        /** In the order the app has always shown them. */
        val KINDS = listOf(MOVIES, SHOWS, ANIME)
        const val PLAN = "plantowatch"
        const val COMPLETED = "completed"
        private const val WATCHING = "watching"
        private const val HOLD = "hold"
        private const val DROPPED = "dropped"
        /** What Simkl tells older apps instead of "dropped". */
        private const val DROPPED_BEFORE = "notinteresting"
        private const val FORM = "morivia-simkl 1"
        private const val END = "end "
        private const val FIELDS = 15

        /** The lists a sort of title can be on: a film is never being watched or on hold at Simkl. */
        fun lists(kind: String): List<String> =
            if (kind == MOVIES) listOf(PLAN, COMPLETED, DROPPED) else listOf(WATCHING, PLAN, HOLD, COMPLETED, DROPPED)

        fun status(simkl: String): String = if (simkl == DROPPED_BEFORE) DROPPED else simkl

        /** Where a title ends up when it is put on [list]: Simkl counts a film that is "watching" as seen. */
        fun placedOn(type: String, list: String): String? = when {
            type != "movie" -> list
            list == WATCHING -> COMPLETED
            // Simkl promises nothing for a film on hold: the next look tells.
            list == HOLD -> null
            else -> list
        }

        fun of(rows: Collection<SimklRow>, times: SimklTimes): SimklCopy = SimklCopy(KINDS.flatMap { kind -> rows.filter { it.kind == kind } }, times)

        /** A file as [write] left it; null when it is of another form, cut off or damaged, and is then read anew. */
        fun read(lines: Sequence<String>): SimklCopy? = runCatching {
            val rows = ArrayList<SimklRow>()
            var times: SimklTimes? = null
            var whole = false
            lines.forEachIndexed { index, line ->
                when {
                    index == 0 -> if (line != FORM) return null
                    index == 1 -> times = SimklTimes.of(plain(line))
                    whole -> return null
                    line.startsWith(END) -> { if (line.removePrefix(END).toInt() != rows.size) return null; whole = true }
                    else -> {
                        val f = line.split('\t')
                        if (f.size != FIELDS || f[0] !in KINDS) return null
                        rows += SimklRow(
                            kind = KINDS.first { it == f[0] }, id = f[1].toLong(), imdb = f[2], mal = f[3], kitsu = f[4], tvdb = f[5],
                            title = plain(f[6]), year = f[7].toInt(), poster = plain(f[8]), status = lists(SHOWS).firstOrNull { it == f[9] } ?: plain(f[9]),
                            addedAt = f[10].toLong(), watchedAt = f[11].toLong(), runtime = f[12].toInt(), episodes = f[13], own = f[14] == "1",
                        )
                        // A damaged list of episodes is found here, not later while it is being counted.
                        SimklEpisodes.each(f[13]) { }
                    }
                }
            }
            times?.takeIf { whole }?.let { SimklCopy(rows, it) }
        }.getOrNull()

        private fun plain(text: String): String {
            if ('\\' !in text) return text
            val out = StringBuilder()
            var i = 0
            while (i < text.length) {
                val c = text[i++]
                if (c != '\\' || i >= text.length) { out.append(c); continue }
                out.append(when (val next = text[i++]) { 't' -> '\t'; 'n' -> '\n'; 'r' -> '\r'; else -> next })
            }
            return out.toString()
        }
    }
}

/** What Simkl answered when a title was put on a list: its own id there (0 when it says none) and the list. */
internal data class SimklPlaced(val id: Long, val status: String) {
    companion object {
        /** Null when Simkl does not know the title, or when only the next look can tell where it went. */
        fun of(answer: String, title: MetaPreview, list: String): SimklPlaced? {
            val o = runCatching { JSONObject(answer) }.getOrNull()
            if (o != null && notFound(o, title)) return null
            val added = o?.optJSONObject("added")
            val row = (added?.optJSONArray(if (title.type == "movie") "movies" else "shows").objectList() + added?.optJSONArray("anime").objectList()).firstOrNull()
            val to = row?.optString("to").orEmpty().takeIf { it.isNotBlank() && it != "null" }?.let(SimklCopy::status)
            return SimklPlaced(SimklRow.idOf(row?.optJSONObject("ids")), to ?: SimklCopy.placedOn(title.type, list) ?: return null)
        }

        /** Whether Simkl's answer to a write says that it could not find [title]. */
        fun notFound(answer: JSONObject, title: MetaPreview): Boolean {
            val lost = answer.optJSONObject("not_found") ?: return false
            return SimklCopy.KINDS.any { kind -> lost.optJSONArray(kind).objectList().any { it.optJSONObject("ids")?.optString("imdb") == title.id } }
        }
    }
}

/** Simkl's answer to "when did what last change" (sync/activities), kept as it was given. */
internal class SimklTimes private constructor(val text: String, private val o: JSONObject) {
    /** The newest time of all, exactly as Simkl wrote it; "" for an account where nothing has happened yet. */
    val all: String = time(o, "all").orEmpty()

    /** Whether a title came, moved between lists or had an episode marked since [before]. */
    fun listsMoved(before: SimklTimes) = LISTS.any { moved(before, it) }

    /** Whether a title was taken out of the library since [before]. */
    fun removedMoved(before: SimklTimes) = moved(before, "removed_from_list")

    /** When paused plays last changed, for every sort of title; null when Simkl does not say. */
    val playback: String? = BLOCKS.takeIf { all -> all.any { o.optJSONObject(it)?.has("playback") == true } }
        ?.joinToString("|") { time(o.optJSONObject(it), "playback").orEmpty() }

    private fun moved(before: SimklTimes, key: String) =
        BLOCKS.any { time(o.optJSONObject(it), key) != time(before.o.optJSONObject(it), key) }

    companion object {
        private val BLOCKS = listOf("tv_shows", "anime", "movies")
        private val LISTS = listOf("watching", "plantowatch", "hold", "completed", "dropped", "notinteresting")

        private fun time(o: JSONObject?, key: String): String? =
            o?.takeIf { it.has(key) && !it.isNull(key) }?.optString(key)?.takeIf { it.isNotBlank() }

        /** Fails when the answer is not Simkl's list of times. */
        fun of(text: String): SimklTimes {
            val o = JSONObject(text)
            if (o.has("error") || !o.has("all")) error("not understood")
            return SimklTimes(text, o)
        }
    }
}
