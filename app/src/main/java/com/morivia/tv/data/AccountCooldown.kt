package com.morivia.tv.data

import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * The account server said "too many requests" (385). After a 429, or a 503 that says when to come back
 * (Retry-After), every later request to the account server first waits until that time has passed. A safe read
 * (GET or HEAD, or one of the fetch functions: sync_pull_*, sync_get_* and get_sync_overview) that got 429 or 503 is
 * asked once more after that time, plus a random part of a second; a write is never sent twice.
 *
 * The sign-in calls (/auth/ and the TV code functions tv_*) wait like every other request since 386, and a 429 or 503 they
 * get makes the others wait too; they are never asked again here, also when they only read.
 *
 * What a viewer stands waiting for does not wait long (395): with more than a few seconds left it is told "too many
 * requests" at once, without asking the server, so the page can say so instead of standing still.
 */
object AccountCooldown : Interceptor {
    /** The uptime clock in milliseconds; replaced in tests. */
    internal var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    /** Waits; replaced in tests. */
    internal var sleep: (Long) -> Unit = { Thread.sleep(it) }

    /** The random part of the wait before a read is asked again, 0 to 1 s; replaced in tests. */
    internal var jitter: () -> Long = { kotlin.random.Random.nextLong(0, JITTER_MS + 1) }

    /** Until when (uptime clock) requests wait; 0 when they do not. */
    @Volatile
    internal var until = 0L

    /** The client for the account server's tables: the app's client with this wait in front. */
    val client: okhttp3.OkHttpClient by lazy { MoriviaHttp.client.newBuilder().addInterceptor(this).build() }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val path = request.url.encodedPath
        val left = until - clock()
        if (left > VIEWER_WAITS_MS && viewerWaits(path, request.url.encodedQuery)) return stillTooMany(request, left)
        waitOut()
        val response = chain.proceed(request)
        val delay = cooldownOf(response) ?: return response
        if (signInPath(path) || !safeRead(request.method, path)) return response
        response.close()
        sleep(delay + jitter())
        val again = chain.proceed(request)
        cooldownOf(again)
        return again
    }

    /** Whether a call a viewer waits for would be turned away now. */
    fun turnsAway(): Boolean = until - clock() > VIEWER_WAITS_MS

    /** What a viewer stands waiting for: a code and the question about it, email and password, and a PIN. */
    internal fun viewerWaits(path: String, query: String?): Boolean = when (path) {
        "/auth/v1/signup", RPC + "tv_start", RPC + "tv_status", RPC + "profile_pin_check", RPC + "profile_pin_change" -> true
        "/auth/v1/token" -> query == "grant_type=password"
        else -> false
    }

    /** The answer the server gave before, given again here for the time that is left. */
    private fun stillTooMany(request: okhttp3.Request, left: Long): Response = Response.Builder()
        .request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(429).message("Too Many Requests")
        .header("Retry-After", ((left + 999) / 1000).toString())
        .body("".toResponseBody(null))
        .build()

    /** Waits until the time the server named has passed. */
    private fun waitOut() {
        val left = until - clock()
        if (left > 0) sleep(left)
    }

    /** For a 429, or a 503 with Retry-After: how long to wait, which is also kept for every later request. */
    private fun cooldownOf(response: Response): Long? {
        val header = response.header("Retry-After")
        if (!limited(response.code, header != null)) return null
        val delay = retryAfterMs(header, System.currentTimeMillis())
        val end = clock() + delay
        if (end > until) until = end
        return delay
    }

    /** Whether an answer asks the TV to slow down: 429, or 503 that says when to come back. */
    internal fun limited(code: Int, hasRetryAfter: Boolean): Boolean = code == 429 || (code == 503 && hasRetryAfter)

    /** The sign-in calls: they wait, but are never asked again here (386). */
    internal fun signInPath(path: String): Boolean = path.startsWith("/auth/") || path.startsWith("/rest/v1/rpc/tv_")

    /** Reads that may be asked twice: GET, HEAD and the fetch functions. */
    internal fun safeRead(method: String, path: String): Boolean {
        if (method == "GET" || method == "HEAD") return true
        if (method != "POST" || !path.startsWith(RPC)) return false
        val name = path.removePrefix(RPC).substringBefore('?')
        return name.startsWith("sync_pull_") || name.startsWith("sync_get_") || name == "get_sync_overview"
    }

    /**
     * Retry-After in milliseconds: whole seconds, or an HTTP date counted from [nowMs]. One second when it is
     * missing or cannot be read; never below zero.
     */
    internal fun retryAfterMs(value: String?, nowMs: Long): Long {
        val text = value?.trim().orEmpty()
        if (text.isEmpty()) return DEFAULT_MS
        text.toLongOrNull()?.let { return if (it >= 0) it * 1000 else DEFAULT_MS }
        val date = runCatching { okhttp3.Headers.headersOf("Retry-After", text).getDate("Retry-After") }.getOrNull()
            ?: return DEFAULT_MS
        return (date.time - nowMs).coerceAtLeast(0L)
    }

    private const val RPC = "/rest/v1/rpc/"
    internal const val DEFAULT_MS = 1_000L
    /** The longest a viewer is kept waiting for the time the server named. */
    internal const val VIEWER_WAITS_MS = 5_000L
    internal const val JITTER_MS = 1_000L
}
