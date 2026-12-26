package com.morivia.tv.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** A debrid (cloud download) service. [codeSignIn] means it can be approved with a code on a phone. */
enum class DebridService(
    val key: String,
    val label: String,
    val codeSignIn: Boolean,
    val keyPage: String,
    /** Can be asked beforehand which torrents it already holds. */
    val canAsk: Boolean,
) {
    RealDebrid("realdebrid", "Real-Debrid", true, "real-debrid.com/apitoken", false),
    Premiumize("premiumize", "Premiumize", false, "premiumize.me/account", true),
    TorBox("torbox", "TorBox", true, "torbox.app/settings", true),
    AllDebrid("alldebrid", "AllDebrid", true, "alldebrid.com/apikeys", false),
}

/** A code to approve on the service's page. */
data class DebridCode(
    val service: DebridService,
    val code: String,
    val page: String,
    val qr: String,
    val secret: String,
    val intervalSeconds: Int,
    val expiresInSeconds: Int,
)

class DebridException(val reason: Reason) : Exception(reason.name) {
    enum class Reason { NotCached, BadKey, Failed }
}

/**
 * The profile's debrid accounts: Real-Debrid (https://api.real-debrid.com), Premiumize
 * (https://www.premiumize.me/api), TorBox (https://api.torbox.app) and AllDebrid (https://api.alldebrid.com). They turn a torrent source into an
 * ordinary web link, and list what is already stored in the account.
 */
class DebridStore(private val context: Context) {
    private var profileId: String? = null
    private val client = MoriviaHttp.client
    private val prepared = mutableMapOf<String, String>()

    /** The connected services, in the order they are asked, with the account's name. */
    var accounts by mutableStateOf<Map<DebridService, String>>(emptyMap())
        private set

    /** How many sources are turned into links as soon as the source list appears. */
    var prepareCount by mutableIntStateOf(0)
        private set

    val connected: Boolean get() = accounts.isNotEmpty()

    /** Whether torrent sources play through the account. */
    var resolveOn by mutableStateOf(true)
        private set

    /** Torrent sources go through a connected account. */
    val resolving: Boolean get() = connected && resolveOn

    /** The torrents a connected service says it already holds, as lower-case hashes. */
    var cached by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Hashes a service was asked about and answered for, cached or not. */
    var checked by mutableStateOf<Set<String>>(emptySet())
        private set

    /** A connected service that can say what it holds: TorBox or Premiumize. */
    val canCheck: Boolean get() = resolving && accounts.keys.any { it.canAsk }

    /**
     * Only sources a debrid service already holds are offered, so nothing is fetched peer to peer and the
     * viewer's address is never shared with a swarm. Real-Debrid cannot be asked; its links are fetched
     * only when it holds them.
     */
    fun offers(stream: Stream): Boolean {
        if (stream.markedUncached) return false
        // Usenet works only through TorBox, which opens it only when it already holds it.
        if (stream.isUsenet) return resolving && DebridService.TorBox in accounts
        if (stream.isTorrent) {
            val hash = stream.infoHash?.lowercase() ?: return false
            return resolving && (!canCheck || hash in cached)
        }
        val (service, hash) = stream.debridLink ?: return stream.url != null || stream.externalUrl != null || stream.ytId != null
        val asked = when (service) {
            "torbox" -> DebridService.TorBox in accounts
            "premiumize" -> DebridService.Premiumize in accounts
            else -> false
        }
        return !asked || !resolving || hash in cached || hash in failed
    }

    /**
     * For an add-on link that a debrid service makes on demand: the torrent, when that service is
     * connected here too. It is then opened through this account, only if the service already holds it.
     */
    fun ownTorrent(stream: Stream): String? {
        if (!resolving) return null
        val (service, hash) = stream.debridLink ?: return null
        val mine = when (service) {
            "torbox" -> DebridService.TorBox
            "premiumize" -> DebridService.Premiumize
            "realdebrid", "real-debrid" -> DebridService.RealDebrid
            "alldebrid" -> DebridService.AllDebrid
            else -> return null
        }
        return hash.takeIf { mine in accounts }
    }

