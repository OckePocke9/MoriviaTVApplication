package com.morivia.tv.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.StringReader
import java.nio.file.Files

/** The copy of a Simkl library (396) against a made-up Simkl that answers as Simkl's public pages say. */
class SimklCopyTest {
    private val folder: File = Files.createTempDirectory("simkl").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun clean() { folder.deleteRecursively() }

    // ---- A made-up Simkl ----

    private class Title(
        val kind: String, val id: Long, var status: String, val name: String, val year: Int = 2001, val imdb: String? = null,
        val mal: String? = null, val kitsu: String? = null, val tvdb: String? = null, val poster: String? = null, val runtime: Int? = null,
        var seasons: Map<Int, List<Int>> = emptyMap(), val added: Int? = null, val watched: Int? = null, var changed: Int = 0,
        /** The word an older app gets instead of "dropped". */
        val oldWord: Boolean = false,
    )

    private class Simkl(val everyEpisode: Boolean = false) : SimklCalls {
        val titles = ArrayList<Title>()
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        var clock = 1_000
        val times = HashMap<String, Int>()
        var paused = JSONArray()
        /** Paths that fail, by a piece of them. */
        val broken = HashMap<String, () -> Nothing>()
        /** An answer in place of the right one, by a piece of the path. */
        val instead = HashMap<String, String>()
        var gate: CompletableDeferred<Unit>? = null
        var gateAt = ""

        fun time(at: Int) = java.time.Instant.ofEpochSecond(1_700_000_000L + at).toString()

        fun put(title: Title) = title.also { it.changed = ++clock; titles += it; moved(it.kind, it.status) }
        fun move(title: Title, status: String) { title.status = status; title.changed = ++clock; moved(title.kind, status) }
        fun remove(title: Title) { titles -= title; ++clock; moved(title.kind, "removed_from_list") }
        fun moved(kind: String, what: String) { times["$kind.$what"] = clock }

        fun activities(): JSONObject {
            val o = JSONObject().put("all", if (times.isEmpty()) JSONObject.NULL else time(times.values.max()))
            o.put("settings", JSONObject().put("all", times["settings.all"]?.let(::time) ?: JSONObject.NULL))
            for ((block, kind) in listOf("tv_shows" to "shows", "anime" to "anime", "movies" to "movies")) {
                val b = JSONObject()
                for (key in SimklCopy.lists(kind) + listOf("rated_at", "playback", "removed_from_list")) b.put(key, times["$kind.$key"]?.let(::time) ?: JSONObject.NULL)
                o.put(block, b)
            }
            return o
        }

        private fun row(t: Title, full: Boolean, every: Boolean): JSONObject {
            val ids = JSONObject().put("simkl", t.id).put("slug", "made-up")
            fun put(key: String, value: String?) { if (value != null) ids.put(key, value) }
            put("imdb", t.imdb); put("mal", t.mal); put("kitsu", t.kitsu); put("tvdb", t.tvdb)
            val item = JSONObject().put("title", t.name).put("year", t.year).put("poster", t.poster ?: JSONObject.NULL).put("ids", ids)
            if (full && t.runtime != null) item.put("runtime", t.runtime)
            val o = JSONObject().put("status", if (t.oldWord && t.status == "dropped") "notinteresting" else t.status)
                .put("added_to_watchlist_at", t.added?.let(::time) ?: JSONObject.NULL)
                .put("last_watched_at", t.watched?.let(::time) ?: JSONObject.NULL)
                .put(if (t.kind == "movies") "movie" else "show", item)
            if (full && t.kind != "movies" && t.seasons.isNotEmpty() && (every || everyEpisode || t.status !in listOf("completed", "dropped"))) {
                val seasons = JSONArray()
                t.seasons.forEach { (n, e) -> seasons.put(JSONObject().put("number", n).put("episodes", JSONArray(e.map { JSONObject().put("number", it) }))) }
                o.put("seasons", seasons)
            }
            return o
        }

