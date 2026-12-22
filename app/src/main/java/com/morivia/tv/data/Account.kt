package com.morivia.tv.data

import android.content.Context
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.morivia.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.SecureRandom

/** The account server: Morivia's own Supabase project, by its address and public client key. */
data class AccountServer(val url: String, val key: String) {
    val configured: Boolean get() = url.isNotBlank() && key.isNotBlank()
    val host: String get() = url.substringAfter("://").substringBefore('/')
}

/**
 * A sign-in code shown on the TV. The viewer approves it at [webUrl] while signed in there;
 * [secret] never leaves the TV and is what lets it collect the approval.
 */
data class TvLogin(
    val code: String,
    val secret: String,
    val webUrl: String,
    /** The same page opened on "create account": a new viewer makes the account there and approves the TV. */
    val signUpUrl: String = "$webUrl#/signup",
    val expiresAtMs: Long,
    /** How often the server may be asked about the code: never more often than every two seconds. */
    val pollMs: Long,
)

/** [body] is the server's answer, kept to tell a session that ended from any other refusal; never logged. */
class AccountException(message: String, val code: Int = 0, val body: String = "") : Exception(message)

/**
 * The Morivia account: signs in to the account server (a code approved on morivia.app, or email
 * and password), keeps the session between starts and renews it before it runs out.
 */
class AccountStore(context: Context) {
    private val prefs = context.getSharedPreferences("morivia_account", Context.MODE_PRIVATE)
    private val refreshLock = Mutex()

    /** Morivia's own account server. There is no other: the app talks to this one only. */
    val server = AccountServer(BuildConfig.ACCOUNT_URL.trimEnd('/'), BuildConfig.ACCOUNT_KEY)

    var email by mutableStateOf<String?>(null)
        private set
    var userId by mutableStateOf<String?>(null)
        private set

    private var accessToken: String? = null
    private var refreshToken: String? = null

    val signedIn: Boolean get() = refreshToken != null

    fun load() {
        accessToken = prefs.getString(KEY_ACCESS, null)
        refreshToken = prefs.getString(KEY_REFRESH, null)
        accessToken?.let(::readClaims)
    }

    // ---- Sign-in with a code ----

    /**
     * Asks the account server for a code: the server makes the code and says how long it lives and how
     * often it may be asked about. [secret] (a nonce) never leaves the TV but for the server, and is what lets it
     * collect the approval.
     */
    suspend fun startTvLogin(): TvLogin {
        val secret = ByteArray(24).also { SecureRandom().nextBytes(it) }
            .let { Base64.encodeToString(it, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP) }
        val text = post("/rest/v1/rpc/tv_start", JSONObject().put("p_nonce", secret))
        val started = TvCode.parseStart(text, System.currentTimeMillis()) ?: throw AccountException("no_code")
        return TvLogin(
            code = started.code,
            secret = secret,
            webUrl = "$LINK_PAGE?code=${started.code}",
            expiresAtMs = started.expiresAtMs,
            pollMs = started.pollMs,
        )
    }

    /** What the server says about the code now: still waiting, approved (with what it left for this TV) or run out. */
    suspend fun pollTvLogin(login: TvLogin): TvCode.Status =
        TvCode.parseStatus(post("/rest/v1/rpc/tv_status", JSONObject().put("p_code", login.code).put("p_nonce", login.secret)))

    /** The TV no longer shows this code: it goes from the server and can no longer be approved. */
    suspend fun dropTvLogin(login: TvLogin) {
        post("/rest/v1/rpc/tv_drop", JSONObject().put("p_code", login.code).put("p_nonce", login.secret))
    }

    /** Swaps an approved code's answer for a session of this TV's own. */
    suspend fun finishTvLogin(approval: String) {
        // Since build 20 the site leaves a one-time ticket ("otp:…") made by the tv-approve function, so no
        // password is asked for on the phone. A site not yet updated leaves a refresh token instead.
        if (approval.startsWith(TICKET)) {
            val ticket = JSONObject().put("type", "magiclink").put("token_hash", approval.removePrefix(TICKET))
            keepSession(post("/auth/v1/verify", ticket))
        } else {
            keepSession(post("/auth/v1/token?grant_type=refresh_token", JSONObject().put("refresh_token", approval)))
        }
    }

    // ---- Email and password ----

    suspend fun signIn(email: String, password: String) {
        val body = post("/auth/v1/token?grant_type=password", JSONObject().put("email", email).put("password", password))
        keepSession(body)
    }

    /** Creates an account. Returns false when the server first wants the address confirmed by email. */
    suspend fun signUp(email: String, password: String): Boolean {
        val body = post("/auth/v1/signup", JSONObject().put("email", email).put("password", password))
        return if (findTokens(JSONObject(body)) != null) {
            keepSession(body)
            true
        } else {
            false
        }
    }

