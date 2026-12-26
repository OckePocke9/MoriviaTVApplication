package com.morivia.tv.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject

/**
 * Hears straight away when the account changes elsewhere, such as on morivia.app or another TV, over
 * the account server's live channel. Each change only says that something changed: [changed] then
 * fetches it the normal way. Open only while the app is in front; it reconnects by itself.
 */
class AccountLive(
    private val account: AccountStore,
    private val scope: CoroutineScope,
    /** This TV's id on the account, so a row it wrote itself (one that carries the writer) is not fetched back. */
    private val ownClient: () -> String,
    /**
     * Something in the account changed, or the channel came back after a break; true when the row says another device wrote
     * it, and what is known of the row ([OwnWrites.rowOf]).
     */
    private val changed: (elsewhere: Boolean, row: String?) -> Unit,
) {
    private var job: Job? = null
    private var socket: WebSocket? = null
    private var ref = 0

    /** What the channel cost since the app started: tries to open it, refusals, changes heard and heartbeats sent. */
    @Volatile var joins = 0
        private set
    @Volatile var refusals = 0
        private set
    @Volatile var heardCount = 0
        private set
    @Volatile var heartbeats = 0
        private set

    /** Whether the channel is open and listening. */
    @Volatile
    var listening = false
        private set

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            var failures = 0
            var first = true
            while (isActive) {
                // A guest, or nobody signed in: no channel at all, only a look on this TV now and then.
                val user = account.userId
                if (user == null) {
                    delay(SIGNED_OUT_WAIT_MS)
                    continue
                }
                val token = runCatching { account.token() }.getOrNull()
                if (token == null) {
                    delay(SIGNED_OUT_WAIT_MS)
                    continue
                }
                val closed = kotlinx.coroutines.CompletableDeferred<Unit>()
                joins++
                val opened = connect(user, token, closed)
                if (!opened) refusals++
                // Back after a break: whatever changed meanwhile is fetched once.
                if (opened && !first) changed(false, null)
                first = false
                // Refused, or no answer in time (395): given up now, or it could stand open for hours and hear nothing.
                if (!opened) closed.complete(Unit)
                // Keeps the channel alive and its sign-in fresh until it closes.
                var lastToken = token
                while (isActive && !closed.isCompleted) {
                    delay(HEARTBEAT_MS)
                    if (closed.isCompleted) break
                    send(JSONObject().put("topic", "phoenix").put("event", "heartbeat").put("payload", JSONObject()).put("ref", nextRef()))
                    heartbeats++
                    val now = runCatching { account.token() }.getOrNull()
                    if (now != null && now != lastToken) {
                        lastToken = now
                        send(JSONObject().put("topic", topic(user)).put("event", "access_token").put("payload", JSONObject().put("access_token", now)).put("ref", nextRef()))
                    }
                    if (account.userId != user) break
                }
                close()
                if (!isActive) break
                // Refused (the server's limit reached) or broken: the paced sync carries on as if there were no
                // channel, and the channel is tried again only minutes later, never in a tight loop (379).
                failures = if (listening) 0 else failures + 1
                listening = false
                val wait = retryWait(failures, kotlin.random.Random.nextDouble())
                android.util.Log.i("MoriviaLive", "Channel closed; next try in ${wait / 1000} s")
                delay(wait)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        close()
        listening = false
    }

    private fun close() {
        socket?.close(1000, null)
        socket = null
    }

    private fun nextRef(): String = (++ref).toString()

    private fun topic(user: String) = "realtime:morivia-$user"

    private fun send(message: JSONObject) {
        socket?.send(message.toString())
    }

    private suspend fun connect(user: String, token: String, closed: kotlinx.coroutines.CompletableDeferred<Unit>): Boolean {
        val server = account.server
        val address = server.url.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") +
            "/realtime/v1/websocket?apikey=" + server.key + "&vsn=1.0.0"
        val joined = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val changes = JSONArray()
                TABLES.forEach { table ->
                    changes.put(JSONObject().put("event", "*").put("schema", "public").put("table", table).put("filter", "user_id=eq.$user"))
                }
                val config = JSONObject()
                    .put("broadcast", JSONObject().put("self", false))
                    .put("presence", JSONObject().put("key", ""))
                    .put("postgres_changes", changes)
                val join = nextRef()
                webSocket.send(
                    JSONObject().put("topic", topic(user)).put("event", "phx_join")
                        .put("payload", JSONObject().put("config", config).put("access_token", token))
                        .put("ref", join).put("join_ref", join).toString(),
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val message = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (message.optString("event")) {
                    "phx_reply" -> if (message.optString("topic") == topic(user) && !joined.isCompleted) {
                        val ok = message.optJSONObject("payload")?.optString("status") == "ok"
                        listening = ok
                        joined.complete(ok)
                        android.util.Log.i("MoriviaSync", if (ok) "Live channel open" else "Live channel refused")
                        if (!ok) webSocket.close(1000, null)
                    }
                    "postgres_changes" -> {
                        heardCount++
                        AccountChanges.happened()
                        // Only which table changed is logged, never what is in it.
                        val data = message.optJSONObject("payload")?.optJSONObject("data")
                        val table = data?.optString("table").orEmpty()
                        val record = data?.optJSONObject("record")
                        val writer = record?.optString("origin_client_id").orEmpty()
                        if (writer.isNotEmpty() && writer == ownClient()) {
                            android.util.Log.i("MoriviaLive", "Heard $table from this TV (#$heardCount)")
                            return
                        }
                        android.util.Log.i("MoriviaLive", "Heard $table (#$heardCount, heartbeats $heartbeats, joins $joins, refused $refusals)")
                        changed(writer.isNotEmpty(), OwnWrites.rowOf(table, record))
                    }
                    "phx_error", "phx_close" -> webSocket.close(1000, null)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!joined.isCompleted) joined.complete(false)
                closed.complete(Unit)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!joined.isCompleted) joined.complete(false)
                closed.complete(Unit)
            }
        }
        socket = MoriviaHttp.client.newWebSocket(Request.Builder().url(address).build(), listener)
        return kotlinx.coroutines.withTimeoutOrNull(JOIN_WAIT_MS) { joined.await() } ?: false.also { joined.complete(false) }
    }

    companion object {
        /** The account's tables the app keeps in step with; all of them carry the owner's user_id. */
        val TABLES = listOf("account_data", "account_keys", "profiles", "addons", "library", "profile_settings", "profile_data")
        private const val HEARTBEAT_MS = 25_000L
        private const val JOIN_WAIT_MS = 10_000L
        private const val SIGNED_OUT_WAIT_MS = 30_000L
        /** After a channel that worked broke: about a minute. After a refusal: two minutes, doubling to half an hour. */
        const val BROKE_WAIT_MS = 60_000L
        const val REFUSED_WAIT_MS = 2 * 60_000L
        const val MAX_WAIT_MS = 30 * 60_000L

        /** The wait before trying again after [failures] tries in a row that did not open, give or take a quarter. */
        fun retryWait(failures: Int, random: Double): Long {
            val base = if (failures <= 0) BROKE_WAIT_MS else (REFUSED_WAIT_MS shl (failures - 1).coerceAtMost(8)).coerceAtMost(MAX_WAIT_MS)
            return (base * (0.75 + random * 0.5)).toLong()
        }
    }
}
