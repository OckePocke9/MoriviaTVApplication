package com.morivia.tv.data

import android.util.Log
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import androidx.core.net.toUri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Where a trailer's video comes from, in the order it is preferred. */
sealed class TrailerSource {
    /** Picture and sound as two files, played together. [videoLength] and [audioLength] are their sizes when known. */
    data class Split(val video: String, val audio: String, val videoLength: Long, val audioLength: Long) : TrailerSource()

    /** An HLS list with every quality. */
    data class Hls(val url: String) : TrailerSource()

    /** One file with picture and sound. */
    data class Single(val url: String) : TrailerSource()
}

/**
 * Finds a YouTube trailer's video files, so the trailer plays in Morivia's own player instead of YouTube's.
 *
 * It asks YouTube's player service the way YouTube's own apps do, trying the Vision Pro, Android and iPhone
 * apps in turn, and takes the best picture the device can decode (up to 1080p, or 4K when allowed) with the
 * default sound track. A file whose address YouTube scrambles is passed over. When YouTube asks to slow down,
 * no more questions are sent for a while (one minute, doubling up to a quarter of an hour).
 */
object YouTubeTrailers {
    /**
     * Oscar paused all YouTube traffic on 2026-12-20: YouTube was bot-checking his home network. While true the app
     * sends nothing to YouTube (no trailers, no prefetch, no thumbnails) and Trailer shows a short notice instead.
     * Set it back to false at the trailer stage; every trailer path comes back as it was.
     */
    const val TRAILERS_PAUSED = true

    /**
     * Everything to and from YouTube goes over IPv4. On a home IPv6 connection YouTube often asks the viewer to sign in
     * ("confirm you are not a bot") and gives no files; the same trailer over IPv4 plays. The files' addresses are tied
     * to the address that asked for them, so the player reads them through this same client.
     */
    val client: OkHttpClient by lazy {
        MoriviaHttp.client.newBuilder()
            .dns { host ->
                val all = okhttp3.Dns.SYSTEM.lookup(host)
                all.filterIsInstance<java.net.Inet4Address>().ifEmpty { all }
            }
            .build()
    }