    /** Hashes whose check could not be made; their sources are offered as the add-on lists them. */
    private var failed by mutableStateOf<Set<String>>(emptySet())

    private fun prefs(id: String) = context.stored("morivia_debrid_$id")
    private val store get() = profileId?.let { prefs(it) }

    fun loadFor(id: String) {
        profileId = id
        prepared.clear()
        cached = emptySet()
        checked = emptySet()
        failed = emptySet()
        val p = prefs(id)
        accounts = DebridService.entries.filter { p.getString("${it.key}_token", null) != null }
            .associateWith { p.getString("${it.key}_name", "").orEmpty() }
        prepareCount = p.getInt("prepare", 0)
        resolveOn = p.getBoolean("resolve", true)
    }

    /** The choices came from the account (395): read again; what was found out about sources is asked anew when it matters. */
    fun readChoices() {
        val p = store ?: return
        prepareCount = p.getInt("prepare", 0)
        val on = p.getBoolean("resolve", true)
        if (on == resolveOn) return
        resolveOn = on
        cached = emptySet()
        checked = emptySet()
        failed = emptySet()
    }

    fun changeResolveOn(on: Boolean) {
        resolveOn = on
        cached = emptySet()
        checked = emptySet()
        failed = emptySet()
        store?.edit { putBoolean("resolve", on) }
    }

    /** Whether [id] signed in to a debrid service with a code (its tokens renew, so they are never copied). */
    fun hasCodeSignIn(id: String): Boolean {
        val p = prefs(id)
        return DebridService.entries.any { p.getString("${it.key}_refresh", null) != null || p.getString("${it.key}_client", null) != null }
    }

    fun deleteFor(id: String) {
        prefs(id).edit { clear() }
        if (id == profileId) {
            accounts = emptyMap()
            prepared.clear()
        }
    }

    fun changePrepareCount(count: Int) {
        prepareCount = count
        store?.edit { putInt("prepare", count) }
    }

    fun disconnect(service: DebridService) {
        store?.edit {
            listOf("token", "name", "refresh", "client", "secret", "until").forEach { remove("${service.key}_$it") }
        }
        accounts = accounts - service
        prepared.clear()
        cached = emptySet()
        checked = emptySet()
        failed = emptySet()
    }

    // ---- Connecting ----

    /**
     * The pasted API key of [service], for the account copy on morivia.app. Null when the service is
     * connected by a code sign-in instead (its token is not a key to share); "" when not connected.
     */
    fun pastedKey(service: DebridService): String? {
        val p = store ?: return ""
        if (p.getString("${service.key}_refresh", null) != null || p.getString("${service.key}_client", null) != null) return null
        return p.getString("${service.key}_token", null).orEmpty()
    }

    /** Checks a pasted API key against the service and connects it. */
    suspend fun connectWithKey(service: DebridService, key: String) {
        val name = accountName(service, key.trim())
        remember(service, name) { putString("${service.key}_token", key.trim()) }
    }

    private fun remember(service: DebridService, name: String, write: android.content.SharedPreferences.Editor.() -> Unit) {
        val prefs = store ?: return
        prefs.edit {
            listOf("refresh", "client", "secret", "until").forEach { remove("${service.key}_$it") }
            write()
            putString("${service.key}_name", name)
        }
        accounts = accounts + (service to name)
    }

    private suspend fun accountName(service: DebridService, token: String): String = when (service) {
        DebridService.RealDebrid -> json(rd("user", token)).optString("username")
        DebridService.Premiumize -> {
            val o = json(Request.Builder().url(pm("account/info", token)).build())
            if (o.optString("status") != "success") throw DebridException(DebridException.Reason.BadKey)
            o.optString("customer_id")
        }
        DebridService.TorBox -> json(tb("user/me", token)).optJSONObject("data")?.optString("email").orEmpty()
        DebridService.AllDebrid -> ad(ad("user", token)).optJSONObject("user")?.optString("username").orEmpty()
    }