        fun answer(path: String): String {
            asked += path
            broken.entries.firstOrNull { path.contains(it.key) }?.value?.invoke()
            instead.entries.firstOrNull { path.contains(it.key) }?.let { return it.value }
            if (path == "sync/activities") return activities().toString()
            if (path == "sync/playback") return paused.toString()
            val parts = path.substringBefore('?').removePrefix("sync/all-items").split('/').filter { it.isNotEmpty() }
            val query = path.substringAfter('?', "").split('&').filter { it.contains('=') }.associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            val from = query["date_from"]?.let { java.time.Instant.parse(it).epochSecond - 1_700_000_000L } ?: -1L
            val out = JSONObject()
            for (kind in SimklCopy.KINDS) {
                if (parts.isNotEmpty() && parts[0] != kind) continue
                val rows = titles.filter { it.kind == kind && (parts.size < 2 || it.status == parts[1]) && it.changed > from }
                if (rows.isEmpty()) continue
                out.put(kind, JSONArray(rows.map { t ->
                    if (query["extended"] == "simkl_ids_only") JSONObject().put(if (kind == "movies") "movie" else "show", JSONObject().put("ids", JSONObject().put("simkl", t.id)))
                    else row(t, query["extended"] == "full", query["include_all_episodes"] == "yes")
                }))
            }
            return out.toString()
        }

        private suspend fun waitAt(path: String) { if (path.contains(gateAt)) gate?.await() }

        override suspend fun text(path: String): String { waitAt(path); return answer(path) }
        override suspend fun rows(path: String, take: (String, JSONObject) -> Unit) { waitAt(path); SimklAnswer.rows(StringReader(answer(path)), take) }

        /** What was asked since the last time, and forgets it. */
        fun taken(): List<String> = synchronized(asked) { asked.toList().also { asked.clear() } }
    }

    private fun library(simkl: Simkl, seed: Int = 7, count: Int = 400) {
        val random = kotlin.random.Random(seed)
        val names = listOf("Made-up \"title\"", "Tab\there", "Back\\slash \\t", "Ä ö å 日本 🎬", "Line\nbreak", "Plain")
        repeat(count) { i ->
            val kind = SimklCopy.KINDS[random.nextInt(3)]
            val status = SimklCopy.lists(kind).random(random)
            fun some(share: Int, value: String) = value.takeIf { random.nextInt(100) < share }
            simkl.put(
                Title(
                    kind, 1_000L + i, status, names.random(random) + " $i", year = if (random.nextInt(9) == 0) 0 else 1950 + random.nextInt(70),
                    // Seasons of an anime are titles of their own under one IMDb id.
                    imdb = some(85, "tt" + (if (kind == "anime") 9_000_000 + i / 9 else 1_000_000 + i)),
                    mal = if (kind == "anime") some(70, "$i") else null,
                    kitsu = if (kind == "anime") some(50, "${i + 5}") else null,
                    tvdb = some(60, "${i + 9}"),
                    poster = some(80, "12/made$i"),
                    runtime = random.nextInt(0, 180).takeIf { it > 20 },
                    seasons = if (kind == "movies") emptyMap() else (0..random.nextInt(4)).associateWith { (1..24).filter { random.nextInt(3) > 0 } },
                    added = random.nextInt(900).takeIf { it > 200 }, watched = random.nextInt(900).takeIf { it > 300 },
                    oldWord = random.nextBoolean(),
                ),
            )
        }
    }

    private var wall = 1_800_000_000_000L
    private val remembered = HashMap<String, String>()

    private fun lookOf(simkl: Simkl, id: String = "one") =
        SimklLook(scope, simkl, folder, id, { remembered[id] }, { remembered[id] = it }, {}, { wall })

    private fun fileOf(id: String = "one") = File(folder, "simkl_library_$id.txt")
    private fun later(minutes: Int) { wall += minutes * 60_000L }

    private fun card(title: Title) = trackedTitle(title.imdb!!, title.kind == "movies", title.name, title.year)

    // ---- The same answers as before ----

