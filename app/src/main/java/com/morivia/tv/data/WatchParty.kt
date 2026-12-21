package com.morivia.tv.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.abs

/** Someone in the party. */
data class PartyMember(val id: String, val name: String, val host: Boolean)

/** A line said in the party. [mine] when this TV said it. */
data class PartyMessage(val id: Long, val name: String, val text: String, val mine: Boolean)

/**
 * What the party is watching. [name] is what the TV shows, [heading] the title alone, and [hint]
 * names the sharer's source so others can pick the same one.
 */
data class PartyTitle(
    val type: String,
    val titleId: String,
    val videoId: String,
    val name: String,
    val hint: String?,
    val heading: String = name,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
) {
    /** How the server tells whether two TVs are on the same film or episode. */
    val key: String get() = listOf(type.lowercase(), titleId, season?.toString().orEmpty(), episode?.toString().orEmpty()).joinToString("|")
}

/** Where someone in control was: [positionMs] was true at server time [at]. */
data class PartySync(val videoId: String, val playing: Boolean, val positionMs: Long, val at: Long, val rate: Float, val seq: Long)

/** Why the party could not be reached, or ended. */
enum class PartyProblem { NOT_FOUND, FULL, ENDED, REMOVED, BUSY, UNAVAILABLE, BAD_CODE, NETWORK }

/**
 * Watching together through the account server's watch party functions. The TV asks for the
 * party's state every few seconds and sends its own plays, pauses and seeks when it leads.
 */