    suspend fun startCode(service: DebridService): DebridCode = when (service) {
        DebridService.RealDebrid -> {
            val o = json(Request.Builder().url("$RD_AUTH/device/code?client_id=$RD_OPEN_CLIENT&new_credentials=yes").build())
            val page = o.optString("verification_url").ifBlank { "https://real-debrid.com/device" }
            DebridCode(
                service,
                code = o.getString("user_code"),
                page = page,
                qr = o.optString("direct_verification_url").ifBlank { page },
                secret = o.getString("device_code"),
                intervalSeconds = o.optInt("interval", 5).coerceAtLeast(3),
                expiresInSeconds = o.optInt("expires_in", 900),
            )
        }
        DebridService.TorBox -> {
            val o = json(Request.Builder().url("$TB/user/auth/device/start?app=Morivia").build()).getJSONObject("data")
            val page = o.optString("friendly_verification_url").ifBlank { o.optString("verification_url") }
            DebridCode(
                service,
                code = o.getString("code"),
                page = page,
                qr = o.optString("verification_url").ifBlank { page },
                secret = o.getString("device_code"),
                intervalSeconds = o.optInt("interval", 5).coerceAtLeast(3),
                expiresInSeconds = 600,
            )
        }
        DebridService.AllDebrid -> {
            val o = ad(Request.Builder().url(adUrl("pin/get")).build())
            val page = o.optString("base_url").ifBlank { "https://alldebrid.com/pin/" }
            DebridCode(
                service,
                code = o.getString("pin"),
                page = page,
                qr = o.optString("user_url").ifBlank { page },
                // The check address carries both the pin and its secret.
                secret = o.optString("check") + "|" + o.getString("pin"),
                intervalSeconds = 5,
                expiresInSeconds = o.optInt("expires_in", 600),
            )
        }
        DebridService.Premiumize -> throw DebridException(DebridException.Reason.Failed)
    }

    /** True once the code has been approved; the account is then connected. */
    suspend fun checkCode(code: DebridCode): Boolean = when (code.service) {
        DebridService.RealDebrid -> {
            val (status, body) = send(
                Request.Builder().url("$RD_AUTH/device/credentials?client_id=$RD_OPEN_CLIENT&code=${code.secret}").build(),
            )
            val o = if (status == 200) JSONObject(body) else null
            if (o == null || o.optString("client_id").isBlank()) {
                false
            } else {
                val id = o.getString("client_id")
                val secret = o.getString("client_secret")
                val token = json(rdTokenRequest(id, secret, code.secret))
                val access = token.getString("access_token")
                val name = accountName(code.service, access)
                remember(code.service, name) {
                    putString("realdebrid_token", access)
                    putString("realdebrid_refresh", token.optString("refresh_token"))
                    putString("realdebrid_client", id)
                    putString("realdebrid_secret", secret)
                    putLong("realdebrid_until", System.currentTimeMillis() + token.optLong("expires_in", 3600) * 1000)
                }
                true
            }
        }
        DebridService.TorBox -> {
            val (status, body) = send(
                Request.Builder().url("$TB/user/auth/device/token")
                    .post(JSONObject().put("device_code", code.secret).toString().toRequestBody("application/json".toMediaType()))
                    .build(),
            )
            val token = if (status == 200) JSONObject(body).optJSONObject("data")?.optString("access_token").orEmpty() else ""
            if (token.isBlank()) {
                false
            } else {
                val name = runCatching { accountName(code.service, token) }.getOrDefault("")
                remember(code.service, name) { putString("torbox_token", token) }
                true
            }
        }
        DebridService.AllDebrid -> {
            val check = code.secret.substringBefore("|")
            val pin = code.secret.substringAfter("|")
            val request = Request.Builder().url(adUrl("pin/check", version = "v4.1"))
                .post(FormBody.Builder().add("check", check).add("pin", pin).build()).build()
            val key = runCatching { ad(request) }.getOrNull()
                ?.takeIf { it.optBoolean("activated") }?.optString("apikey").orEmpty()
            if (key.isBlank()) {
                false
            } else {
                val name = runCatching { accountName(code.service, key) }.getOrDefault("")
                remember(code.service, name) { putString("alldebrid_token", key) }
                true
            }
        }
        DebridService.Premiumize -> false
    }