    @Test fun everyReaderAnswersAsBefore() = runBlocking {
        for (seed in 1..12) {
            // This Simkl gives the episodes of finished series too, so the one thing that is meant to differ does not.
            val simkl = Simkl(everyEpisode = true).also { library(it, seed) }
            remembered.clear(); SimklLook.delete(folder, "one")
            val copy = lookOf(simkl).copy()
            for (prefix in ProfileSettings.ANIME_IDS) {
                val before = SimklBefore396(prefix, simkl::answer)
                for (list in listOf("plantowatch", "watching", "hold", "completed", "dropped")) assertEquals("$list $prefix", before.items(list), copy.cards(list, prefix))
                val old = before.libraryTitles()
                val new = copy.library(prefix, 4)
                assertEquals(old.titles, new.titles)
                assertEquals(old.skipped, new.skipped)
            }
            val before = SimklBefore396("imdb", simkl::answer)
            assertEquals(before.history(), copy.watched())
            assertEquals(before.watchedMinutes(), copy.minutes())
            assertEquals(copy.watched(), copy.minutes().keys)
            // And the same from the file, as after a restart.
            val kept = lookOf(simkl).copy()
            assertEquals(copy.rows, kept.rows)
            assertEquals(copy.times.text, kept.times.text)
        }
    }

    @Test fun finishedSeriesAreNowMarkedToo() = runBlocking {
        val simkl = Simkl().also { library(it) }
        val before = SimklBefore396("imdb", simkl::answer).history()
        val now = lookOf(simkl).copy().watched()
        assertTrue(now.containsAll(before))
        val more = now - before
        assertTrue(more.isNotEmpty())
        val finished = simkl.titles.filter { it.kind != "movies" && it.status in listOf("completed", "dropped") }.mapNotNull { it.imdb }.toSet()
        assertTrue(more.all { it.substringBefore(':') in finished })
    }

    // ---- What is asked ----

    @Test fun firstReadAsksForEachSortOnceAndFilmsNeverForWatchingOrHold() = runBlocking {
        val simkl = Simkl().also { library(it) }
        val look = lookOf(simkl)
        look.copy()
        assertEquals(
            listOf(
                "sync/activities", "sync/all-items/shows?extended=full&include_all_episodes=yes",
                "sync/all-items/movies?extended=full&include_all_episodes=yes", "sync/all-items/anime?extended=full&include_all_episodes=yes",
            ),
            simkl.taken(),
        )
        listOf("plantowatch", "watching", "hold", "completed", "dropped").forEach { look.copy().cards(it, "imdb") }
        assertEquals(emptyList<String>(), simkl.taken())
        assertEquals(4, look.asked)
        assertFalse("watching" in SimklCopy.lists("movies") || "hold" in SimklCopy.lists("movies"))
    }

    @Test fun atMostOneLookInFifteenMinutesAlsoAfterARestart() = runBlocking {
        val simkl = Simkl().also { library(it) }
        lookOf(simkl).copy()
        simkl.taken()
        val look = lookOf(simkl)
        repeat(20) { look.copy() }
        later(14)
        look.copy()
        assertEquals(emptyList<String>(), simkl.taken())
        later(1)
        repeat(20) { look.copy() }
        assertEquals(listOf("sync/activities"), simkl.taken())
        // Sync now asks at once, whatever the time.
        look.copy(atOnce = true)
        assertEquals(listOf("sync/activities"), simkl.taken())
        // A clock set back never holds a look up.
        wall -= 86_400_000L
        look.copy()
        assertEquals(listOf("sync/activities"), simkl.taken())
    }

    @Test fun everyoneWhoAsksAtOnceSharesOneLook() = runBlocking {
        val simkl = Simkl().also { library(it) }
        val look = lookOf(simkl)
        val gate = CompletableDeferred<Unit>()
        simkl.gate = gate
        val asking = (1..12).map { n -> async(Dispatchers.Default) { look.copy(atOnce = n % 3 == 0).rows.size } }
        delay(100)
        gate.complete(Unit)
        assertEquals(setOf(400), asking.awaitAll().toSet())
        assertEquals(4, simkl.taken().size)
    }

    @Test fun aPageThatClosesDoesNotBreakTheLookOff() = runBlocking {
        val simkl = Simkl().also { library(it) }
        val look = lookOf(simkl)
        val gate = CompletableDeferred<Unit>()
        simkl.gate = gate
        val page = launch(Dispatchers.Default) { look.copy() }
        delay(50)
        page.cancelAndJoin()
        gate.complete(Unit)
        assertEquals(400, look.copy().rows.size)
        assertEquals(4, simkl.taken().size)
    }

    // ---- Changes ----

