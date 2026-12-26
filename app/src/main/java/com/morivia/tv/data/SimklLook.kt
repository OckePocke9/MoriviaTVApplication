package com.morivia.tv.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** What the look needs from Simkl, for one profile's account; a refusal comes as [ServiceRefused] or [SimklTooMuch]. */
internal interface SimklCalls {
    suspend fun text(path: String): String

    /** Hands over each title of an answer with the sort it came under, as it arrives. */
    suspend fun rows(path: String, take: (String, JSONObject) -> Unit)
}

/** Simkl will not send so much in one answer ("max_items"): it is asked for in smaller parts. */
internal class SimklTooMuch : Exception("max_items")

/**
 * When Simkl may be asked again by itself (396): [wait] after the look at [at]. By the clock on the wall, so it holds over
 * a restart; a clock that was set back never holds a look up.
 */
internal data class SimklPace(val at: Long, val wait: Long, val worked: Boolean) {
    fun over(now: Long) = now < at || now - at >= wait

    /** After something was changed at Simkl from here: sooner, but never against a wait Simkl itself asked for. */
    fun sooner(now: Long): SimklPace = when {
        !worked || over(now) -> this
        else -> SimklPace(now, minOf(AFTER_CHANGE_MS, wait - (now - at)), true)
    }

    fun text() = "$at $wait ${if (worked) 1 else 0}"

    companion object {
        const val BETWEEN_MS = 15 * 60_000L
        const val AFTER_CHANGE_MS = 20_000L
        const val AFTER_FAILURE_MS = 60_000L
        private const val MOST_MS = 24 * 3_600_000L

        /** Nothing was asked yet. */
        val NONE = SimklPace(0, 0, true)

        fun worked(now: Long) = SimklPace(now, BETWEEN_MS, true)

        fun failed(now: Long, retryAfterMs: Long?) = SimklPace(now, maxOf(AFTER_FAILURE_MS, retryAfterMs ?: 0L).coerceAtMost(MOST_MS), false)

        fun of(text: String?): SimklPace {
            val parts = text?.split(' ')?.map { it.toLongOrNull() ?: return NONE } ?: return NONE
            return if (parts.size == 3) SimklPace(parts[0], parts[1], parts[2] == 1L) else NONE
        }
    }
}

/**
 * Keeps one profile's copy of its Simkl library (396), as Simkl asks of apps: its times are read first, the lists whole
 * only once, and after that only what changed. All readers share one look, at most one each [SimklPace.BETWEEN_MS] unless
 * the viewer asks for it. A look that fails changes nothing; the copy stands and Simkl is left alone for a while. The copy
 * and the times it belongs to are one file, so neither is ever kept without the other.
 */