    private fun rdTokenRequest(id: String, secret: String, code: String): Request =
        Request.Builder().url("$RD_AUTH/token").post(
            FormBody.Builder()
                .add("client_id", id)
                .add("client_secret", secret)
                .add("code", code)
                .add("grant_type", "http://oauth.net/grant_type/device/1.0")
                .build(),
        ).build()

    /** The service's token, renewed first when a Real-Debrid sign-in by code has run out. */
    private suspend fun token(service: DebridService): String {
        val p = store ?: throw DebridException(DebridException.Reason.BadKey)
        val current = p.getString("${service.key}_token", null) ?: throw DebridException(DebridException.Reason.BadKey)
        val refresh = p.getString("${service.key}_refresh", null) ?: return current
        if (System.currentTimeMillis() < p.getLong("${service.key}_until", 0) - 60_000) return current
        val fresh = json(
            rdTokenRequest(p.getString("realdebrid_client", null).orEmpty(), p.getString("realdebrid_secret", null).orEmpty(), refresh),
        )
        val access = fresh.getString("access_token")
        p.edit {
            putString("${service.key}_token", access)
            putString("${service.key}_refresh", fresh.optString("refresh_token").ifBlank { refresh })
            putLong("${service.key}_until", System.currentTimeMillis() + fresh.optLong("expires_in", 3600) * 1000)
        }
        return access
    }

    // ---- Turning a torrent into a link ----

    /** A web link for a torrent source, from the first connected service that has it ready. */
    suspend fun resolve(stream: Stream, video: Video?): String {
        // A dropped connection or an odd answer reads as a failed source, never as an error that closes the player.
        if (stream.isUsenet) {
            return try {
                resolveUsenet(stream, video)
            } catch (e: DebridException) {
                throw e
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                throw DebridException(DebridException.Reason.Failed)
            }
        }
        val hash = stream.infoHash?.lowercase() ?: throw DebridException(DebridException.Reason.Failed)
        val cacheKey = "$hash/${stream.fileIdx}/${video?.season}/${video?.episode}"
        prepared[cacheKey]?.let { return it }
        var problem = DebridException(DebridException.Reason.NotCached)
        for (service in accounts.keys.sortedBy { it.ordinal }) {
            try {
                val auth = token(service)
                val link = when (service) {
                    DebridService.RealDebrid -> resolveRealDebrid(auth, magnet(hash, stream), stream.fileIdx, video)
                    DebridService.Premiumize -> resolvePremiumize(auth, magnet(hash, stream), video)
                    DebridService.TorBox -> resolveTorBox(auth, magnet(hash, stream), video)
                    DebridService.AllDebrid -> resolveAllDebrid(auth, magnet(hash, stream), video)
                }
                prepared[cacheKey] = link
                return link
            } catch (e: DebridException) {
                if (e.reason != DebridException.Reason.NotCached) problem = e
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = DebridException(DebridException.Reason.Failed)
            }
        }
        throw problem
    }

    private fun magnet(hash: String, stream: Stream): String = buildString {
        append("magnet:?xt=urn:btih:$hash")
        stream.trackers.forEach { append("&tr=").append(java.net.URLEncoder.encode(it, "UTF-8")) }
    }

    private suspend fun resolveRealDebrid(auth: String, magnet: String, fileIdx: Int?, video: Video?): String {
        val added = json(rd("torrents/addMagnet", auth, FormBody.Builder().add("magnet", magnet).build()))
        val id = added.getString("id")
        var ready = false
        try {
            var info = json(rd("torrents/info/$id", auth))
            // A new magnet takes a moment before its file list is known.
            var tries = 0
            while (info.optString("status") == "magnet_conversion" && tries++ < 10) {
                delay(500)
                info = json(rd("torrents/info/$id", auth))
            }
            val files = info.optJSONArray("files").objects()
            val index = pickVideo(files.map { it.optString("path") to it.optLong("bytes") }, fileIdx, video)
                ?: throw DebridException(DebridException.Reason.Failed)
            send(rd("torrents/selectFiles/$id", auth, FormBody.Builder().add("files", files[index].optString("id")).build()))
            info = json(rd("torrents/info/$id", auth))
            // Only a torrent the service already has is ready at once.
            val link = info.optJSONArray("links")?.optString(0).orEmpty()
            if (info.optString("status") != "downloaded" || link.isBlank()) throw DebridException(DebridException.Reason.NotCached)
            val open = json(rd("unrestrict/link", auth, FormBody.Builder().add("link", link).build()))
            ready = true
            return open.getString("download")
        } finally {
            if (!ready) runCatching { send(rd("torrents/delete/$id", auth).newBuilder().delete().build()) }
        }
    }