    @Test fun aChangeIsOneCallMore() = runBlocking {
        val simkl = Simkl().also { library(it) }
        val look = lookOf(simkl)
        val since = JSONObject(look.copy().times.text).getString("all")
        simkl.taken()
        val moved = simkl.titles.first { it.kind == "shows" && it.imdb != null && it.status == "watching" }
        simkl.move(moved, "completed")
        val new = simkl.put(Title("movies", 77, "plantowatch", "New one", imdb = "tt7777777"))
        later(15)
        val copy = look.copy()
        assertEquals(listOf("sync/activities", "sync/all-items?date_from=${since.replace(":", "%3A")}&extended=full&include_all_episodes=yes"), simkl.taken())
        assertEquals("completed", copy.rows.single { it.id == moved.id }.status)
        assertTrue(copy.cards("plantowatch", "imdb").any { it.id == new.imdb })
        assertEquals(401, copy.rows.size)
        val anew = SimklCopy.of(simkl.wholeRows(), copy.times)
        assertEquals(anew.rows.toSet(), copy.rows.toSet())
        assertEquals(copy.rows, lookOf(simkl).copy().rows)
    }

    private fun Simkl.wholeRows(): List<SimklRow> {
        val rows = ArrayList<SimklRow>()
        SimklAnswer.rows(StringReader(answer("sync/all-items?extended=full&include_all_episodes=yes"))) { kind, row -> SimklRow.of(kind, row)?.let(rows::add) }
        return rows
    }

    @Test fun aRemovalAsksForTheIdsOnly() = runBlocking {
        val simkl = Simkl().also { library(it) }
        val look = lookOf(simkl)
        look.copy()
        simkl.taken()
        val gone = simkl.titles[33]
        simkl.remove(gone)
        later(15)
        val copy = look.copy()
        assertEquals(listOf("sync/activities", "sync/all-items?extended=simkl_ids_only"), simkl.taken())
        assertEquals(399, copy.rows.size)
        assertTrue(copy.rows.none { it.id == gone.id })
    }

    @Test fun anEmptiedLibraryIsReadWholeOnce() = runBlocking {
        val simkl = Simkl()
        val only = simkl.put(Title("movies", 1, "plantowatch", "Only", imdb = "tt0000001"))
        val look = lookOf(simkl)
        assertEquals(1, look.copy().rows.size)
        simkl.remove(only)
        later(15)
        assertEquals(0, look.copy().rows.size)
        simkl.taken()
        later(15)
        assertEquals(0, look.copy().rows.size)
        assertEquals(listOf("sync/activities"), simkl.taken())
    }

    @Test fun ratingsSettingsAndPausedPlaysBringNoLists() = runBlocking {
        val simkl = Simkl().also { library(it) }
        val look = lookOf(simkl)
        look.copy()
        for ((kind, what) in listOf("shows" to "rated_at", "movies" to "playback", "settings" to "all")) {
            simkl.taken()
            simkl.clock++
            simkl.moved(kind, what)
            later(15)
            look.copy()
            assertEquals(what, listOf("sync/activities"), simkl.taken())
        }
        // The times moved on with it: the next change is asked for from there.
        assertEquals(simkl.activities().getString("all"), look.copy().times.all)
    }

    @Test fun aTitleThatIsAnotherSortNowIsNotThereTwice() = runBlocking {
        val simkl = Simkl()
        val was = simkl.put(Title("shows", 5, "watching", "Made up", imdb = "tt0000005", mal = "55"))
        val look = lookOf(simkl)
        look.copy()
        simkl.titles -= was
        simkl.put(Title("anime", 5, "watching", "Made up", imdb = "tt0000005", mal = "55"))
        later(15)
        assertEquals(listOf("anime"), look.copy().rows.map { it.kind })
        assertEquals(listOf("mal:55"), look.copy().cards("watching", "mal").map { it.id })
        assertEquals(listOf("tt0000005"), look.copy().cards("watching", "kitsu").map { it.id })
    }

    @Test fun anAccountWhereNothingEverHappened() = runBlocking {
        val simkl = Simkl()
        val look = lookOf(simkl)
        assertEquals(0, look.copy().rows.size)
        assertEquals(4, simkl.taken().size)
        later(15)
        look.copy()
        assertEquals(listOf("sync/activities"), simkl.taken())
        simkl.put(Title("movies", 9, "completed", "First", imdb = "tt0000009"))
        later(15)
        assertEquals(setOf("tt0000009"), look.copy().watched())
        assertEquals(4, simkl.taken().size)
    }

    // ---- Failures ----