internal class SimklLook(
    private val scope: CoroutineScope,
    private val calls: SimklCalls,
    private val folder: File,
    private val id: String,
    private val recall: () -> String?,
    private val remember: (String) -> Unit,
    private val log: (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val guard = Any()
    private val disk = Mutex()
    private val plays = Mutex()

    // All of these are read and changed under [guard] only.
    private var copy: SimklCopy? = null
    private var fileRead = false
    private var unsaved = false
    private var closed = false
    private var pace: SimklPace? = null
    private var going: Deferred<Throwable?>? = null
    private var looks = 0
    private var failure: Throwable? = null
    private var looking = false
    /** What this TV changed at Simkl while a look was under way: done once more on what that look brings. */
    private val during = ArrayList<(SimklCopy) -> SimklCopy>()
    private var soonAfter = false

    /** When Simkl last answered a whole look, since the app was started; 0 when it has not. */
    @Volatile var lookedAt = 0L
        private set

    /** How many calls were made to Simkl from here since the app was started. */
    @Volatile var asked = 0
        private set

    /**
     * The copy, after a look when one is due; with [atOnce] after a look in any case. Asked while a look is under way it
     * waits for that one. Fails when there is no copy and none can be had, and with [atOnce] when the look failed.
     */
    suspend fun copy(atOnce: Boolean = false): SimklCopy = withContext(Dispatchers.IO) {
        val seen = synchronized(guard) { looks }
        val had = kept()
        val pace = paceNow()
        val time = now()
        if (atOnce || had == null || pace.over(time)) {
            // Simkl refused or could not be reached a moment ago: it is left alone, also when the viewer asks.
            val failed = if (!pace.worked && !pace.over(time) && !isGoing()) synchronized(guard) { failure } ?: IllegalStateException("asked again later") else look(seen)
            if (failed != null && (atOnce || had == null)) throw failed
        }
        kept() ?: error("not connected")
    }

    private fun isGoing() = synchronized(guard) { going?.isCompleted == false }

    /** One look for everyone who asks: a look begun or ended since [seen] was counted is theirs too. */
    private suspend fun look(seen: Int): Throwable? {
        val job = synchronized(guard) {
            if (looks != seen) return failure
            going?.takeIf { !it.isCompleted } ?: scope.async(Dispatchers.IO, CoroutineStart.LAZY) { lookNow() }.also { going = it }
        }
        // In the app's own scope: a page that closes meanwhile does not break the look off, and it is not begun again.
        return job.await()
    }

    private suspend fun lookNow(): Throwable? {
        synchronized(guard) { looking = true; during.clear(); soonAfter = false }
        val before = asked
        var failed: Throwable? = null
        try {
            val had = kept()
            val times = SimklTimes.of(text("sync/activities"))
            val change: (SimklCopy?) -> SimklCopy = when {
                had == null -> whole(times)
                // Nothing at all happened since; also what an account where nothing ever happened answers.
                times.all == had.times.all -> { copy -> copy ?: had }
                had.times.all.isEmpty() -> whole(times)
                else -> try { changes(had.times, times) } catch (e: SimklTooMuch) { whole(times) }
            }
            val fresh = synchronized(guard) {
                if (closed) error("not connected")
                val old = copy
                var new = change(old)
                if (new !== old) during.forEach { new = it(new) }
                copy = new
                if (new !== old) unsaved = true
                new !== old
            }
            lookedAt = now()
            if (fresh) save()
            log("looked: ${asked - before} calls")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = e
            log("not read (${ImportWait.reason(e)}), ${asked - before} calls")
        }
        synchronized(guard) {
            looking = false
            looks++
            failure = failed
            val next = if (failed == null) SimklPace.worked(now()) else SimklPace.failed(now(), ImportWait.retryAfterMs(failed))
            setPace(if (soonAfter) next.sooner(now()) else next)
        }
        return failed
    }

    /** All lists anew, one sort after another. */
    private suspend fun whole(times: SimklTimes): (SimklCopy?) -> SimklCopy {
        val rows = ArrayList<SimklRow>()
        for (kind in listOf(SimklCopy.SHOWS, SimklCopy.MOVIES, SimklCopy.ANIME)) rows += list(kind)
        val copy = SimklCopy.of(rows, times)
        return { copy }
    }

    /** One sort of title whole; in parts by list when that is too much for one answer. */
    private suspend fun list(kind: String): List<SimklRow> = try {
        titles("sync/all-items/$kind?$EVERY_EPISODE")
    } catch (e: SimklTooMuch) {
        SimklCopy.lists(kind).flatMap { status ->
            try {
                titles("sync/all-items/$kind/$status?$EVERY_EPISODE")
            } catch (e: SimklTooMuch) {
                // Only the episodes really marked, not a row made up for every one of a series marked as a whole.
                titles("sync/all-items/$kind/$status?$MARKED_EPISODES")
            }
        }
    }

    /** Only what changed between [before] and [times]. */
    private suspend fun changes(before: SimklTimes, times: SimklTimes): (SimklCopy?) -> SimklCopy {
        val moved = times.listsMoved(before)
        val changed = if (moved) titles("sync/all-items?date_from=${java.net.URLEncoder.encode(before.all, "UTF-8")}&$EVERY_EPISODE") else emptyList()
        val left = if (times.removedMoved(before)) {
            val ids = HashSet<Long>()
            rows("sync/all-items?extended=simkl_ids_only") { _, row ->
                SimklRow.idOf((row.optJSONObject("movie") ?: row.optJSONObject("show"))?.optJSONObject("ids")).takeIf { it > 0 }?.let(ids::add)
            }
            // Nothing left at all: seldom so, and then the lists themselves say it.
            if (ids.isEmpty()) return whole(times)
            ids
        } else {
            null
        }
        return { copy ->
            var new = copy ?: error("not connected")
            if (moved) new = new.with(changed)
            if (left != null) new = new.only(left)
            new.asOf(times)
        }
    }

    private suspend fun titles(path: String): List<SimklRow> {
        val found = ArrayList<SimklRow>()
        rows(path) { kind, row -> SimklRow.of(kind, row)?.let(found::add) }
        return found
    }

    private suspend fun rows(path: String, take: (String, JSONObject) -> Unit) {
        mayAsk()
        calls.rows(path, take)
    }

    private suspend fun text(path: String): String {
        mayAsk()
        return calls.text(path)
    }

    private fun mayAsk() {
        if (synchronized(guard) { closed }) error("not connected")
        asked++
    }

    /** Simkl has said yes to a change made here: the copy follows at once, and the next look may come soon. */
    suspend fun changed(change: (SimklCopy) -> SimklCopy) = withContext(Dispatchers.IO) {
        kept()
        val fresh = synchronized(guard) {
            if (looking) during += change
            val old = copy
            copy = old?.let(change)
            (copy !== old).also { if (it) unsaved = true }
        }
        if (fresh) save()
        soon()
    }

    /** Something was changed at Simkl from here: the next one who asks may have a look after a moment. */
    fun soon() = synchronized(guard) {
        if (looking) soonAfter = true
        setPace(paceNow().sooner(now()))
    }

    /** The paused plays as Simkl last gave them; asked for again only when Simkl says that they have changed. */
    suspend fun playback(): String = withContext(Dispatchers.IO) {
        plays.withLock {
            val key = kept()?.times?.playback
            if (key != null) {
                runCatching { playsFile.readText() }.getOrNull()?.takeIf { it.startsWith("$PLAYS_FORM$key\n") }?.let { return@withLock it.substringAfter('\n') }
            }
            val pace = paceNow()
            if (!pace.worked && !pace.over(now())) error("asked again later")
            val text = try {
                text("sync/playback")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is ServiceRefused) synchronized(guard) { failure = e; setPace(SimklPace.failed(now(), ImportWait.retryAfterMs(e))) }
                throw e
            }
            // Only an answer that is what it should be is kept; anything else is asked for again next time.
            if (key != null && runCatching { org.json.JSONArray(text) }.isSuccess) runCatching { put(playsFile) { it.append(PLAYS_FORM).append(key).append('\n').append(text) } }
            text
        }
    }

    /** Another profile is open: the copy stays in its file only. */
    fun rest() = synchronized(guard) {
        if (!looking && !unsaved) { copy = null; fileRead = false }
    }

    /** The account was disconnected or the profile deleted: nothing of it stays, and a look under way leaves nothing. */
    fun forget() {
        synchronized(guard) { closed = true; copy = null; fileRead = true; unsaved = false }
        delete(folder, id)
    }

    private fun paceNow(): SimklPace = synchronized(guard) { pace ?: SimklPace.of(recall()).also { pace = it } }

    private fun setPace(next: SimklPace) = synchronized(guard) {
        if (next != pace && !closed) remember(next.text())
        pace = next
    }

    // ---- The files ----

    private val file = File(folder, copyName(id))
    private val playsFile = File(folder, playsName(id))

    /** The copy in memory, else from its file; null when there is none that can be read whole. */
    private suspend fun kept(): SimklCopy? {
        synchronized(guard) { if (fileRead) return copy }
        return disk.withLock {
            synchronized(guard) { if (fileRead) return@withLock copy }
            val read = runCatching { if (file.exists()) file.useLines { SimklCopy.read(it) } else null }.getOrNull()
            synchronized(guard) {
                if (!fileRead) { fileRead = true; copy = read }
                copy
            }
        }
    }

    /** The newest copy into its file. One that cannot be written stays in memory and is tried again at the next change. */
    private suspend fun save() = disk.withLock {
        val new = synchronized(guard) { copy } ?: return@withLock
        val done = runCatching { put(file) { new.write(it) } }.isSuccess
        synchronized(guard) { if (done && copy === new) unsaved = false }
    }

    /** Written beside and then renamed, so a cut-off write never harms what is there; not at all once forgotten. */
    private fun put(target: File, write: (Appendable) -> Unit) {
        val temp = File(target.path + ".tmp")
        try {
            temp.bufferedWriter().use(write)
            synchronized(guard) {
                if (!closed && !temp.renameTo(target)) {
                    target.delete()
                    if (!temp.renameTo(target)) throw java.io.IOException("not renamed")
                }
            }
        } finally {
            temp.delete()
        }
    }

    companion object {
        private const val EVERY_EPISODE = "extended=full&include_all_episodes=yes"
        private const val MARKED_EPISODES = "extended=full&include_all_episodes=original"
        private const val PLAYS_FORM = "morivia-simkl-plays 1 "

        private fun copyName(id: String) = "simkl_library_$id.txt"
        private fun playsName(id: String) = "simkl_plays_$id.txt"

        /** Everything kept here of the profile [id]'s Simkl account. */
        fun delete(folder: File, id: String) {
            for (name in listOf(copyName(id), playsName(id))) {
                File(folder, name).delete()
                File(folder, "$name.tmp").delete()
            }
        }
    }
}