    private suspend fun resolvePremiumize(auth: String, magnet: String, video: Video?): String {
        val o = json(Request.Builder().url(pm("transfer/directdl", auth)).post(FormBody.Builder().add("src", magnet).build()).build())
        if (o.optString("status") != "success") throw DebridException(DebridException.Reason.NotCached)
        val files = o.optJSONArray("content").objects()
        val index = pickVideo(files.map { it.optString("path") to it.optLong("size") }, null, video)
            ?: throw DebridException(DebridException.Reason.NotCached)
        return files[index].getString("link")
    }

    private suspend fun resolveTorBox(auth: String, magnet: String, video: Video?): String {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("magnet", magnet)
            .addFormDataPart("add_only_if_cached", "true")
            .build()
        val (status, text) = send(tb("torrents/createtorrent", auth, body))
        if (status == 401 || status == 403) throw DebridException(DebridException.Reason.BadKey)
        val torrent = runCatching { JSONObject(text).optJSONObject("data")?.optString("torrent_id") }.getOrNull()
        if (torrent.isNullOrBlank()) throw DebridException(DebridException.Reason.NotCached)
        val info = json(tb("torrents/mylist?id=$torrent&bypass_cache=true", auth)).getJSONObject("data")
        val files = info.optJSONArray("files").objects()
        val index = pickVideo(files.map { it.optString("name") to it.optLong("size") }, null, video)
            ?: throw DebridException(DebridException.Reason.NotCached)
        return torBoxLink(auth, torrent, files[index].optString("id"))
    }

    /**
     * AllDebrid cannot be asked beforehand what it holds, so the magnet is added and kept only when the
     * service says it is ready at once; otherwise it is removed again, so nothing is downloaded for the viewer.
     */
    private suspend fun resolveAllDebrid(auth: String, magnet: String, video: Video?): String {
        val added = ad(ad("magnet/upload", auth, FormBody.Builder().add("magnets[]", magnet).build()))
            .optJSONArray("magnets")?.optJSONObject(0) ?: throw DebridException(DebridException.Reason.Failed)
        if (added.has("error")) throw DebridException(DebridException.Reason.Failed)
        val id = added.opt("id")?.toString().orEmpty()
        if (id.isBlank()) throw DebridException(DebridException.Reason.Failed)
        var ready = false
        try {
            if (!added.optBoolean("ready")) throw DebridException(DebridException.Reason.NotCached)
            val files = ad(ad("magnet/files", auth, FormBody.Builder().add("id[]", id).build()))
                .optJSONArray("magnets")?.optJSONObject(0)?.optJSONArray("files").let { allDebridFiles(it) }
            // The tree is not in the torrent's file order, so the add-on's file number is not used.
            val index = pickVideo(files.map { it.first to it.second }, null, video)
                ?: throw DebridException(DebridException.Reason.NotCached)
            val unlocked = ad(ad("link/unlock", auth, FormBody.Builder().add("link", files[index].third).build()))
            val link = unlocked.optString("link")
            if (link.isBlank()) throw DebridException(DebridException.Reason.NotCached)
            ready = true
            return link
        } finally {
            if (!ready) runCatching { send(ad("magnet/delete", auth, FormBody.Builder().add("id", id).build())) }
        }
    }