class WatchParty(context: Context, private val account: AccountStore, private val scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("morivia_party", Context.MODE_PRIVATE)

    /** False once the server says watch party is switched off. */
    var enabled by mutableStateOf(true)
        private set
    val available: Boolean get() = account.signedIn && enabled

    var code by mutableStateOf<String?>(null)
        private set
    var connected by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var isHost by mutableStateOf(false)
        private set

    /** Whether the server lets everyone play, pause and seek for the party, not only the host. */
    var everyone by mutableStateOf(false)
        private set

    /** The host's source is named to the others, so they can use the same one. */
    // On unless the viewer turns it off: everyone in the party starts the very source the host plays.
    var shareStream by mutableStateOf(prefs.getBoolean("share_stream", true))
        private set
    var members by mutableStateOf<List<PartyMember>>(emptyList())
        private set
    var title by mutableStateOf<PartyTitle?>(null)
        private set

    /** The newest position from someone else who is in control. */
    var latest by mutableStateOf<PartySync?>(null)
        private set

    /** True while this TV's own plays, pauses and seeks lead the party. */
    var driving by mutableStateOf(false)
        private set

    var myId by mutableStateOf("")
        private set

    /** Something to tell the viewer, once. */
    var problem by mutableStateOf<PartyProblem?>(null)

    /** What has been said in the party, oldest first. Empty while the server has no chat. */
    var messages by mutableStateOf<List<PartyMessage>>(emptyList())
        private set

    /** False when the server answers that it has no chat yet, so nothing is asked again. */
    var chat by mutableStateOf(true)
        private set

    /** A title the party moved to that has not been answered yet. */
    var invitation by mutableStateOf<PartyTitle?>(null)

    val canControl: Boolean get() = isHost || everyone

    private var partyId: String? = null
    private var poll: Job? = null
    private var publishing: Job? = null
    private var starting: Job? = null

    /** Server's clock minus this TV's. */
    private var offset = 0L

    /** The newest playback known, whoever sent it. */
    private var seq = 0L
    private var seqSender = ""
    private var sent: PartySync? = null

    private val deviceId: String by lazy {
        prefs.getString("device", null) ?: UUID.randomUUID().toString().also { prefs.edit { putString("device", it) } }
    }

    private fun serverNow() = System.currentTimeMillis() + offset

    /** Asks whether the server has watch party switched on. */
    suspend fun refresh() {
        if (!account.signedIn) return
        runCatching { account.userRpc("watch_party_enabled") }.onSuccess { enabled = it.trim() != "false" }
    }

    fun create(name: String, color: String, first: PartyTitle, playing: Boolean, positionMs: Long, rate: Float) {
        leave()
        starting = scope.launch {
            begin {
                val body = identity(name, color)
                    .put("p_media", media(first))
                    .put("p_playback", playback(1, playing, positionMs, rate, first))
                if (adopt(withProfile("watch_party_create", body))) {
                    title = first
                    invitation = null
                    latest = null
                    driving = true
                    seq = 1
                    seqSender = myId
                    sent = PartySync(first.videoId, playing, positionMs, serverNow(), rate, 1)
                    startPolling()
                }
            }
        }
    }

    /**
     * False when [typed] is not a party code. With [invite] false (joined from Settings) the party title is not
     * offered at once: the TV stays where it is, and "Watch" on the party page starts it.
     */
    fun join(typed: String, name: String, color: String, invite: Boolean = true): Boolean {
        val clean = typed.uppercase().filter { it in ALPHABET }
        if (clean.length != CODE_LENGTH) return false
        leave()
        starting = scope.launch {
            begin {
                if (!adopt(withProfile("watch_party_join", identity(name, color).put("p_code", clean)))) return@begin
                if (!invite) invitation = null
                // A party holds at most six people: the seventh leaves again straight away.
                if (members.size > MAX_MEMBERS) {
                    starting = null
                    send("watch_party_leave")
                    reset()
                    problem = PartyProblem.FULL
                } else {
                    startPolling()
                }
            }
        }
        return true
    }

    private suspend fun begin(block: suspend () -> Unit) {
        busy = true
        problem = null
        try {
            syncClock()
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = PartyProblem.NETWORK
        } finally {
            busy = false
        }
    }

    fun leave() {
        send("watch_party_leave")
        reset()
    }

    /** The host ends the party for everyone. */
    fun endForAll() {
        send(if (isHost) "watch_party_end" else "watch_party_leave")
        reset()
    }

    private fun send(name: String) {
        val id = partyId ?: return
        val body = JSONObject().put("p_party_id", id).put("p_device_id", deviceId)
        scope.launch { runCatching { account.userRpc(name, body) } }
    }

    /** Says something to the party; it shows for everyone at their next look. */
    fun say(text: String) {
        val id = partyId ?: return
        val said = text.trim().take(200)
        if (said.isEmpty()) return
        val body = JSONObject().put("p_party_id", id).put("p_device_id", deviceId).put("p_text", said)
        scope.launch {
            runCatching { account.userRpc("watch_party_say", body) }
                .onSuccess { readMessages(id) }
                .onFailure { if (noChat(it)) chat = false }
        }
    }

    private fun noChat(e: Throwable) = (e as? AccountException)?.code == 404

    private suspend fun readMessages(id: String) {
        val after = messages.lastOrNull()?.id ?: 0L
        val body = JSONObject().put("p_party_id", id).put("p_device_id", deviceId).put("p_after", after)
        val answer = try {
            JSONObject(account.userRpc("watch_party_messages", body))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A server without the chat answers that the function does not exist.
            if (noChat(e)) chat = false
            return
        }
        val list = answer.optJSONArray("messages") ?: return
        if (list.length() == 0 || partyId != id) return
        val fresh = (0 until list.length()).map { list.getJSONObject(it) }.map {
            PartyMessage(it.optLong("id"), it.optString("name"), it.optString("text"), it.optString("member_id") == myId)
        }
        // Saying something and the regular look can both answer at once; each line is kept once, in order.
        if (fresh.isNotEmpty()) messages = (messages + fresh).distinctBy { it.id }.sortedBy { it.id }.takeLast(KEEP_MESSAGES)
    }

    private fun reset() {
        starting?.cancel()
        poll?.cancel()
        publishing?.cancel()
        partyId = null
        code = null
        connected = false
        busy = false
        isHost = false
        everyone = false
        members = emptyList()
        messages = emptyList()
        title = null
        latest = null
        invitation = null
        driving = false
        myId = ""
        seq = 0
        seqSender = ""
        sent = null
    }

    fun changeShareStream(value: Boolean) {
        shareStream = value
        prefs.edit { putBoolean("share_stream", value) }
    }

    /** The host moves the party to a title; this TV then leads. */
    fun share(next: PartyTitle, playing: Boolean, positionMs: Long, rate: Float) {
        if (!isHost) return
        title = next
        invitation = null
        driving = true
        publish(next, playing, positionMs, rate, 0, withMedia = true)
    }

    /**
     * Sends where this TV is, when it is the one leading. [action] marks a press, which is sent
     * soon; otherwise only a TV that has fallen out of step with what it last sent says so.
     */
    fun sync(videoId: String, playing: Boolean, positionMs: Long, rate: Float, action: Boolean) {
        val now = title?.takeIf { it.videoId == videoId } ?: return
        if (!canControl || partyId == null) return
        if (action) driving = true
        if (!driving) return
        if (!action) {
            val last = sent ?: return
            if (serverNow() - last.at < RESEND_MS) return
            if (last.playing == playing && abs(position(last) - positionMs) < DRIFT_MS) return
        }
        publish(now, playing, positionMs, rate, if (action) PRESS_WAIT_MS else 0, withMedia = false)
    }

    private fun publish(what: PartyTitle, playing: Boolean, positionMs: Long, rate: Float, wait: Long, withMedia: Boolean) {
        val id = partyId ?: return
        val number = ++seq
        seqSender = myId
        sent = PartySync(what.videoId, playing, positionMs, serverNow(), rate, number)
        latest = null
        val body = JSONObject()
            .put("p_party_id", id)
            .put("p_device_id", deviceId)
            .put("p_playback", playback(number, playing, positionMs, rate, what))
        if (withMedia) body.put("p_media", media(what))
        // A run of skips becomes one update.
        publishing?.cancel()
        publishing = scope.launch {
            delay(wait)
            runCatching { account.userRpc("watch_party_update", body) }.onFailure { connected = false }
        }
    }

    /** Where the one leading should be by now, or null. */
    fun expected(videoId: String): Long? = latest?.takeIf { it.videoId == videoId }?.let(::position)

    private fun position(s: PartySync): Long =
        if (!s.playing) s.positionMs else s.positionMs + ((serverNow() - s.at).coerceAtLeast(0) * s.rate).toLong()

    private fun startPolling() {
        poll?.cancel()
        poll = scope.launch {
            while (isActive) {
                delay(POLL_MS)
                val id = partyId ?: break
                try {
                    val body = JSONObject().put("p_party_id", id).put("p_device_id", deviceId)
                    val answer = JSONObject(account.userRpc("watch_party_heartbeat", body))
                    if (partyId == id) adopt(answer)
                    if (partyId == id && chat) readMessages(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The server no longer knows the party (it ended or was removed): this TV leaves it too,
                    // instead of showing it as connecting for ever.
                    if (partyId == id && (e as? AccountException)?.code in GONE_CODES) refused("party_not_found") else connected = false
                }
            }
        }
    }

    /** Takes the server's picture of the party. False when it answered with a problem instead. */
    private fun adopt(answer: JSONObject): Boolean {
        val error = answer.text("error")
        if (error != null) {
            refused(error)
            return false
        }
        val party = answer.optJSONObject("party") ?: return false
        val me = answer.text("member_id") ?: myId
        val host = party.text("host_member_id")
        val isNew = partyId == null
        partyId = party.text("id") ?: partyId
        code = party.text("code") ?: code
        myId = me
        isHost = me == host
        everyone = !party.optBoolean("host_only", true)
        connected = true
        val list = answer.optJSONArray("members") ?: JSONArray()
        if (list.length() > 0) {
            members = (0 until list.length()).mapNotNull { list.optJSONObject(it) }.map {
                val id = it.optString("id")
                PartyMember(id, it.optString("display_name").take(40).ifBlank { "TV" }, id == host)
            }.sortedWith(compareByDescending<PartyMember> { it.host }.thenBy { it.name })
        }

        val shared = party.optJSONObject("media")?.let(::titleFrom)
        // The host names the title, so the host's own is never replaced by what the server echoes.
        if (shared != null && shared.key != title?.key && (isNew || !isHost)) {
            title = shared
            driving = false
            latest = null
            invitation = shared
        } else if (shared != null && !isHost && shared.key == title?.key) {
            title = title?.copy(hint = shared.hint ?: title?.hint)
        }

        val state = party.optJSONObject("playback") ?: return true
        val number = state.optLong("seq")
        val sender = state.text("member_id").orEmpty()
        val newer = number > seq || (number == seq && sender > seqSender)
        if (!newer) return true
        seq = number
        seqSender = sender
        val on = title ?: return true
        val about = state.text("media_key")
        if (sender == myId || (about != null && about != on.key)) return true
        driving = false
        sent = null
        latest = PartySync(
            videoId = on.videoId,
            playing = !state.optBoolean("paused"),
            positionMs = state.optLong("position_ms"),
            at = state.optLong("at"),
            rate = state.optDouble("rate", 1.0).toFloat().coerceIn(0.25f, 4f),
            seq = number,
        )
        return true
    }

    private fun refused(error: String) {
        val found = when (error) {
            "party_not_found" -> PartyProblem.NOT_FOUND
            "party_full" -> PartyProblem.FULL
            "party_ended", "ended" -> PartyProblem.ENDED
            "removed", "not_member" -> PartyProblem.REMOVED
            "rate_limited" -> PartyProblem.BUSY
            "unavailable" -> PartyProblem.UNAVAILABLE
            "invalid_code" -> PartyProblem.BAD_CODE
            else -> PartyProblem.NETWORK
        }
        if (found == PartyProblem.UNAVAILABLE) enabled = false
        // Being busy passes; everything else means this TV is not in the party.
        if (found != PartyProblem.BUSY && found != PartyProblem.NETWORK) reset()
        problem = found
    }

    private suspend fun syncClock() {
        var best = Long.MAX_VALUE
        repeat(3) {
            val before = System.currentTimeMillis()
            val server = runCatching { account.userRpc("watch_party_clock").trim().toDouble() }.getOrNull() ?: return
            val trip = System.currentTimeMillis() - before
            // The quickest answer says the most about the server's clock.
            if (trip < best) {
                best = trip
                offset = (server + trip / 2.0).toLong() - System.currentTimeMillis()
            }
        }
    }

    /** Servers with numbered profiles want to know which one; older ones reject the extra value. */
    private suspend fun withProfile(name: String, body: JSONObject): JSONObject {
        val numbered = JSONObject(body.toString()).put("p_profile_index", 1)
        return try {
            JSONObject(account.userRpc(name, numbered))
        } catch (e: AccountException) {
            if (e.code != 404) throw e
            JSONObject(account.userRpc(name, body))
        }
    }

    private fun identity(name: String, color: String) = JSONObject()
        .put("p_device_id", deviceId)
        .put("p_display_name", name.trim().take(40).ifBlank { "Morivia" })
        .put("p_avatar_color", color)
        // Profiles here have no picture, but the server expects the value to be named.
        .put("p_avatar_url", JSONObject.NULL)

    private fun playback(number: Long, playing: Boolean, positionMs: Long, rate: Float, what: PartyTitle): JSONObject = JSONObject()
        .put("seq", number)
        .put("member_id", if (myId.isBlank()) JSONObject.NULL else myId)
        .put("paused", !playing)
        .put("position_ms", positionMs.coerceAtLeast(0))
        .put("rate", rate.coerceIn(0.25f, 4f).toDouble())
        .put("at", serverNow())
        .put("media_key", what.key)
        .put("waiting", false)

    private fun media(t: PartyTitle): JSONObject {
        val json = JSONObject()
            .put("type", t.type)
            .put("meta_type", t.type)
            .put("meta_id", t.titleId)
            .put("video_id", t.videoId)
            .put("title", t.heading)
        t.season?.let { json.put("season", it) }
        t.episode?.let { json.put("episode", it) }
        t.episodeTitle?.let { json.put("episode_title", it) }
        t.poster?.let { json.put("poster", it) }
        t.background?.let { json.put("background", it) }
        t.logo?.let { json.put("logo", it) }
        t.hint?.let { json.put("source", JSONObject().put(if (isHash(it)) "info_hash" else "name", it)) }
        return json
    }

    private fun titleFrom(o: JSONObject): PartyTitle? {
        val id = o.text("meta_id") ?: return null
        val heading = o.text("title").orEmpty().take(120)
        val season = if (o.isNull("season")) null else o.optInt("season")
        val episode = if (o.isNull("episode")) null else o.optInt("episode")
        val source = o.optJSONObject("source")
        return PartyTitle(
            type = o.text("meta_type") ?: o.text("type") ?: "movie",
            titleId = id,
            videoId = o.text("video_id") ?: if (season != null && episode != null) "$id:$season:$episode" else id,
            name = displayName(heading, season, episode),
            hint = source?.text("info_hash")?.lowercase() ?: source?.text("name"),
            heading = heading,
            season = season,
            episode = episode,
            episodeTitle = o.text("episode_title"),
            poster = o.text("poster"),
            background = o.text("background"),
            logo = o.text("logo"),
        )
    }

    private fun JSONObject.text(name: String): String? = if (isNull(name)) null else optString(name).ifBlank { null }

    private fun isHash(text: String) = text.length == 40 && text.all { it in "0123456789abcdef" }

    companion object {
        /** HTTP answers that mean the party is not there any more. */
        private val GONE_CODES = setOf(400, 404, 410)
        const val CODE_LENGTH = 6
        private const val KEEP_MESSAGES = 50
        /** The most people in one party, this TV included. */
        const val MAX_MEMBERS = 6
        private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ0123456789"
        private const val POLL_MS = 3_000L
        private const val PRESS_WAIT_MS = 800L
        private const val RESEND_MS = 6_000L
        private const val DRIFT_MS = 2_500L

        fun displayName(title: String, season: Int?, episode: Int?): String =
            listOfNotNull(title, if (season != null && episode != null) "S$season E$episode" else null).joinToString(" · ")

        /** Names a source without its address, which may hold private keys. */
        fun hintFor(stream: Stream): String? =
            stream.infoHash?.lowercase()
                // A debrid link names its torrent by hash: only the hash is taken, never the link, which holds a key.
                ?: stream.url?.let { HASH_IN_LINK.find(it)?.value?.lowercase() }
                // Otherwise the release's file name: the first line of the add-on's text. The lines after it carry
                // seeders and such, which change from one minute to the next.
                ?: stream.description.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.take(200)
                ?: stream.name.trim().take(200).ifBlank { null }

        private val HASH_IN_LINK = Regex("(?<![0-9a-fA-F])[0-9a-fA-F]{40}(?![0-9a-fA-F])")
    }
}