    @Test fun aReadThatFailsHalfwayKeepsNothing() = runBlocking {
        for (piece in listOf("/shows", "/movies", "/anime")) {
            val simkl = Simkl().also { library(it) }
            remembered.clear(); SimklLook.delete(folder, "one")
            val look = lookOf(simkl)
            simkl.broken[piece] = { throw ServiceRefused(500, null) }
            assertTrue(runCatching { look.copy() }.exceptionOrNull() is ServiceRefused)
            assertFalse(fileOf().exists())
            val calls = simkl.taken().size
            simkl.broken.clear()
            // Left alone for a minute, also when the viewer asks.
            repeat(5) { assertTrue(runCatching { look.copy(atOnce = it % 2 == 0) }.isFailure) }
            assertEquals(0, simkl.taken().size)
            assertTrue(calls in 2..4)
            later(1)
            assertEquals(400, look.copy().rows.size)
        }
    }

    @Test fun aLookThatFailsLeavesTheCopyAsItWas() = runBlocking {
        val simkl = Simkl().also { library(it) }
        val look = lookOf(simkl)
        val first = look.copy()
        val file = fileOf().readText()
        simkl.move(simkl.titles[3], "dropped")
        simkl.remove(simkl.titles[4])
        for (piece in listOf("activities", "date_from", "simkl_ids_only")) {
            simkl.broken.clear()
            simkl.broken[piece] = { throw ServiceRefused(429, 600) }
            later(15)
            assertEquals(first.rows, look.copy().rows)
            assertEquals(first.times.text, look.copy().times.text)
            assertEquals(file, fileOf().readText())
            // Simkl asked for ten minutes: kept over a restart too, and Sync now says that it did not work.
            simkl.taken()
            later(9)
            assertEquals(first.rows, lookOf(simkl).copy().rows)
            assertTrue(runCatching { look.copy(atOnce = true) }.isFailure)
            assertEquals(0, simkl.taken().size)
            later(1)
        }
        simkl.broken.clear()
        assertEquals(399, look.copy().rows.size)
    }

    @Test fun anAnswerThatIsSomethingElseFails() = runBlocking {
        val good = Simkl().also { library(it) }
        val whole = good.answer("sync/all-items/shows?extended=full")
        for (bad in listOf("<html>no</html>", whole.take(whole.length / 2), whole.dropLast(1), "{\"error\":\"made_up\"}", "\"text\"", "[1]", "{\"shows\":[{\"status\":}]}")) {
            val simkl = Simkl().also { library(it) }
            remembered.clear(); SimklLook.delete(folder, "one")
            simkl.instead["/shows"] = bad
            assertTrue(bad.take(20), runCatching { lookOf(simkl).copy() }.isFailure)
            assertFalse(fileOf().exists())
        }
        for (nothing in listOf("", " ", "null", "[]", "{}", "{\"shows\":[]}", "{\"shows\":null}")) {
            val simkl = Simkl().also { library(it) }
            remembered.clear(); SimklLook.delete(folder, "one")
            simkl.instead["/shows"] = nothing
            assertTrue(nothing, lookOf(simkl).copy().rows.none { it.kind == "shows" })
        }
        assertTrue(runCatching { SimklTimes.of("{\"error\":\"user_token_failed\"}") }.isFailure)
        assertTrue(runCatching { SimklTimes.of("<html>") }.isFailure)
    }

    @Test fun aDamagedFileIsReadAnew() = runBlocking {
        val simkl = Simkl().also { library(it) }
        val right = lookOf(simkl).copy().rows
        val text = fileOf().readText()
        val lines = text.lines()
        val damaged = listOf(
            "", "nonsense", text.take(text.length / 2), text.replace("morivia-simkl 1", "morivia-simkl 2"), lines.dropLast(2).joinToString("\n"),
            (lines.take(5) + lines.drop(6)).joinToString("\n"), text.replaceFirst("\t0:", "\t0:x"), text + "more\n",
        )
        for (bad in damaged) {
            simkl.taken()
            assertFalse(bad == text)
            fileOf().writeText(bad)
            assertEquals(right, lookOf(simkl).copy().rows)
            assertEquals(4, simkl.taken().size)
            assertEquals(text, fileOf().readText())
        }
    }