    /** A Usenet release through TorBox, only when TorBox already holds it: nothing is downloaded for the viewer. */
    private suspend fun resolveUsenet(stream: Stream, video: Video?): String {
        val nzb = stream.nzbUrl ?: throw DebridException(DebridException.Reason.Failed)
        val cacheKey = "nzb/${nzb.hashCode()}/${video?.season}/${video?.episode}"
        prepared[cacheKey]?.let { return it }
        if (DebridService.TorBox !in accounts) throw DebridException(DebridException.Reason.Failed)
        val auth = token(DebridService.TorBox)
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("link", nzb)
            .addFormDataPart("add_only_if_cached", "true")
            .build()
        val (status, text) = send(tb("usenet/createusenetdownload", auth, body))
        if (status == 401 || status == 403) throw DebridException(DebridException.Reason.BadKey)
        val id = runCatching { JSONObject(text).optJSONObject("data")?.opt("usenetdownload_id")?.toString() }.getOrNull()
        if (id.isNullOrBlank() || id == "null") throw DebridException(DebridException.Reason.NotCached)
        // A release TorBox already holds can take a moment before its file list shows.
        var files = emptyList<JSONObject>()
        var tries = 0
        while (files.isEmpty() && tries++ < 6) {
            if (tries > 1) delay(700)
            val answer = json(tb("usenet/mylist?id=$id&bypass_cache=true", auth))
            val info = answer.optJSONObject("data") ?: answer.optJSONArray("data")?.optJSONObject(0)
            files = info?.optJSONArray("files").objects()
        }
        val index = pickVideo(files.map { it.optString("name") to it.optLong("size") }, null, video)
            ?: throw DebridException(DebridException.Reason.NotCached)
        val url = "$TB/usenet/requestdl".toHttpUrl().newBuilder()
            .addQueryParameter("token", auth)
            .addQueryParameter("usenet_id", id)
            .addQueryParameter("file_id", files[index].optString("id"))
            .build()
        val link = json(Request.Builder().url(url).header("Authorization", "Bearer $auth").build()).getString("data")
        prepared[cacheKey] = link
        return link
    }

    private suspend fun torBoxLink(auth: String, torrent: String, file: String): String {
        val url = "$TB/torrents/requestdl".toHttpUrl().newBuilder()
            .addQueryParameter("token", auth)
            .addQueryParameter("torrent_id", torrent)
            .addQueryParameter("file_id", file)
            .build()
        return json(Request.Builder().url(url).header("Authorization", "Bearer $auth").build()).getString("data")
    }

    /**
     * Asks which of these torrents are already held. Premiumize and TorBox can say; Real-Debrid has no
     * way to ask, so its sources are only known once one is opened.
     */
    suspend fun checkCached(hashes: List<String>) {
        val wanted = hashes.map { it.lowercase() }.distinct() - cached
        if (wanted.isEmpty()) return
        for (service in accounts.keys.sortedBy { it.ordinal }) {
            for (part in wanted.chunked(100)) {
                try {
                    val found = when (service) {
                        DebridService.RealDebrid, DebridService.AllDebrid -> emptyList()
                        DebridService.Premiumize -> {
                            val form = FormBody.Builder().apply { part.forEach { add("items[]", it) } }.build()
                            val answer = json(Request.Builder().url(pm("cache/check", token(service))).post(form).build())
                                .optJSONArray("response")
                            part.filterIndexed { i, _ -> answer?.optBoolean(i) == true }
                        }
                        DebridService.TorBox -> {
                            val body = JSONObject().put("hashes", JSONArray(part)).toString().toRequestBody("application/json".toMediaType())
                            val data = json(tb("torrents/checkcached?format=object", token(service), body)).optJSONObject("data")
                            data?.keys()?.asSequence()?.map { it.lowercase() }?.toList().orEmpty()
                        }
                    }
                    cached = cached + found
                    checked = checked + part
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A service that does not answer: its sources are not held back.
                    failed = failed + part
                    checked = checked + part
                }
            }
        }
    }

    // ---- Requests ----

    private fun rd(path: String, auth: String, body: RequestBody? = null): Request =
        Request.Builder().url("https://api.real-debrid.com/rest/1.0/$path")
            .header("Authorization", "Bearer $auth")
            .apply { if (body != null) post(body) }
            .build()

