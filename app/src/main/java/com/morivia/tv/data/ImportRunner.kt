package com.morivia.tv.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the connected services bring into the profile (389), read only from them and never sent back to any of them:
 * the titles on their lists into the Library ([LibraryImport]), their positions into Continue Watching, and Hours
 * watched ([HoursTally]). Since 390 each is copied ONCE per profile and service, with a mark on the account (or on this
 * TV for a guest), so no TV copies it again; a read that fails leaves no mark and is tried at a later sync, and a new
 * connection after a disconnect copies once more. After the copy only Morivia counts. One piece at a time. With an account, the brought-in keys and the hours go to
 * the account too (sync_tally_*), so every TV of the account counts the same and a title taken out stays out; a guest
 * keeps them on this TV only. An account function that is missing or refuses makes this TV count on its own until the
 * next sync; nothing is asked again in a loop.
 */
class ImportRunner(
    private val context: Context,
    private val history: HistoryStore,
    private val account: AccountStore,
    private val sync: () -> AccountSync,
    private val activeId: () -> String?,
    private val signedIn: () -> Boolean,
    private val meta: suspend (String, String) -> MetaDetail?,
    /** Told when the hours changed, with the profile they belong to. */
    private val changed: (String) -> Unit,
) {
    private val lock = Mutex()
    private var profile: String? = null
    private var tally = HoursTally()
    /** Whether the account was read for this profile since it was opened (once per opening). */
    private var serverRead = false
    /** When it was last read, by the clock since the TV started. */
    private var readAt = -SAME_OPENING_MS - 1
    /** Whether that read worked, so the marks of the one-time copies are known (390). */
    private var serverHad = false
    /** The account's functions answered for this profile; false after one is missing or refused. */
    private var serverOk = true
    /** Titles whose details were asked for this time the app runs and had no length: not asked again until next start. */
    private val noLength = HashSet<String>()
    private var filling = false

    private fun file(id: String) = java.io.File(context.filesDir, "hours_tally_$id.json")

    /** Whole hours watched for [id], or null when nothing is counted for it yet. */
    fun hoursFor(id: String?): Int? = if (id != null && id == profile && (tally.minutes.isNotEmpty() || tally.counted.isNotEmpty())) tally.hours() else null

    /**
     * The account's hours for [id] while its loading screen shows (390): the account is read at once (not only when the
     * import starts after Home) and its hours join this TV's count. Null while nothing is counted on either.
     */
    suspend fun accountHours(id: String): Int? = lock.withLock {
        load(id)
        readServer(id)
        hoursFor(id)
    }

    /**
     * The profile was opened, the same one as before too, or the hourly round begins (395): the account is asked once
     * again, so hours watched on another device count here. Not when it was asked a moment ago for this very opening.
     */
    suspend fun open(id: String) = lock.withLock {
        load(id)
        if (android.os.SystemClock.elapsedRealtime() - readAt > SAME_OPENING_MS) {
            serverRead = false
            serverOk = true
        }
    }

    /** Whether hours counted here are not on the account yet (395). */
    fun hoursWait(id: String): Boolean =
        profile == id && (tally.unsent.isNotEmpty() || tally.importedUnsent.isNotEmpty() || tally.markersUnsent.isNotEmpty())

    /** At a fetch of the account: what could not be sent before is tried again; nothing is asked when nothing waits (395). */
    suspend fun sendAgain(id: String) = lock.withLock {
        if (profile != id || (tally.unsent.isEmpty() && tally.importedUnsent.isEmpty() && tally.markersUnsent.isEmpty())) return@withLock
        serverOk = true
        sendWaiting(id)
    }

    private suspend fun load(id: String) {
        if (profile == id) return
        profile = id
        serverRead = false
        serverHad = false
        serverOk = true
        tally = withContext(Dispatchers.IO) { HoursTally.fromJson(runCatching { file(id).readText() }.getOrNull()) }
        changed(id)
    }

    private suspend fun save(id: String) {
        val text = withContext(Dispatchers.Default) { tally.toJson() }
        withContext(Dispatchers.IO) {
            runCatching {
                val tmp = java.io.File(context.filesDir, "hours_tally_$id.json.tmp")
                tmp.writeText(text)
                tmp.renameTo(file(id))
            }
        }
    }

    fun deleteFor(id: String) {
        file(id).delete()
        if (profile == id) { profile = null; tally = HoursTally() }
        context.deleteSharedPreferences("morivia_importwait_$id")
    }

    // ---- When a service may be asked again ([ImportWait]) ----

    private fun waits(id: String) = context.getSharedPreferences("morivia_importwait_$id", Context.MODE_PRIVATE)
    private fun waitOf(id: String, what: String) = ImportWait.State.of(waits(id).getString(what, null))
    private fun setWait(id: String, what: String, state: ImportWait.State?) {
        waits(id).edit().apply { if (state == null) remove(what) else putString(what, state.text()) }.apply()
    }
    private fun minutesUntil(state: ImportWait.State) = ((state.until - System.currentTimeMillis()).coerceAtLeast(0) + 59_999) / 60_000

    // ---- The account's copy ----

    private fun number(id: String): Int? = if (signedIn()) sync().numberOf(id) else null

    private suspend fun serverGet(n: Int, kind: String): Map<String, Int?>? = try {
        val text = account.userRpc("sync_tally_get", JSONObject().put("p_profile_id", n).put("p_kind", kind))
        withContext(Dispatchers.Default) {
            val o = JSONObject(text)
            val map = HashMap<String, Int?>()
            o.keys().forEach { k -> map[k] = if (o.isNull(k)) null else o.optInt(k) }
            map
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        android.util.Log.w(TAG, "Tally not read ($kind): ${e.javaClass.simpleName} ${(e as? AccountException)?.code ?: ""}")
        null
    }

    /** Sends rows in parts of [CHUNK]; false when one part failed (the rest wait for the next sync). */
    private suspend fun serverAdd(n: Int, kind: String, rows: List<Pair<String, Int?>>): Boolean {
        for (part in rows.chunked(CHUNK)) {
            val device = sync().deviceId
            val body = withContext(Dispatchers.Default) {
                val array = JSONArray()
                part.forEach { (k, v) -> array.put(JSONObject().put("key", k).put("minutes", v ?: JSONObject.NULL)) }
                JSONObject().put("p_profile_id", n).put("p_kind", kind).put("p_rows", array).put("p_origin_client_id", device)
            }
            try {
                account.userRpc("sync_tally_add", body)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val full = (e.message.orEmpty() + (e as? AccountException)?.body.orEmpty()).contains("tally_full")
                if (full) tally.full = true
                android.util.Log.w(TAG, "Tally not sent ($kind): ${if (full) "full" else e.javaClass.simpleName}")
                serverOk = false
                return false
            }
        }
        return true
    }

    /** Reads the account once per opening: its hours and its brought-in keys and markers come in. */
    private suspend fun readServer(id: String) {
        if (serverRead) return
        val n = number(id) ?: return
        serverRead = true
        readAt = android.os.SystemClock.elapsedRealtime()
        val hours = serverGet(n, KIND_HOURS)
        val imported = if (hours != null) serverGet(n, KIND_IMPORTED) else null
        if (hours == null || imported == null) { serverOk = false; return }
        if (profile != id) return
        serverHad = true
        withContext(Dispatchers.Default) { tally.mergeServer(hours) }
        // The one-time copies and the disconnects that any TV of the account recorded (390).
        tally.once += imported.keys.filter { it.startsWith("#once:") }
        imported.keys.mapNotNull(HoursTally::againOf).forEach { (service, at) -> if (at > tally.round(service)) tally.again[service] = at }
        val markers = imported.keys.mapNotNull(HoursTally::markerService)
        // Another TV of the account counted that service fully: it is not counted again here.
        tally.counted += markers
        tally.markersUnsent -= markers.toSet()
        history.noteBroughtIn(id, imported.keys.filter { !it.startsWith("#") })
        // Titles taken out of Continue Watching on another TV stay out here too.
        history.noteRemovedFromContinue(id, imported.keys.mapNotNull(HoursTally::removedOf).toMap())
        save(id)
        changed(id)
    }

    /** Sends what waits: the hours first, then the brought-in keys, then the markers of services fully sent. */
    private suspend fun sendWaiting(id: String) {
        val n = number(id) ?: return
        if (!serverOk || tally.full) return
        val rows = tally.unsent.toList().map { it to tally.minutes[it] }
        if (rows.isNotEmpty()) {
            if (!serverAdd(n, KIND_HOURS, rows)) { save(id); return }
            tally.unsent -= rows.map { it.first }.toSet()
        }
        val keys = tally.importedUnsent.toList()
        if (keys.isNotEmpty()) {
            if (!serverAdd(n, KIND_IMPORTED, keys.map { it to 0 })) { save(id); return }
            tally.importedUnsent -= keys.toSet()
        }
        // A marker only once every key of its service is on the account.
        val markers = if (tally.unsent.isEmpty()) tally.markersUnsent.toList() else emptyList()
        if (markers.isNotEmpty() && serverAdd(n, KIND_IMPORTED, markers.map { HoursTally.marker(it) to 0 })) tally.markersUnsent -= markers.toSet()
        save(id)
    }

    // ---- Copied once (390) ----

    /**
     * Whether the marks of the one-time copies are known for [id]: with an account, once it was read; a guest keeps
     * them on this TV. Not known (the account could not be read), nothing is copied this time.
     */
    private suspend fun marksKnown(id: String): Boolean {
        if (!signedIn()) return true
        number(id) ?: return false
        readServer(id)
        return serverHad
    }

    /** [step] copied from [service] for [id]: marked here and, with an account, on it. */
    private fun markCopied(id: String, step: String, service: String) {
        val key = HoursTally.onceKey(step, service, tally.round(service))
        tally.once += key
        if (number(id) != null) tally.importedUnsent += key
    }

    /**
     * The positions of [service] into Continue Watching once (390), read by [read] only when not copied yet: newest
     * wins, finished titles and ones taken off Continue Watching stay out, and with an account they are kept on it
     * too. A read that fails copies nothing and leaves no mark.
     */
    suspend fun positionsOnce(service: String, read: suspend () -> List<WatchEntry>) {
        val id = activeId() ?: return
        lock.withLock {
            load(id)
            if (activeId() != id || !marksKnown(id) || tally.copied(HoursTally.STEP_POSITIONS, service)) return
            val found = try {
                read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w(TAG, "$service positions: not read (${ImportWait.reason(e)}), nothing copied")
                return
            }
            if (activeId() != id) return
            history.import(TrackHistory(emptySet(), found), toAccount = number(id) != null)
            markCopied(id, HoursTally.STEP_POSITIONS, service)
            android.util.Log.i(TAG, "$service positions: ${found.size} seen, copied once")
            save(id)
            sendWaiting(id)
        }
    }

    /** [service] was disconnected for the profile in use (390): a new connection copies once more, on every TV. */
    suspend fun disconnected(service: String) {
        val id = activeId() ?: return
        lock.withLock {
            load(id)
            if (activeId() != id) return
            val at = System.currentTimeMillis() / 1000
            tally.again[service] = maxOf(at, tally.round(service) + 1)
            if (number(id) != null) tally.importedUnsent += HoursTally.againKey(service, tally.round(service))
            setWait(id, "lib:$service", null)
            setWait(id, "hours:$service", null)
            save(id)
            sendWaiting(id)
        }
    }

    // ---- Library ----

    /**
     * The connected services' libraries into the profile's Library (389), in a fixed order: [reads] as given (Trakt,
     * Simkl, MDBList), each read whole; one that fails brings nothing this time and is read again at the next sync.
     * Only what the Library never had comes in. The account keeps at most [LibraryImport.LIMIT] titles a profile, so
     * no more than fit are added: what is in the Library already is never pushed out, then each service in turn, its
     * newest first. What does not fit is left out, counted, and kept as brought in, so no TV tries it again by itself.
     * One run at a time; a run asked for while one goes is not repeated. Returns how many titles came in.
     */
    suspend fun libraries(reads: List<Pair<String, suspend () -> ServiceLibrary>>): Int {
        if (reads.isEmpty() || importing) return 0
        importing = true
        try {
            val id = activeId() ?: return 0
            // With an account the Library must have been taken from it first, so a title removed there is known: waits
            // for that a while (the account is read as the profile opens); without it, nothing this time.
            var waited = 0L
            while (signedIn() && !history.libraryJoinedAccount && waited < JOIN_WAIT_MS) {
                delay(JOIN_STEP_MS)
                waited += JOIN_STEP_MS
                if (activeId() != id) return 0
            }
            if (signedIn() && !history.libraryJoinedAccount) return 0
            // Each service's library is copied once (390): one copied already is not read at all.
            val notCopied = lock.withLock {
                load(id)
                if (activeId() != id || !marksKnown(id)) null
                else reads.filter { (service, _) -> !tally.copied(HoursTally.STEP_LIBRARY, service) }
            } ?: return 0
            val now = System.currentTimeMillis()
            val due = notCopied.filter { (service, _) ->
                val wait = waitOf(id, "lib:$service")
                ImportWait.mayAsk(wait, now).also { if (!it && wait.failures > 0) android.util.Log.i(TAG, "$service library: waiting after ${wait.failures} failed tries, next try in ${minutesUntil(wait)} min") }
            }
            if (due.isEmpty()) return 0
            android.util.Log.i(TAG, "Library import: reading ${due.size} services")
            // Each service whole or not at all: any failed or not understood answer gives nothing from it this time.
            val found = due.mapNotNull { (service, read) ->
                try {
                    (service to read()).also { setWait(id, "lib:$service", ImportWait.worked(System.currentTimeMillis(), ImportWait.againAfter(service))) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val next = ImportWait.failed(waitOf(id, "lib:$service"), System.currentTimeMillis(), ImportWait.retryAfterMs(e))
                    setWait(id, "lib:$service", next)
                    android.util.Log.w(TAG, "$service library: not read (${ImportWait.reason(e)}), nothing taken; next try in ${minutesUntil(next)} min")
                    null
                }
            }
            if (found.isEmpty()) return 0
            return lock.withLock {
                load(id)
                if (activeId() != id) return@withLock 0
                readServer(id)
                val fit = withContext(Dispatchers.Default) {
                    LibraryImport.fit(found, history.libraryKeys(), history.broughtInKeys(), history.library.map { it.addedAt }, history.libraryRoom())
                }
                val added = history.addImported(id, fit.added)
                // Value-free, for a round on a real account: counts and the result only.
                val leftOutBy = fit.leftOut.values.groupingBy { it }.eachCount()
                found.forEach { (service, read) ->
                    android.util.Log.i(
                        TAG,
                        "$service library: ${read.requests} requests, ${read.titles.size} seen, ${fit.addedBy[service] ?: 0} brought in, " +
                            "${leftOutBy[service] ?: 0} left out (Library full), ${read.skipped} without id: read",
                    )
                }
                if (added.isNotEmpty()) android.util.Log.i(TAG, "${added.size} titles brought into the Library")
                if (fit.leftOut.isNotEmpty()) {
                    // Full: kept as brought in, so they never come in by themselves later, here or on another TV.
                    history.noteBroughtIn(id, fit.leftOut.keys)
                    fit.leftOut.values.groupingBy { it }.eachCount().forEach { (service, n) -> tally.leftOut[service] = (tally.leftOut[service] ?: 0) + n }
                    android.util.Log.i(TAG, "Library full: ${fit.leftOut.size} titles left out")
                }
                if (number(id) != null) tally.importedUnsent += added + fit.leftOut.keys
                // After the keys, so the account has every title before the mark that the copy is done.
                found.forEach { (service, _) -> markCopied(id, HoursTally.STEP_LIBRARY, service) }
                save(id)
                changed(id)
                sendWaiting(id)
                added.size
            }
        } finally {
            importing = false
        }
    }
    private var importing = false

    /** How many titles of [id]'s services did not fit in its Library, all services together; 0 when none. */
    fun leftOutFor(id: String?): Int = if (id != null && id == profile) tally.leftOut.values.sum() else 0

    // ---- Hours ----

    /**
     * The start of Hours watched for each connected service not yet counted (here or on another TV of the account),
     * and Morivia's own history; then lengths are looked up for what waits, a few at a time, and everything is sent.
     */
    suspend fun hours(services: Map<String, suspend () -> Map<String, Int?>>) {
        val id = activeId() ?: return
        lock.withLock {
            load(id)
            if (activeId() != id) return
            if (!marksKnown(id)) return
            for ((service, read) in services) {
                if (tally.copied(HoursTally.STEP_HOURS, service)) continue
                val wait = waitOf(id, "hours:$service")
                if (!ImportWait.mayAsk(wait, System.currentTimeMillis())) {
                    android.util.Log.i(TAG, "$service watched: waiting after ${wait.failures} failed tries, next try in ${minutesUntil(wait)} min")
                    continue
                }
                val found = try {
                    read()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Nothing counted and no marker: the service's start is taken whole later, never in part.
                    val next = ImportWait.failed(wait, System.currentTimeMillis(), ImportWait.retryAfterMs(e))
                    setWait(id, "hours:$service", next)
                    android.util.Log.w(TAG, "$service watched: not read (${ImportWait.reason(e)}), nothing counted; next try in ${minutesUntil(next)} min")
                    continue
                }
                setWait(id, "hours:$service", null)
                if (activeId() != id) return
                val n = withContext(Dispatchers.Default) { tally.addStart(found) }
                // Round 0 keeps the 389 mark; a later round (a new connection) gets its own.
                if (tally.round(service) == 0L) {
                    tally.counted += service
                    if (number(id) != null) tally.markersUnsent += service
                } else {
                    markCopied(id, HoursTally.STEP_HOURS, service)
                }
                android.util.Log.i(TAG, "$service: ${found.size} watched, $n new or filled in Hours watched")
            }
            save(id)
            changed(id)
            sendWaiting(id)
        }
        fill(id)
    }

    /** Played to the end in Morivia (never a mark set by hand): counts once. */
    /** A title was taken out of Continue Watching here: the account keeps it, for the other TVs (389). */
    suspend fun removedFromContinue(titleId: String, at: Long) {
        val id = activeId() ?: return
        val key = HoursTally.removedKey(titleId, at)
        if (key.length > 80) return
        lock.withLock {
            load(id)
            if (activeId() != id || number(id) == null) return
            tally.importedUnsent += key
            save(id)
            sendWaiting(id)
        }
    }

    suspend fun played(key: String, minutes: Int?) {
        val id = activeId() ?: return
        lock.withLock {
            load(id)
            if (activeId() != id || !tally.played(key, minutes)) return
            save(id)
            changed(id)
            sendWaiting(id)
        }
        if (minutes == null) fill(id, force = true)
    }

    /**
     * Lengths for the keys that wait, from the add-ons' details: one title per film, one per series for all its
     * episodes; [AT_ONCE] at a time with a pause, so Home never waits for it. A title without a length is not guessed.
     */
    private suspend fun fill(id: String, force: Boolean = false) {
        if (filling) return
        // Titles that had no length are looked up again only after a growing pause, never at every start.
        val wait = waitOf(id, "len")
        if (!force && !ImportWait.mayAsk(wait, System.currentTimeMillis())) return
        filling = true
        var missing = false
        val started = android.os.SystemClock.uptimeMillis()
        var filled = 0
        // When each lookup went out, for the log: how many, and the most in any ten seconds.
        val asked = ArrayList<Long>()
        try {
            val titles = lock.withLock {
                if (profile != id) return
                tally.waiting().groupBy { HoursTally.titleOf(it).first }.filterKeys { it !in noLength }
            }
            if (titles.isEmpty()) return
            android.util.Log.i(TAG, "Looking up lengths for ${titles.values.sumOf { it.size }} keys of ${titles.size} titles")
            for (batch in titles.entries.chunked(AT_ONCE)) {
                if (activeId() != id) return
                val found = coroutineScope {
                    batch.map { (title, keys) ->
                        async {
                            val episode = HoursTally.titleOf(keys.first()).second
                            asked += android.os.SystemClock.uptimeMillis()
                            val detail = runCatching { meta(if (episode) "series" else "movie", title) }.getOrNull()
                            title to keys.mapNotNull { key -> lengthOf(detail, key, episode)?.let { key to it } }
                        }
                    }.awaitAll()
                }
                lock.withLock {
                    if (profile != id) return
                    found.forEach { (title, lengths) ->
                        if (lengths.isEmpty()) { noLength += title; missing = true }
                        lengths.forEach { (key, m) -> if (tally.fill(key, m)) filled++ }
                    }
                    changed(id)
                }
                delay(PAUSE_MS)
            }
        } finally {
            filling = false
            if (asked.isNotEmpty()) setWait(id, "len", if (missing) ImportWait.failed(wait, System.currentTimeMillis(), null) else null)
            lock.withLock {
                if (profile == id) {
                    save(id)
                    sendWaiting(id)
                }
            }
            if (asked.isNotEmpty()) {
                val busiest = asked.maxOf { t -> asked.count { it in t until t + 10_000 } }
                android.util.Log.i(TAG, "Lengths found for $filled keys in ${android.os.SystemClock.uptimeMillis() - started} ms: ${asked.size} lookups, $AT_ONCE at a time, at most $busiest in 10 s")
            }
        }
    }

    private fun lengthOf(detail: MetaDetail?, key: String, episode: Boolean): Int? {
        detail ?: return null
        val series = detail.runtime?.let(::minutesOf)
        if (!episode) return series
        val parts = key.split(':')
        val season = parts[parts.size - 2].toIntOrNull()
        val number = parts[parts.size - 1].toIntOrNull()
        val video = detail.videos.firstOrNull { it.season == season && it.episode == number }
        return video?.runtime?.takeIf { it > 0 } ?: series
    }

    companion object {
        const val KIND_HOURS = "hours"
        const val KIND_IMPORTED = "imported"
        /** The account takes at most this many rows a call. */
        const val CHUNK = 2_000
        const val AT_ONCE = 4
        const val PAUSE_MS = 300L
        /** A read this recent belongs to the opening under way (the first page's hours are read before the rest). */
        const val SAME_OPENING_MS = 5_000L
        private const val JOIN_WAIT_MS = 60_000L
        private const val JOIN_STEP_MS = 500L
        private const val TAG = "MoriviaImport"
    }
}