/**
 * Reads Simkl's lists as they arrive, {"movies": […], "shows": […], "anime": […]}, one title at a time, so a library of
 * thousands never sits in memory as text. An answer that breaks off or is something else (a web page) fails.
 */
internal object SimklAnswer {
    fun rows(input: java.io.Reader, take: (String, JSONObject) -> Unit) {
        val pieces = Pieces(input)
        when (pieces.next()) {
            // Simkl's ways to say that there is nothing: no text at all, "null", "[]" or "{}".
            null -> return
            '[' -> { pieces.take(); if (pieces.take() != ']') notUnderstood(); return }
            '{' -> pieces.take()
            else -> { if (pieces.value() != "null") notUnderstood(); return }
        }
        if (pieces.next() == '}') return
        do {
            val name = pieces.value().removeSurrounding("\"")
            if (pieces.take() != ':') notUnderstood()
            if (name in SimklCopy.KINDS && pieces.next() == '[') {
                pieces.take()
                if (pieces.next() == ']') pieces.take() else do {
                    val row = pieces.value()
                    if (row.startsWith("{")) take(name, JSONObject(row))
                } while (pieces.more(']'))
            } else {
                pieces.value()
                if (name == "error") notUnderstood()
            }
        } while (pieces.more('}'))
    }

    private fun notUnderstood(): Nothing = error("not understood")

