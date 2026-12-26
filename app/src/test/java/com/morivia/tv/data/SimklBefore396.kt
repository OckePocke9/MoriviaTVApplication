package com.morivia.tv.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * How Simkl's answers were read up to build 395, kept word for word to hold the copy (396) against: the same made-up
 * answers must give the same lists, marks and minutes. Only the reader is another: Android's own is not there in a test,
 * so [Steps] walks an answer in the same steps.
 */
internal class SimklBefore396(private val animePrefix: String, private val call: (String) -> String) {
    fun items(listId: String): List<MetaPreview> = listOf("movies", "shows", "anime").flatMap { kind ->
        val text = call("sync/all-items/$kind/$listId")
        val rows = if (text.trimStart().startsWith("{")) JSONObject(text).optJSONArray(kind).objectList() else emptyList()
        rows.mapNotNull { row ->
            val item = row.optJSONObject("movie") ?: row.optJSONObject("show") ?: return@mapNotNull null
            val ids = item.optJSONObject("ids")
            val imdb = ids?.optString("imdb").orEmpty()
            val id = if (kind == "anime") animeId(ids) else imdb
            if (id.isBlank() || (id == imdb && !imdb.startsWith("tt"))) return@mapNotNull null
            val title = trackedTitle(id, kind == "movies", item.optString("title"), item.optInt("year"))
            if (imdb.startsWith("tt")) title.copy(poster = posterFor(imdb)) else title.copy(poster = item.optString("poster").takeIf { it.isNotBlank() && it != "null" }?.let { "https://simkl.in/posters/${it}_m.webp" })
        }
    }.distinctBy { it.id }

    fun history(): Set<String> {
        val watched = HashSet<String>()
        for (kind in listOf("movies", "shows", "anime")) {
            stream("sync/all-items/$kind/?extended=full") { reader -> readItems(reader, kind, watched) }
        }
        return watched
    }

    fun libraryTitles(): ServiceLibrary {
        var skipped = 0
        val titles = listOf("movies", "shows", "anime").flatMap { kind ->
            val text = call("sync/all-items/$kind/").trim()
            val rows = when {
                text.isEmpty() || text == "null" || text == "[]" || text == "{}" -> emptyList()
                text.startsWith("{") -> JSONObject(text).optJSONArray(kind).objectList()
                else -> error("not JSON")
            }
            rows.mapNotNull { row ->
                val item = row.optJSONObject("movie") ?: row.optJSONObject("show") ?: return@mapNotNull null
                val ids = item.optJSONObject("ids")
                val imdb = ids?.optString("imdb").orEmpty()
                val id = if (kind == "anime") animeId(ids) else imdb
                if (id.isBlank() || (id == imdb && !imdb.startsWith("tt"))) return@mapNotNull null.also { skipped++ }
                val base = trackedTitle(id, kind == "movies", item.optString("title"), item.optInt("year"))
                val title = if (imdb.startsWith("tt")) base.copy(poster = posterFor(imdb))
                else base.copy(poster = item.optString("poster").takeIf { it.isNotBlank() && it != "null" }?.let { "https://simkl.in/posters/${it}_m.webp" })
                val at = listOf("added_to_watchlist_at", "last_watched_at").firstNotNullOfOrNull { k ->
                    row.optString(k).takeIf { it.isNotBlank() && it != "null" }?.let(::isoMillis)?.takeIf { it > 0 }
                }
                ServiceTitle(title, at)
            }
        }
        return ServiceLibrary(titles, skipped, requests = 4)
    }