    private fun tb(path: String, auth: String, body: RequestBody? = null): Request =
        Request.Builder().url("$TB/$path")
            .header("Authorization", "Bearer $auth")
            .apply { if (body != null) post(body) }
            .build()

    private fun adUrl(path: String, version: String = "v4"): String =
        "https://api.alldebrid.com/$version/$path".toHttpUrl().newBuilder().addQueryParameter("agent", AD_AGENT).build().toString()

    private fun ad(path: String, auth: String, body: RequestBody? = null): Request =
        Request.Builder().url(adUrl(path))
            .header("Authorization", "Bearer $auth")
            .apply { if (body != null) post(body) }
            .build()

    /** An AllDebrid answer: its data, with a refused key as [DebridException.Reason.BadKey]. */
    private suspend fun ad(request: Request): JSONObject {
        val (status, body) = send(request)
        val o = runCatching { JSONObject(body) }.getOrNull() ?: throw DebridException(DebridException.Reason.Failed)
        if (o.optString("status") != "success") {
            val code = o.optJSONObject("error")?.optString("code").orEmpty()
            throw DebridException(if (code.startsWith("AUTH_") || status == 401) DebridException.Reason.BadKey else DebridException.Reason.Failed)
        }
        return o.optJSONObject("data") ?: JSONObject()
    }

    private fun pm(path: String, auth: String): String =
        "https://www.premiumize.me/api/$path".toHttpUrl().newBuilder().addQueryParameter("apikey", auth).build().toString()

    private suspend fun send(request: Request): Pair<Int, String> = withContext(Dispatchers.IO) {
        client.newCall(request).execute().use { it.code to (it.body?.string().orEmpty()) }
    }

    /** The answer as an object; a refused key and other failures become a [DebridException]. */
    private suspend fun json(request: Request): JSONObject {
        val (status, body) = send(request)
        if (status == 401 || status == 403) throw DebridException(DebridException.Reason.BadKey)
        if (status !in 200..299) throw DebridException(DebridException.Reason.Failed)
        return JSONObject(body)
    }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    companion object {
        private const val RD_AUTH = "https://api.real-debrid.com/oauth/v2"
        private const val TB = "https://api.torbox.app/v1/api"
        private const val AD_AGENT = "Morivia"

        // Real-Debrid's published client id for open-source apps.
        private const val RD_OPEN_CLIENT = "X245A4XAIBGVM"

        private val VIDEO = setOf("mp4", "m4v", "mkv", "webm", "avi", "mov", "ts", "wmv", "mpg", "m2ts", "iso")

        fun isVideo(name: String): Boolean = name.substringAfterLast('.').lowercase() in VIDEO

        /** AllDebrid lists files as a tree (n = name, s = size, l = link, e = what a folder holds), flattened here. */
        fun allDebridFiles(tree: JSONArray?, folder: String = ""): List<Triple<String, Long, String>> {
            if (tree == null) return emptyList()
            return (0 until tree.length()).mapNotNull { tree.optJSONObject(it) }.flatMap { node ->
                val name = folder + node.optString("n")
                val inside = node.optJSONArray("e")
                if (inside != null) allDebridFiles(inside, "$name/") else listOf(Triple(name, node.optLong("s"), node.optString("l")))
            }
        }

        /**
         * Which file of a torrent to play: the one the add-on named, else the one whose name carries the
         * episode's number, else the largest video.
         */
        fun pickVideo(files: List<Pair<String, Long>>, fileIdx: Int?, video: Video?): Int? {
            val videos = files.indices.filter { isVideo(files[it].first) }
            if (fileIdx != null && fileIdx in videos) return fileIdx
            val season = video?.season
            val episode = video?.episode
            if (season != null && episode != null) {
                val rule = Regex("(s0*$season[ ._-]?e0*$episode(?!\\d))|((?<!\\d)0*${season}x0*$episode(?!\\d))", RegexOption.IGNORE_CASE)
                videos.firstOrNull { rule.containsMatchIn(files[it].first.substringAfterLast('/')) }?.let { return it }
            }
            return videos.maxByOrNull { files[it].second }
        }
    }
}