    /** The answer, value by value. */
    private class Pieces(private val input: java.io.Reader) {
        private val buffer = CharArray(8_192)
        private var at = 0
        private var end = 0
        private val text = StringBuilder()

        private fun peek(): Char? {
            if (at >= end) {
                at = 0
                end = input.read(buffer)
                if (end <= 0) { end = 0; return null }
            }
            return buffer[at]
        }

        /** The next sign that is not a space, still to be taken; null at the end. */
        fun next(): Char? {
            while (true) {
                val c = peek() ?: return null
                if (c > ' ' && c != '\uFEFF') return c
                at++
            }
        }

        fun take(): Char = (next() ?: notUnderstood()).also { at++ }

        /** After a value: true when another follows, false at [close]. */
        fun more(close: Char): Boolean = when (take()) {
            ',' -> true
            close -> false
            else -> notUnderstood()
        }

        /** One whole value as text. */
        fun value(): String {
            text.setLength(0)
            var depth = 0
            var quoted = false
            next() ?: notUnderstood()
            while (true) {
                val c = peek() ?: if (depth == 0 && !quoted && text.isNotEmpty()) break else notUnderstood()
                if (quoted) {
                    text.append(c)
                    at++
                    if (c == '\\') { text.append(peek() ?: notUnderstood()); at++ }
                    if (c == '"') { quoted = false; if (depth == 0) break }
                    continue
                }
                if (depth == 0 && (c == ',' || c == ':' || c == ']' || c == '}' || c <= ' ')) break
                text.append(c)
                at++
                when (c) {
                    '"' -> quoted = true
                    '{', '[' -> depth++
                    '}', ']' -> if (--depth == 0) break
                }
            }
            if (text.isEmpty()) notUnderstood()
            return text.toString()
        }
    }
}