    fun watchedMinutes(): Map<String, Int?> {
        val found = HashMap<String, Int?>()
        for (kind in listOf("movies", "shows", "anime")) {
            stream("sync/all-items/$kind/?extended=full") { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    if (reader.nextName() != kind || reader.peek() != Token.BEGIN_ARRAY) {
                        reader.skipValue()
                        continue
                    }
                    reader.beginArray()
                    while (reader.hasNext()) readMinutesRow(reader, kind == "movies", found)
                    reader.endArray()
                }
                reader.endObject()
            }
        }
        return found
    }

    private fun readMinutesRow(reader: Steps, movie: Boolean, found: MutableMap<String, Int?>) {
        if (reader.peek() != Token.BEGIN_OBJECT) return reader.skipValue()
        var status = ""
        var imdb = ""
        var runtime: Int? = null
        val episodes = ArrayList<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "status" -> status = reader.stringOrNull().orEmpty()
                "runtime" -> runtime = reader.intOrNull()?.takeIf { it > 0 } ?: runtime
                "movie", "show" -> {
                    if (reader.peek() != Token.BEGIN_OBJECT) { reader.skipValue(); continue }
                    reader.beginObject()
                    while (reader.hasNext()) {
                        when (reader.nextName()) {
                            "ids" -> {
                                if (reader.peek() != Token.BEGIN_OBJECT) { reader.skipValue(); continue }
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    if (reader.nextName() == "imdb") imdb = reader.stringOrNull().orEmpty() else reader.skipValue()
                                }
                                reader.endObject()
                            }
                            "runtime" -> runtime = reader.intOrNull()?.takeIf { it > 0 } ?: runtime
                            else -> reader.skipValue()
                        }
                    }
                    reader.endObject()
                }
                "seasons" -> readSeasons(reader, episodes)
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (!imdb.startsWith("tt")) return
        if (movie) {
            if (status == "completed") found[imdb] = runtime
        } else {
            episodes.forEach { found["$imdb:$it"] = runtime }
        }
    }

    private fun readItems(reader: Steps, kind: String, watched: MutableSet<String>) {
        if (reader.peek() != Token.BEGIN_OBJECT) return reader.skipValue()
        reader.beginObject()
        while (reader.hasNext()) {
            if (reader.nextName() != kind || reader.peek() != Token.BEGIN_ARRAY) {
                reader.skipValue()
                continue
            }
            reader.beginArray()
            while (reader.hasNext()) readRow(reader, kind == "movies", watched)
            reader.endArray()
        }
        reader.endObject()
    }

    private fun readRow(reader: Steps, movie: Boolean, watched: MutableSet<String>) {
        if (reader.peek() != Token.BEGIN_OBJECT) return reader.skipValue()
        var status = ""
        var imdb = ""
        val episodes = ArrayList<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "status" -> status = reader.stringOrNull().orEmpty()
                "movie", "show" -> imdb = readImdb(reader)
                "seasons" -> readSeasons(reader, episodes)
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (!imdb.startsWith("tt")) return
        if (movie) {
            if (status == "completed") watched += imdb
        } else {
            episodes.forEach { watched += "$imdb:$it" }
        }
    }

    private fun readImdb(reader: Steps): String {
        if (reader.peek() != Token.BEGIN_OBJECT) return "".also { reader.skipValue() }
        var imdb = ""
        reader.beginObject()
        while (reader.hasNext()) {
            if (reader.nextName() == "ids" && reader.peek() == Token.BEGIN_OBJECT) {
                reader.beginObject()
                while (reader.hasNext()) {
                    if (reader.nextName() == "imdb") imdb = reader.stringOrNull().orEmpty() else reader.skipValue()
                }
                reader.endObject()
            } else {
                reader.skipValue()
            }
        }
        reader.endObject()
        return imdb
    }

    private fun readSeasons(reader: Steps, out: MutableList<String>) {
        if (reader.peek() != Token.BEGIN_ARRAY) return reader.skipValue()
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() != Token.BEGIN_OBJECT) {
                reader.skipValue()
                continue
            }
            var number = 1
            val inSeason = ArrayList<Int>()
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "number" -> number = reader.intOrNull() ?: 1
                    "episodes" -> {
                        if (reader.peek() != Token.BEGIN_ARRAY) {
                            reader.skipValue()
                        } else {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                if (reader.peek() != Token.BEGIN_OBJECT) {
                                    reader.skipValue()
                                    continue
                                }
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    if (reader.nextName() == "number") reader.intOrNull()?.let(inSeason::add) else reader.skipValue()
                                }
                                reader.endObject()
                            }
                            reader.endArray()
                        }
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            inSeason.forEach { out += "$number:$it" }
        }
        reader.endArray()
    }

    private fun Steps.stringOrNull(): String? =
        if (peek() == Token.NULL) null.also { nextNull() } else if (peek() == Token.STRING || peek() == Token.NUMBER) nextString() else null.also { skipValue() }

    private fun Steps.intOrNull(): Int? =
        if (peek() == Token.NUMBER) runCatching { nextInt() }.getOrNull() else null.also { skipValue() }

    private fun stream(path: String, read: (Steps) -> Unit) {
        val text = call(path).trim()
        when {
            text.startsWith("{") -> read(Steps(JSONObject(text)))
            text == "null" || text == "[]" -> Unit
            else -> error("not understood")
        }
    }

    private fun animeId(ids: JSONObject?): String {
        val imdb = ids?.optString("imdb").orEmpty()
        val prefix = animePrefix
        if (prefix != ProfileSettings.ANIME_IMDB) {
            val other = ids?.optString(prefix).orEmpty()
            if (other.isNotBlank() && other != "null") return "$prefix:$other"
        }
        return imdb
    }

    private enum class Token { BEGIN_OBJECT, END_OBJECT, BEGIN_ARRAY, END_ARRAY, NAME, STRING, NUMBER, BOOLEAN, NULL }

    private class Steps(root: Any) {
        private val steps = ArrayList<Pair<Token, Any?>>()
        private var at = 0

        init { add(root) }

        private fun add(value: Any?) {
            when (value) {
                is JSONObject -> {
                    steps += Token.BEGIN_OBJECT to null
                    value.keys().forEach { steps += Token.NAME to it; add(value.get(it)) }
                    steps += Token.END_OBJECT to null
                }
                is JSONArray -> {
                    steps += Token.BEGIN_ARRAY to null
                    for (i in 0 until value.length()) add(value.get(i))
                    steps += Token.END_ARRAY to null
                }
                is Number -> steps += Token.NUMBER to value
                is Boolean -> steps += Token.BOOLEAN to value
                is String -> steps += Token.STRING to value
                else -> steps += Token.NULL to null
            }
        }

        fun peek() = steps[at].first
        private fun step(token: Token): Any? { check(peek() == token); return steps[at++].second }
        fun beginObject() { step(Token.BEGIN_OBJECT) }
        fun endObject() { step(Token.END_OBJECT) }
        fun beginArray() { step(Token.BEGIN_ARRAY) }
        fun endArray() { step(Token.END_ARRAY) }
        fun hasNext() = peek() != Token.END_OBJECT && peek() != Token.END_ARRAY
        fun nextName() = step(Token.NAME) as String
        fun nextNull() { step(Token.NULL) }
        fun nextString() = steps[at++].second.toString()
        fun nextInt() = (step(Token.NUMBER) as Number).toInt()
        fun skipValue() {
            var depth = 0
            do {
                when (steps[at++].first) {
                    Token.BEGIN_OBJECT, Token.BEGIN_ARRAY -> depth++
                    Token.END_OBJECT, Token.END_ARRAY -> depth--
                    else -> Unit
                }
            } while (depth > 0 || (at < steps.size && steps[at - 1].first == Token.NAME))
        }
    }
}