    @Test fun aLibraryTooLargeForOneAnswerComesInParts() = runBlocking {
        val simkl = Simkl().also { library(it) }
        simkl.broken["/shows?"] = { throw SimklTooMuch() }
        simkl.broken["/shows/completed?extended=full&include_all_episodes=yes"] = { throw SimklTooMuch() }
        val copy = lookOf(simkl).copy()
        assertEquals(400, copy.rows.size)
        assertEquals(
            listOf("shows?…=yes", "shows/watching?…=yes", "shows/plantowatch?…=yes", "shows/hold?…=yes", "shows/completed?…=yes", "shows/completed?…=original", "shows/dropped?…=yes", "movies?…=yes", "anime?…=yes"),
            simkl.taken().drop(1).map { it.removePrefix("sync/all-items/").replace("extended=full&include_all_episodes", "…") },
        )
    }

    // ---- Changes made here ----

    @Test fun ownChangesShowAtOnceAndTheNextLookMayComeSoon() = runBlocking {
        val simkl = Simkl().also { library(it) }
        val look = lookOf(simkl)
        look.copy()
        simkl.taken()
        val new = Title("movies", 88, "plantowatch", "Put here", imdb = "tt8888888")
        val answer = """{"added":{"movies":[{"to":"plantowatch","ids":{"simkl":88,"imdb":"tt8888888"}}],"shows":[]},"not_found":{"movies":[],"shows":[]}}"""
        simkl.put(new)
        look.changed { it.placed(card(new), SimklPlaced.of(answer, card(new), "plantowatch")!!, wall) }
        assertEquals("tt8888888", look.copy().cards("plantowatch", "imdb").first().id)
        assertEquals(0, simkl.taken().size)
        // The change is in the file too.
        assertTrue(lookOf(simkl).copy().cards("plantowatch", "imdb").any { it.id == "tt8888888" })
        wall += 19_000
        look.copy()
        assertEquals(0, simkl.taken().size)
        wall += 1_000
        val copy = look.copy()
        assertEquals(2, simkl.taken().size)
        assertEquals(1, copy.rows.count { it.imdb == "tt8888888" })
        assertFalse(copy.rows.any { it.own })
        assertEquals(401, copy.rows.size)
        // Off the list again.
        simkl.remove(new)
        look.changed { it.without(card(new)) }
        assertTrue(look.copy().rows.none { it.imdb == "tt8888888" })
        wall += 20_000
        assertEquals(400, look.copy().rows.size)
        assertEquals(listOf("sync/activities", "sync/all-items?extended=simkl_ids_only"), simkl.taken())
    }

    @Test fun whatSimklSaysAboutAChangeIsFollowed() {
        val film = trackedTitle("tt1", true, "Film", 2000)
        val series = trackedTitle("tt2", false, "Series", 2000)
        assertEquals(SimklPlaced(0, "completed"), SimklPlaced.of("{}", film, "watching"))
        assertNull(SimklPlaced.of("{}", film, "hold"))
        assertEquals(SimklPlaced(0, "hold"), SimklPlaced.of("", series, "hold"))
        assertEquals(SimklPlaced(4, "watching"), SimklPlaced.of("""{"added":{"shows":[{"to":"watching","ids":{"simkl":4}}]}}""", series, "completed"))
        assertEquals(SimklPlaced(4, "dropped"), SimklPlaced.of("""{"added":{"shows":[{"to":"notinteresting","ids":{"simkl":4}}]}}""", series, "dropped"))
        assertNull(SimklPlaced.of("""{"added":{"movies":[],"shows":[]},"not_found":{"movies":[{"ids":{"imdb":"tt1"}}],"shows":[]}}""", film, "plantowatch"))
    }

    @Test fun onlyTheSeasonOfAnAnimeThatSimklNamesIsTouched() {
        fun season(id: Long, status: String) = SimklRow("anime", id, imdb = "tt5", mal = "$id", title = "Season $id", status = status)
        val times = SimklTimes.of("""{"all":"2026-01-01T00:00:00Z"}""")
        val copy = SimklCopy.of(listOf(season(1, "completed"), season(2, "watching")), times)
        val title = trackedTitle("tt5", false, "Anime", 2000)
        assertEquals(listOf("completed", "plantowatch"), copy.placed(title, SimklPlaced(2, "plantowatch"), 1).rows.map { it.status })
        // Not named: nothing is guessed.
        assertEquals(copy.rows, copy.placed(title, SimklPlaced(0, "plantowatch"), 1).rows)
        assertEquals(copy.rows, copy.without(title).rows)
        // One this TV does not have yet comes as a title of its own.
        assertEquals(3, copy.placed(title, SimklPlaced(3, "plantowatch"), 1).rows.size)
        assertEquals(listOf(1L), copy.without(trackedTitle("mal:2", false, "Anime", 2000)).rows.map { it.id })
    }