    fun signOut() {
        val token = accessToken
        clearSession()
        if (token != null && server.configured) {
            // Ends this TV's session on the server too; the TV is signed out either way.
            Thread {
                runCatching {
                    val request = Request.Builder()
                        .url(server.url + "/auth/v1/logout?scope=local")
                        .header("apikey", server.key)
                        .header("Authorization", "Bearer $token")
                        .post(ByteArray(0).toRequestBody(null))
                        .build()
                    MoriviaHttp.client.newCall(request).execute().close()
                }
            }.start()
        }
    }

    /** A valid access token, renewed first when it is about to run out; null when signed out. */
    suspend fun token(): String? = refreshLock.withLock {
        val access = accessToken ?: return@withLock null
        val expires = expiryOf(access)
        // The TV's clock can be off by hours (after a restart without network time, say); a token the server has
        // called expired is renewed whatever the clock says.
        if (access != refused && expires != null && expires - System.currentTimeMillis() > 60_000) return@withLock access
        val refresh = refreshToken ?: return@withLock null
        val before = sessions
        runCatching {
            val body = post("/auth/v1/token?grant_type=refresh_token", JSONObject().put("refresh_token", refresh))
            // Signed out, or signed in anew, while the answer was on its way: it belongs to the old session.
            if (sessions == before) {
                keepSession(body)
                sessions = before
            }
        }.onFailure { e ->
            if (sessions != before) return@onFailure
            // Only an answer that says the session or its refresh token is no longer valid ends it (383);
            // any other refusal, a proxy's 403, being asked to slow down, a server error or no answer keeps it.
            if (e is AccountException && SessionCheck.refreshRefused(e.code, e.body)) clearSession()
        }
        accessToken
    }

    // ---- Requests ----

    /** The access token the server last turned down as expired; [token] renews it even if the clock says it is good. */
    @Volatile private var refused: String? = null

    /**
     * Runs [call] with a valid token. When the server says the token has run out although the TV's clock does not
     * (a clock that is behind), the token is renewed and [call] runs once more.
     */
    private suspend fun <T> signedIn(call: suspend (String) -> T): T {
        val token = token() ?: throw AccountException("signed_out", 401)
        return try {
            call(token)
        } catch (e: AccountException) {
            if (e.code != 401) throw e
            refused = token
            val fresh = token()
            if (fresh == null || fresh == token) throw e
            call(fresh)
        }
    }

    /** Calls a server function that needs no sign-in, such as the codes that bring API keys from morivia.app. */
    suspend fun publicRpc(name: String, args: JSONObject): String = post("/rest/v1/rpc/$name", args)

    /** Calls a server function as the signed-in viewer and returns its answer. */
    suspend fun userRpc(name: String, args: JSONObject = JSONObject()): String = signedIn { token ->
        post("/rest/v1/rpc/$name", args, token)
    }

    /**
     * Whether the account still exists on the server. An access token keeps working for up to an hour after
     * the account was deleted (on morivia.app, say), so the TV asks once at start instead of showing an
     * empty account until then. False when the server no longer knows the session, null when it could not tell.
     */
    suspend fun sessionAlive(): Boolean? = withContext(Dispatchers.IO) {
        fun ask(token: String) = runCatching {
            val request = Request.Builder()
                .url(server.url + "/auth/v1/user")
                .header("apikey", server.key)
                .header("Authorization", "Bearer $token")
                .build()
            accountClient.newCall(request).execute().use { it.code to it.body?.string().orEmpty() }
        }.getOrNull()
        val token = token() ?: return@withContext false
        var answer = ask(token)
        // Turned down: the token may only have run out (a clock that is behind kept it); the session itself is
        // gone only when a renewed token is turned down too, or cannot be had.
        if (answer?.first == 401) {
            refused = token
            val fresh = token() ?: return@withContext false
            answer = if (fresh == token) answer else ask(fresh)
        }
        // The answer must also be this account, with an email; no answer or a server error keeps it.
        when (SessionCheck.verdict(answer?.first, answer?.second, userId)) {
            SessionCheck.Verdict.ALIVE -> true
            SessionCheck.Verdict.GONE -> false
            SessionCheck.Verdict.UNKNOWN -> null
        }
    }

