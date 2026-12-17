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
    /** Something in the account changed, or the channel came back after a break. */
    private val changed: () -> Unit,
) {
    private var job: Job? = null
    private var socket: WebSocket? = null
    private var ref = 0

    /** Whether the channel is open and listening. */
    @Volatile
    var listening = false
        private set

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            var wait = FIRST_WAIT_MS
            var first = true
            while (isActive) {
                val user = account.userId
                val token = runCatching { account.token() }.getOrNull()
                if (user == null || token == null) {
                    delay(SIGNED_OUT_WAIT_MS)
                    continue
                }
                val closed = kotlinx.coroutines.CompletableDeferred<Unit>()
                val opened = connect(user, token, closed)
                if (opened && !first) changed()
                first = false
                // Keeps the channel alive and its sign-in fresh until it closes.
                var lastToken = token
                while (isActive && !closed.isCompleted) {
                    delay(HEARTBEAT_MS)
                    if (closed.isCompleted) break
                    send(JSONObject().put("topic", "phoenix").put("event", "heartbeat").put("payload", JSONObject()).put("ref", nextRef()))
                    val now = runCatching { account.token() }.getOrNull()
                    if (now != null && now != lastToken) {
                        lastToken = now
                        send(JSONObject().put("topic", topic(user)).put("event", "access_token").put("payload", JSONObject().put("access_token", now)).put("ref", nextRef()))
                    }
                    if (account.userId != user) break
                }
                close()
                if (!isActive) break
                wait = if (listening) FIRST_WAIT_MS else (wait * 2).coerceAtMost(MAX_WAIT_MS)
                listening = false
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
                    "postgres_changes" -> changed()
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
        return kotlinx.coroutines.withTimeoutOrNull(JOIN_WAIT_MS) { joined.await() } ?: false
    }

    companion object {
        /** The account's tables the app keeps in step with; all of them carry the owner's user_id. */
        val TABLES = listOf("account_data", "account_keys", "profiles", "addons", "library", "tracking_accounts")
        private const val HEARTBEAT_MS = 25_000L
        private const val JOIN_WAIT_MS = 10_000L
        private const val FIRST_WAIT_MS = 2_000L
        private const val MAX_WAIT_MS = 60_000L
        private const val SIGNED_OUT_WAIT_MS = 30_000L
    }
}