    @Test fun aChangeMadeWhileALookIsUnderWayIsNotLost() = runBlocking {
        val simkl = Simkl().also { library(it) }
        val look = lookOf(simkl)
        look.copy()
        val title = simkl.titles.first { it.kind == "movies" && it.imdb != null && it.status == "plantowatch" }
        val other = Title("movies", 99, "plantowatch", "Put here", imdb = "tt9999999")
        simkl.move(simkl.titles.first { it.kind == "shows" }, "hold")
        later(15)
        simkl.taken()
        // Simkl's list of changes is made before the viewer's own two changes are in it.
        val gate = CompletableDeferred<Unit>()
        simkl.gateAt = "date_from"
        simkl.gate = gate
        val asking = async(Dispatchers.Default) { look.copy() }
        while (simkl.asked.size < 1) delay(5)
        delay(30)
        look.changed { it.placed(card(other), SimklPlaced(99, "plantowatch"), wall) }
        look.changed { it.without(card(title)) }
        gate.complete(Unit)
        val copy = asking.await()
        assertTrue(copy.rows.any { it.id == 99L })
        assertTrue(copy.rows.none { it.id == title.id })
        // And the look after it may come soon.
        simkl.taken()
        wall += 20_000
        look.copy()
        assertTrue(simkl.taken().isNotEmpty())
    }

    @Test fun aFinishedPlayLetsTheNextLookComeSoonButNeverAgainstAWait() {
        val now = 5_000_000L
        assertEquals(SimklPace(now + 60_000, 20_000, true), SimklPace.worked(now).sooner(now + 60_000))
        // Less than that is left: no longer than it was.
        assertEquals(10_000L, SimklPace.worked(now).sooner(now + SimklPace.BETWEEN_MS - 10_000).wait)
        val refused = SimklPace.failed(now, 600_000)
        assertEquals(refused, refused.sooner(now + 1))
        assertEquals(60_000L, SimklPace.failed(now, null).wait)
        assertEquals(60_000L, SimklPace.failed(now, 5_000).wait)
        assertEquals(86_400_000L, SimklPace.failed(now, Long.MAX_VALUE / 2).wait)
        assertEquals(refused, SimklPace.of(refused.text()))
        for (bad in listOf(null, "", "1 2", "a b c", "1 2 3 4")) assertEquals(SimklPace.NONE, SimklPace.of(bad))
    }

    // ---- Paused plays ----

    @Test fun pausedPlaysAreAskedForOnlyWhenSimklSaysTheyMoved() = runBlocking {
        val simkl = Simkl().also { library(it) }
        simkl.paused = JSONArray("""[{"progress":40,"movie":{"title":"A\nb","ids":{"imdb":"tt1"},"runtime":100}}]""")
        simkl.moved("movies", "playback")
        val look = lookOf(simkl)
        look.copy()
        simkl.taken()
        val first = look.playback()
        assertEquals(simkl.paused.toString(), first)
        repeat(5) { assertEquals(first, look.playback()) }
        assertEquals(first, lookOf(simkl).playback())
        assertEquals(listOf("sync/playback"), simkl.taken())
        simkl.paused = JSONArray()
        simkl.clock++
        simkl.moved("movies", "playback")
        later(15)
        look.copy()
        assertEquals("[]", look.playback())
        assertEquals("[]", look.playback())
        assertEquals(listOf("sync/activities", "sync/playback"), simkl.taken())
    }

    // ---- Several profiles ----