    /** Reads from the account server's tables as the signed-in viewer. */
    suspend fun userGet(path: String): String = signedIn { token -> withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(server.url + path)
            .header("apikey", server.key)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .build()
        MoriviaHttp.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw AccountException("http", response.code)
            response.body?.string().orEmpty()
        }
    } }

    /** Writes to the account server's tables as the signed-in viewer: POST, PATCH or DELETE. */
    suspend fun userSend(method: String, path: String, body: String? = null, prefer: String? = null): String = signedIn { token -> withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(server.url + path)
            .header("apikey", server.key)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .apply { if (prefer != null) header("Prefer", prefer) }
            .method(method, body?.toRequestBody(JSON_TYPE))
            .build()
        MoriviaHttp.client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw AccountException(serverMessage(text) ?: "http", response.code)
            text
        }
    } }

    private suspend fun post(path: String, json: JSONObject, bearer: String? = null): String = withContext(Dispatchers.IO) {
        if (!server.configured) throw AccountException("not_configured")
        val request = Request.Builder()
            .url(server.url + path)
            .header("apikey", server.key)
            .header("Accept", "application/json")
            .apply { if (bearer != null) header("Authorization", "Bearer $bearer") }
            .post(json.toString().toRequestBody(JSON_TYPE))
            .build()
        fun call(): String = try {
            accountClient.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw AccountException(serverMessage(text) ?: "http", response.code, text)
                text
            }
        } catch (e: java.io.IOException) {
            // A connection that went dead while the TV slept or changed network would fail every
            // request after it: the kept connections are dropped, so the next request opens a new one.
            MoriviaHttp.client.connectionPool.evictAll()
            throw e
        }
        // The sign-in calls are asked once more on server trouble (see [AuthRetry]).
        val signInCall = path.startsWith("/auth/") || path.startsWith("/rest/v1/rpc/tv_")
        try {
            call()
        } catch (e: AccountException) {
            if (signInCall && AuthRetry.status(e.code)) call() else throw e
        } catch (e: java.io.IOException) {
            if (signInCall && AuthRetry.error(e)) call() else throw e
        }
    }

    /** Sign-in requests answer within seconds or not at all: no half-minute waits on a dead connection. */
    private val accountClient by lazy {
        MoriviaHttp.client.newBuilder()
            .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    private fun serverMessage(text: String): String? = runCatching {
        val o = JSONObject(text)
        listOf("error_description", "msg", "message", "error").map { o.optString(it) }.firstOrNull { it.isNotBlank() }
    }.getOrNull()

    // ---- Session ----

    private fun keepSession(body: String) {
        val root = runCatching { JSONObject(body) }.getOrElse { throw AccountException("bad_response") }
        val (access, refresh) = findTokens(root) ?: throw AccountException(serverMessage(body) ?: "bad_response")
        sessions++
        accessToken = access
        refreshToken = refresh
        prefs.edit { putString(KEY_ACCESS, access).putString(KEY_REFRESH, refresh) }
        readClaims(access)
    }

    /** Tokens sit at the top level, or inside "session" or "data", depending on the endpoint. */
    private fun findTokens(o: JSONObject?): Pair<String, String>? = sessionTokensIn(o)

    /** Counts sign-ins and sign-outs, so an answer that arrives late can tell it is out of date. */
    @Volatile private var sessions = 0

    private fun clearSession() {
        sessions++
        accessToken = null
        refreshToken = null
        email = null
        userId = null
        prefs.edit { remove(KEY_ACCESS).remove(KEY_REFRESH) }
    }

    private fun readClaims(token: String) {
        val claims = claims(token) ?: return
        email = claims.optString("email").ifBlank { null }
        userId = claims.optString("sub").ifBlank { null }
    }

    private fun expiryOf(token: String): Long? = claims(token)?.optLong("exp")?.takeIf { it > 0 }?.times(1000)

    private fun claims(token: String): JSONObject? = runCatching {
        val part = token.split('.')[1]
        JSONObject(String(Base64.decode(part, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)))
    }.getOrNull()

    companion object {
        private val JSON_TYPE = "application/json".toMediaType()

        /** Where a code is approved: the site opens its "Link TV" page when the address carries a code. */
        private const val LINK_PAGE = "https://morivia.app/"

        /** Letters and digits that cannot be mistaken for each other on a TV screen. */
        internal const val CODE_LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        internal const val CODE_LENGTH = 8
        /** How long a code shown on the TV counts down. The account server keeps it for ten minutes. */
        const val CODE_VALID_MS = 5 * 60_000L
        private const val KEY_ACCESS = "access"
        private const val KEY_REFRESH = "refresh"
    }
}

/** What an approval starts with when it is a one-time ticket from the tv-approve function. */
private const val TICKET = "otp:"

/**
 * The session in an answer of the account server, at its top or inside "session" or "data". A sign up answered with
 * one is signed in at once (no email confirmation asked): the TV then goes straight on to the profiles.
 */
internal fun sessionTokensIn(o: JSONObject?): Pair<String, String>? {
    if (o == null) return null
    val access = o.optString("access_token")
    val refresh = o.optString("refresh_token")
    if (access.isNotBlank() && refresh.isNotBlank()) return access to refresh
    return listOf("session", "data").firstNotNullOfOrNull { sessionTokensIn(o.optJSONObject(it)) }
}