    /**
     * The client the player reads the files with. A file is asked for as the YouTube app that found it ("c" in its
     * address): YouTube refuses one read by another app.
     */
    val files: OkHttpClient by lazy {
        client.newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                val app = request.url.queryParameter("c")
                val agent = CLIENTS.firstOrNull { it.name == app }?.agent
                chain.proceed(if (agent == null) request else request.newBuilder().header("User-Agent", agent).build())
            }
            .build()
    }

    private val http: OkHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /** The height of the best picture taken: 1080p, or 2160p with 4K trailers on. */
    fun maxHeight(allow4k: Boolean): Int = if (allow4k) 2160 else 1080

    // The key and visitor id from YouTube's watch page, kept for three hours.
    private var apiKey: String? = null
    private var visitor: String? = null
    private var configUntil = 0L
    private val configLock = Mutex()

    // Slowing down when YouTube asks to.
    private var blockedUntil = 0L
    @Volatile private var lastGood: String? = null
    private var strikes = 0

    /** True while YouTube has asked Morivia to wait. */
    val rateLimited: Boolean get() = System.currentTimeMillis() < blockedUntil

    private val found = HashMap<String, Pair<TrailerSource, Long>>()
    private val running = HashMap<String, CompletableDeferred<TrailerSource?>>()
    private val lock = Mutex()

    /** The video files of the YouTube video [id], or null when none can be played here. Asked once at a time per video. */
    suspend fun resolve(id: String, maxHeight: Int, asked: Boolean = false): TrailerSource? {
        if (TRAILERS_PAUSED) return null
        val key = "$id|$maxHeight"
        val (mine, waiter) = lock.withLock {
            found[key]?.let { (source, until) -> if (System.currentTimeMillis() < until) return source else found.remove(key) }
            running[key]?.let { return@withLock false to it }
            true to CompletableDeferred<TrailerSource?>().also { running[key] = it }
        }
        if (!mine) return waiter.await()
        val result = runCatching { withContext(Dispatchers.IO) { extract(id, maxHeight, asked = asked) } }.getOrNull()
        lock.withLock {
            running.remove(key)
            if (result != null) found[key] = result to expiry(result)
        }
        waiter.complete(result)
        return result
    }

    /** Starts over with a new key and visitor id from the watch page, as a new viewer would. */
    suspend fun freshVisitor() {
        configLock.withLock { configUntil = 0L; apiKey = null; visitor = null }
        lastGood = null
    }

    /** Drops the files found for [id] at [maxHeight] after YouTube stopped serving them, so they are not tried again. */
    suspend fun forget(id: String, maxHeight: Int) {
        lock.withLock { found.remove("$id|$maxHeight") }
    }

    /**
     * The first of [ids] that can play here, trying at most three. A trailer the viewer [asked] for is fetched even while
     * YouTube has asked to slow down (that wait is for trailers that start by themselves), and more of the title's
     * videos are tried before giving up.
     */
    suspend fun firstPlayable(ids: List<String>, maxHeight: Int, asked: Boolean = false): Pair<String, TrailerSource>? {
        for (id in ids.distinct().take(if (asked) TRIED_ASKED else TRIED)) {
            if (rateLimited && !asked) { Log.i(TAG, "waiting, YouTube asked to slow down"); return null }
            resolve(id, maxHeight, asked)?.let { return id to it }
        }
        return null
    }

    private suspend fun extract(id: String, maxHeight: Int, retried: Boolean = false, asked: Boolean = false): TrailerSource? {
        if (rateLimited && !asked) return null
        val (key, visitorId) = config() ?: return null
        val answers = ArrayList<Pair<Client, JSONObject>>()
        var stale = 0
        var bot = 0
        // The app that answered last time is asked first, so a trailer starts without waiting on the ones turned away.
        for (client in CLIENTS.sortedByDescending { it.name == lastGood }) {
            val answer = player(id, client, key, visitorId) ?: continue
            val playability = answer.optJSONObject("playabilityStatus")
            val status = playability?.optString("status").orEmpty()
            Log.i(TAG, "${client.name}: $status")
            if (status == "LOGIN_REQUIRED") {
                val reason = (playability?.optString("reason").orEmpty() + " " + playability?.optJSONObject("errorScreen")?.toString().orEmpty()).lowercase()
                when {
                    // One of YouTube's apps being asked to sign in does not stop the others from being asked.
                    Regex("\\bbot\\b").containsMatchIn(reason) -> { bot++; stale++; continue }
                    "age" in reason -> continue
                    else -> { stale++; continue }
                }
            }
            if (status != "OK") continue
            answers += client to answer
            // Picture and sound found, and YouTube really gives them out: the other apps need not be asked. Files an
            // app was given but may not read are dropped, and the next app is asked.
            val picked = pick(answers, maxHeight, splitOnly = true) ?: continue
            if (readable(picked)) { lastGood = client.name; break }
            Log.i(TAG, "${client.name}: files refused")
            answers.removeAll { it.first === client }
        }
        // Every app turned away: a fresh visitor id from the watch page is tried once before waiting.
        // (Turned away by some and unplayable for the rest counts too: a fresh visitor often gets the files.)
        if (answers.isEmpty() && stale > 0 && !retried) {
            configLock.withLock { configUntil = 0L; apiKey = null; visitor = null }
            return extract(id, maxHeight, retried = true, asked = asked)
        }
        if (answers.isEmpty() && bot > 0) { slowDown(); return null }
        val source = pick(answers, maxHeight, splitOnly = false) ?: run { Log.i(TAG, "no playable files"); return null }
        strikes = 0
        return reachable(source).also { if (it == null) Log.i(TAG, "files did not answer") }
    }

    // The watch page ------------------------------------------------------------------------------

    private suspend fun config(): Pair<String, String?>? = if (TRAILERS_PAUSED) null else configLock.withLock {
        val now = System.currentTimeMillis()
        apiKey?.let { if (now < configUntil) return@withLock it to visitor }
        val page = runCatching {
            http.newCall(
                Request.Builder().url("https://www.youtube.com/watch?v=dQw4w9WgXcQ&hl=en")
                    .header("User-Agent", PAGE_AGENT)
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .build(),
            ).execute().use { response ->
                if (response.code == 429) { slowDown(); null } else if (response.isSuccessful) response.body.string() else null
            }
        }.getOrNull()
        val key = page?.let { Regex("\"INNERTUBE_API_KEY\":\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
        if (key != null) {
            apiKey = key
            visitor = page.let { Regex("\"VISITOR_DATA\":\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
            configUntil = now + CONFIG_MS
        } else if (apiKey == null) {
            // YouTube's public key for its web player, for a short while, when the page cannot be read.
            apiKey = PUBLIC_KEY
            visitor = null
            configUntil = now + FALLBACK_CONFIG_MS
        }
        apiKey?.let { it to visitor }
    }

    private fun player(id: String, client: Client, key: String, visitorId: String?): JSONObject? {
        val body = JSONObject()
            .put("videoId", id)
            .put("contentCheckOk", true)
            .put("racyCheckOk", true)
            .put(
                "context",
                JSONObject().put("client", client.context(visitorId))
                    .apply { if (client.embedded) put("thirdParty", JSONObject().put("embedUrl", "https://www.youtube.com/")) },
            )
            .put("playbackContext", JSONObject().put("contentPlaybackContext", JSONObject().put("html5Preference", "HTML5_PREF_WANTS")))
        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?key=$key&prettyPrint=false")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .header("Origin", "https://www.youtube.com")
            .header("User-Agent", client.agent)
            .header("X-YouTube-Client-Name", client.number.toString())
            .header("X-YouTube-Client-Version", client.version)
            .apply { if (visitorId != null) header("X-Goog-Visitor-Id", visitorId) }
            .build()
        return runCatching {
            http.newCall(request).execute().use { response ->
                when {
                    response.code == 429 -> { slowDown(); null }
                    response.isSuccessful -> JSONObject(response.body.string())
                    else -> null
                }
            }
        }.getOrNull()
    }

    private fun slowDown() {
        strikes++
        val wait = (MIN_WAIT_MS shl (strikes - 1).coerceAtMost(4)).coerceAtMost(MAX_WAIT_MS)
        blockedUntil = System.currentTimeMillis() + wait
    }

    // Choosing the files ----------------------------------------------------------------------------

    private class Format(
        val url: String,
        val client: Client,
        val mime: String,
        val codecs: String,
        val width: Int,
        val height: Int,
        val fps: Int,
        val bitrate: Long,
        val sampleRate: Long,
        val length: Long,
        val hdr: Boolean,
        val defaultAudio: Boolean,
    ) {
        val video get() = mime.startsWith("video/")
        val audio get() = mime.startsWith("audio/")
        val throttled get() = url.toUri().getQueryParameter("n") != null
        val mp4 get() = mime.endsWith("/mp4")
    }

    private fun pick(answers: List<Pair<Client, JSONObject>>, maxHeight: Int, splitOnly: Boolean): TrailerSource? {
        val adaptive = answers.flatMap { (client, answer) -> formats(client, answer.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats")) }
        // A picture the TV's own video chip decodes plays smoothly; one only software can decode (often AV1 on a
        // streamer) stutters, so those are taken only when nothing else is offered.
        val videos = adaptive.filter { it.video && !it.hdr && decodable(it) }.let { all -> all.filter { decodable(it, hardware = true) }.ifEmpty { all } }.let { all ->
            val fitting = all.filter { it.height <= maxHeight && it.width <= maxHeight * 16 / 9 }
            fitting.ifEmpty { all }
        }
        val audios = adaptive.filter { it.audio }
        val video = best(videos) { it.height * 1_000_000_000L + it.fps * 1_000_000L + it.bitrate }
        val audio = best(audios) { it.bitrate * 1_000_000L + it.sampleRate }
        if (video != null && audio != null) return TrailerSource.Split(video.url, audio.url, video.length, audio.length)
        if (splitOnly) return null

        answers.firstNotNullOfOrNull { (_, answer) -> answer.optJSONObject("streamingData")?.optString("hlsManifestUrl")?.takeIf { it.startsWith("http") } }
            ?.let { return TrailerSource.Hls(it) }

        val muxed = answers.flatMap { (client, answer) -> formats(client, answer.optJSONObject("streamingData")?.optJSONArray("formats")) }
            .filter { it.video && decodable(it) }
        val single = best(muxed.filter { it.height <= maxHeight }.ifEmpty { muxed }) { it.height * 1_000_000_000L + it.bitrate }
        return single?.let { TrailerSource.Single(it.url) }
    }

    /** The best format: the default sound track, the highest [score], an unthrottled address, MP4, then the app asked first. */
    private fun best(list: List<Format>, score: (Format) -> Long): Format? {
        // The Vision Pro app's files are preferred when it gave any.
        val preferred = list.filter { it.client == CLIENTS.first() }.ifEmpty { list }
        return preferred.sortedWith(
            compareByDescending<Format> { it.defaultAudio }
                .thenByDescending(score)
                .thenBy { it.throttled }
                .thenByDescending { it.mp4 }
                .thenBy { CLIENTS.indexOf(it.client) },
        ).firstOrNull()
    }

    private fun formats(client: Client, array: JSONArray?): List<Format> {
        array ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val f = array.optJSONObject(i) ?: return@mapNotNull null
            // A scrambled address needs YouTube's own player code to read; it is passed over.
            val url = f.optString("url").takeIf { it.startsWith("http") } ?: return@mapNotNull null
            val type = f.optString("mimeType")
            val mime = type.substringBefore(';').trim()
            val codecs = Regex("codecs=\"([^\"]+)\"").find(type)?.groupValues?.get(1).orEmpty()
            val label = f.optString("qualityLabel")
            val height = f.optInt("height").takeIf { it > 0 } ?: Regex("(\\d+)p").find(label)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val transfer = f.optJSONObject("colorInfo")?.optString("transferCharacteristics").orEmpty()
            val track = f.optJSONObject("audioTrack")
            Format(
                url = url,
                client = client,
                mime = mime,
                codecs = codecs,
                width = f.optInt("width"),
                height = height,
                fps = f.optInt("fps"),
                bitrate = f.optLong("bitrate"),
                sampleRate = f.optString("audioSampleRate").toLongOrNull() ?: 0L,
                length = f.optString("contentLength").toLongOrNull() ?: -1L,
                hdr = "SMPTEST2084" in transfer || "ARIB_STD_B67" in transfer || "HDR" in label,
                defaultAudio = track?.optBoolean("audioIsDefault") ?: true,
            )
        }
    }

    // What the device can decode -------------------------------------------------------------------

    private val decoders: List<MediaCodecInfo> by lazy {
        runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder } }.getOrDefault(emptyList())
    }

    /** True when a decoder that is not for protected video can play this picture at its size and rate. Unknown kinds pass. */
    private fun decodable(format: Format, hardware: Boolean = false): Boolean {
        if (!format.video) return true
        val type = when {
            format.codecs.startsWith("avc1") -> "video/avc"
            format.codecs.startsWith("vp9") || format.codecs.startsWith("vp09") -> "video/x-vnd.on2.vp9"
            format.codecs.startsWith("av01") -> "video/av01"
            else -> return true
        }
        return decoders.any { info ->
            !info.name.endsWith(".secure") && (!hardware || isHardware(info)) && info.supportedTypes.any { it.equals(type, ignoreCase = true) } && runCatching {
                val caps = info.getCapabilitiesForType(type)
                if (caps.isFeatureRequired(MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback)) return@runCatching false
                val video = caps.videoCapabilities ?: return@runCatching true
                if (format.width <= 0 || format.height <= 0) true
                else video.areSizeAndRateSupported(format.width, format.height, format.fps.coerceAtLeast(1).toDouble())
            }.getOrDefault(false)
        }
    }

    private fun isHardware(info: MediaCodecInfo): Boolean =
        if (android.os.Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated && !info.isSoftwareOnly
        else !info.name.startsWith("OMX.google.") && !info.name.startsWith("c2.android.")

    // Reaching the files ----------------------------------------------------------------------------

    /** The same source with each file on a server that answers; null when no server does. */
    /** True when the first bytes of the picture can be read, as the player will read them. */
    private fun readable(source: TrailerSource): Boolean = when (source) {
        is TrailerSource.Split -> readable(source.video, "picture") && readable(source.audio, "sound")
        is TrailerSource.Single -> readable(source.url, "file")
        is TrailerSource.Hls -> true
    }

    private fun readable(url: String, what: String): Boolean {
        // A piece further in too: YouTube can give the start of a file and refuse the rest.
        val pieces = if (url.toUri().host.orEmpty().endsWith(".googlevideo.com")) listOf("$url&range=0-1023", "$url&range=1048576-1049599") else listOf(url)
        return pieces.all { piece ->
            val code = runCatching { probe.newCall(Request.Builder().url(piece).build()).execute().use { it.code } }.getOrDefault(-1)
            (code == 200 || code == 206).also { if (!it) Log.i(TAG, "$what answered $code") }
        }
    }

    private suspend fun reachable(source: TrailerSource): TrailerSource? = when (source) {
        is TrailerSource.Split -> {
            val video = answering(source.video)
            val audio = answering(source.audio)
            if (video != null && audio != null) source.copy(video = video, audio = audio) else null
        }
        is TrailerSource.Single -> answering(source.url)?.let { TrailerSource.Single(it) }
        is TrailerSource.Hls -> source
    }

    /**
     * A YouTube file can sit on several servers (its "mn" list). All are tried at once, and the first that answers
     * within two seconds is used. A file on one server is used as it is.
     */
    private suspend fun answering(url: String): String? {
        val uri = url.toUri()
        val host = uri.host.orEmpty()
        val servers = uri.getQueryParameter("mn")?.split(',')?.filter { it.isNotBlank() }.orEmpty()
        if (!host.endsWith(".googlevideo.com") || servers.size < 2) return url
        val prefix = host.substringBefore("---", "")
        val current = host.substringAfter("---").substringBefore('.')
        val choices = (listOf(url) + servers.filter { it != current }.map { url.replaceFirst(host, "$prefix---$it.googlevideo.com") }).distinct()
        return withTimeoutOrNull(PROBE_MS) {
            coroutineScope {
                val first = CompletableDeferred<String?>()
                val probes = choices.map { choice ->
                    async(Dispatchers.IO) {
                        val ok = runCatching {
                            probe.newCall(Request.Builder().url(choice).header("Range", "bytes=0-0").build()).execute()
                                .use { it.code == 200 || it.code == 206 }
                        }.getOrDefault(false)
                        if (ok) first.complete(choice)
                    }
                }
                val all = async { probes.awaitAll(); first.complete(null) }
                first.await().also { all.cancel(); probes.forEach { it.cancel() } }
            }
        }
    }

    private val probe: OkHttpClient by lazy {
        files.newBuilder().callTimeout(PROBE_MS, TimeUnit.MILLISECONDS).build()
    }

    /** When a found file stops working: the "expire" time in its address, or three hours. */
    private fun expiry(source: TrailerSource): Long {
        val url = when (source) {
            is TrailerSource.Split -> source.video
            is TrailerSource.Hls -> source.url
            is TrailerSource.Single -> source.url
        }
        val expire = Regex("[?&/]expire[=/](\\d+)").find(url)?.groupValues?.get(1)?.toLongOrNull()
        return expire?.let { it * 1000 - EXPIRY_MARGIN_MS } ?: (System.currentTimeMillis() + CONFIG_MS)
    }

    // YouTube's apps --------------------------------------------------------------------------------

    private class Client(
        val number: Int,
        val name: String,
        val version: String,
        val agent: String,
        val extra: Map<String, Any>,
        /** Asks as a player embedded in a page, which YouTube checks less. */
        val embedded: Boolean = false,
    ) {
        fun context(visitorId: String?): JSONObject = JSONObject()
            .put("clientName", name)
            .put("clientVersion", version)
            .put("hl", "en")
            .put("gl", "US")
            .put("userAgent", agent)
            .apply { extra.forEach { (k, v) -> put(k, v) } }
            .apply { if (visitorId != null) put("visitorData", visitorId) }
    }

    private val CLIENTS = listOf(
        // YouTube's app for VR headsets: usually given the files without the sign-in check the others meet.
        Client(
            28, "ANDROID_VR", "1.65.10",
            "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            mapOf("deviceMake" to "Oculus", "deviceModel" to "Quest 3", "osName" to "Android", "osVersion" to "12L", "androidSdkVersion" to 32),
        ),
        // The player TVs embed: checked less as well.
        Client(
            85, "TVHTML5_SIMPLY_EMBEDDED_PLAYER", "2.0",
            "Mozilla/5.0 (PlayStation; PlayStation 4/12.00) AppleWebKit/605.1.15 (KHTML, like Gecko)",
            emptyMap(),
            embedded = true,
        ),
        Client(
            101, "VISIONOS", "1.02",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
            mapOf("deviceMake" to "Apple", "deviceModel" to "RealityDevice17,1", "osName" to "visionOS", "osVersion" to "26.5.23O471"),
        ),
        Client(
            3, "ANDROID", "20.10.35",
            "com.google.android.youtube/20.10.35 (Linux; U; Android 14; en_US) gzip",
            mapOf("osName" to "Android", "osVersion" to "14", "platform" to "MOBILE", "androidSdkVersion" to 34),
        ),
        Client(
            5, "IOS", "20.10.1",
            "com.google.ios.youtube/20.10.1 (iPhone16,2; U; CPU iOS 17_4 like Mac OS X)",
            mapOf("deviceMake" to "Apple", "deviceModel" to "iPhone16,2", "osName" to "iPhone", "osVersion" to "17.4.0.21E219", "platform" to "MOBILE"),
        ),
    )

    private const val TAG = "MoriviaTrailer"
    private const val PAGE_AGENT =
        "Mozilla/5.0 (Linux; Android 12; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36"
    private const val PUBLIC_KEY = "AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8"
    private const val TRIED = 3
    private const val TRIED_ASKED = 6
    private const val CONFIG_MS = 3 * 60 * 60 * 1000L
    private const val FALLBACK_CONFIG_MS = 10 * 60 * 1000L
    private const val MIN_WAIT_MS = 60_000L
    private const val MAX_WAIT_MS = 15 * 60_000L
    private const val PROBE_MS = 2_000L
    private const val EXPIRY_MARGIN_MS = 60_000L
}