    @Test fun aLookThatEndsAfterAnotherProfileWasOpenedIsKeptForItsOwn() = runBlocking {
        val one = Simkl().also { library(it, seed = 1) }
        val two = Simkl().also { library(it, seed = 2, count = 50) }
        val first = lookOf(one, "one")
        val gate = CompletableDeferred<Unit>()
        one.gate = gate
        one.gateAt = "/anime"
        val asking = async(Dispatchers.Default) { first.copy().rows.size }
        while (one.asked.size < 3) delay(5)
        first.rest()
        val second = lookOf(two, "two")
        assertEquals(50, second.copy().rows.size)
        gate.complete(Unit)
        assertEquals(400, asking.await())
        first.rest()
        assertEquals(50, lookOf(two, "two").copy().rows.size)
        assertEquals(400, first.copy().rows.size)
        assertEquals(4, one.asked.size)
        assertEquals(4, two.asked.size)
    }

    @Test fun nothingStaysOfAnAccountThatWasDisconnected() = runBlocking {
        val simkl = Simkl().also { library(it) }
        val look = lookOf(simkl)
        look.copy()
        look.playback()
        simkl.move(simkl.titles[1], "dropped")
        later(15)
        val gate = CompletableDeferred<Unit>()
        simkl.gate = gate
        simkl.gateAt = "date_from"
        val asking = async(Dispatchers.Default) { runCatching { look.copy() } }
        while (simkl.asked.size < 6) delay(5)
        look.forget()
        remembered.clear()
        gate.complete(Unit)
        assertTrue(asking.await().isFailure)
        assertTrue(runCatching { look.copy() }.isFailure)
        assertEquals(emptyList<String>(), folder.list()!!.toList())
        assertTrue(remembered.isEmpty())
    }

    // ---- The file ----

    @Test fun episodesInShort() {
        val seasons = mapOf(0 to listOf(3), 1 to (1..10) + 12, 2 to listOf(2, 1, 3, 3))
        val text = SimklEpisodes.write(seasons)
        assertEquals("0:3;1:1-10,12;2:1-3", text)
        val back = ArrayList<String>()
        SimklEpisodes.each(text) { back += it }
        assertEquals(seasons.flatMap { (s, e) -> e.distinct().sorted().map { "$s:$it" } }, back)
        assertEquals("", SimklEpisodes.write(mapOf(1 to emptyList())))
        SimklEpisodes.each("") { error("nothing to give") }
    }

    @Test fun aLargeLibrary() = runBlocking {
        val simkl = Simkl()
        repeat(5_000) { i ->
            val kind = if (i % 10 < 5) "movies" else if (i % 10 < 9) "shows" else "anime"
            simkl.put(Title(kind, i + 1L, SimklCopy.lists(kind)[i % 3], "Made-up title number $i", imdb = "tt%07d".format(i), mal = "$i", tvdb = "$i", poster = "12/1234567890$i", runtime = 45,
                seasons = if (kind == "movies") emptyMap() else (1..5).associateWith { (1..20).toList() }, added = 1, watched = 2))
        }
        val answers = SimklCopy.KINDS.associateWith { simkl.answer("sync/all-items/$it?extended=full&include_all_episodes=yes") }
        fun used(): Long { repeat(3) { System.gc(); Thread.sleep(30) }; return Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } }
        fun <T> timed(name: String, work: () -> T): T { val t = System.nanoTime(); return work().also { println("5,000 titles, $name: ${(System.nanoTime() - t) / 1_000_000} ms") } }
        val before = used()
        val rows = ArrayList<SimklRow>()
        timed("read ${answers.values.sumOf { it.length } / 1024} KB of answers") { answers.forEach { (_, text) -> SimklAnswer.rows(StringReader(text)) { k, row -> SimklRow.of(k, row)?.let(rows::add) } } }
        val copy = SimklCopy.of(rows, SimklTimes.of(simkl.activities().toString()))
        println("5,000 titles, in memory: ${(used() - before) / 1024} KB")
        val file = File(folder, "large.txt")
        timed("write") { file.bufferedWriter().use(copy::write) }
        println("5,000 titles, file: ${file.length() / 1024} KB")
        val back = timed("read the file") { file.useLines { SimklCopy.read(it) } }
        assertNotNull(back)
        assertEquals(copy.rows, back!!.rows)
        timed("one list") { copy.cards("plantowatch", "imdb") }
        timed("the watched marks") { assertTrue(copy.watched().size > 200_000) }
        timed("one change") { assertEquals(5_000, copy.with(listOf(copy.rows[4_000].copy(status = "hold"))).rows.size) }
        assertTrue(file.length() < 1_500_000)
    }
}
