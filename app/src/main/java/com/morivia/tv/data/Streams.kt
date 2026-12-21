package com.morivia.tv.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject

/** One way to watch a title, as an add-on offers it. */
data class Stream(
    val addon: String,
    val name: String,
    val description: String,
    val url: String?,
    val externalUrl: String?,
    val ytId: String?,
    val infoHash: String?,
    val headers: Map<String, String>,
    val bingeGroup: String?,
    /** For a torrent: which file inside it, and where to look for peers. */
    val fileIdx: Int? = null,
    val trackers: List<String> = emptyList(),
    /** Set for a file on one of the viewer's media servers. */
    val server: ServerItem? = null,
    /** Found by a plugin provider rather than an add-on. */
    val plugin: Boolean = false,
    /** The size the add-on states for the file, in bytes. */
    val videoSize: Long? = null,
    /** Unlocks a ClearKey-protected stream. */
    val clearKey: ClearKey? = null,
    /** A Usenet release (NZB file), opened through TorBox when it already holds it. */
    val nzbUrl: String? = null,
) {
    private val text: String get() = "$name $description"

    /** "4K", "1080p", "720p", "480p" or null, read from the add-on's own text (once: long lists sort on it often). */
    val quality: String? by lazy(LazyThreadSafetyMode.NONE) {
        when {
            // A stated line count wins over words like UHD, which also name 1080p copies of UHD discs.
            text.contains("2160p", ignoreCase = true) -> "4K"
            text.contains("1080p", ignoreCase = true) -> "1080p"
            text.contains("720p", ignoreCase = true) -> "720p"
            UHD.containsMatchIn(text) -> "4K"
            SD.containsMatchIn(text) -> "480p"
            else -> null
        }
    }

    val hdr: String? by lazy(LazyThreadSafetyMode.NONE) {
        when {
            DOLBY_VISION.containsMatchIn(text) -> "DV"
            HDR.containsMatchIn(text) -> "HDR"
            else -> null
        }
    }

    val size: String? by lazy(LazyThreadSafetyMode.NONE) { SIZE.find(text)?.value }

    /** Resolution, quality, tags, encoding and release group, as the name and description give them. */
    val release: Release by lazy(LazyThreadSafetyMode.NONE) { Release.of(name, description) }

    val isTorrent: Boolean get() = url == null && externalUrl == null && ytId == null && infoHash != null

    val isUsenet: Boolean get() = url == null && externalUrl == null && ytId == null && infoHash == null && nzbUrl != null

    /** Opens in a player: a web address, or a torrent when a debrid account turns it into one. */
    fun plays(viaDebrid: Boolean): Boolean = url != null || (viaDebrid && isTorrent) || isUsenet

    /**
     * The torrent behind a link that a debrid service makes on demand (an add-on's resolve link), and
     * which service that is, when the address shows them.
     */
    val debridLink: Pair<String, String>? by lazy(LazyThreadSafetyMode.NONE) {
        val u = url ?: return@lazy null
        val service = DEBRID_IN_LINK.find(u)?.groupValues?.get(1)?.lowercase() ?: return@lazy null
        val hash = HASH_IN_LINK.find(u)?.groupValues?.get(1)?.lowercase() ?: return@lazy null
        service to hash
    }

    /** The add-on itself says the debrid service does not hold it yet and would have to fetch it first. */
    val markedUncached: Boolean get() = UNCACHED_MARK.containsMatchIn(name) || UNCACHED_MARK.containsMatchIn(description)

    /** Can be opened without P2P. */
    val playable: Boolean get() = url != null || externalUrl != null || ytId != null

    companion object {
        private val UHD = Regex("2160p|\\b4k\\b|uhd", RegexOption.IGNORE_CASE)
        private val SD = Regex("480p|576p|\\bsd\\b", RegexOption.IGNORE_CASE)
        private val DOLBY_VISION = Regex("dolby ?vision|\\bdv\\b|dovi", RegexOption.IGNORE_CASE)
        private val HDR = Regex("hdr10\\+?|\\bhdr\\b", RegexOption.IGNORE_CASE)
        private val SIZE = Regex("(\\d+(?:[.,]\\d+)?)\\s?(GB|MB|GiB|MiB)", RegexOption.IGNORE_CASE)

        fun parse(s: JSONObject, addon: String): Stream {
            val hints = s.optJSONObject("behaviorHints")
            val request = hints?.optJSONObject("proxyHeaders")?.optJSONObject("request")
            val headers = buildMap {
                request?.keys()?.forEach { key -> put(key, request.optString(key)) }
            }
            return Stream(
                addon = addon,
                name = s.optString("name").trim(),
                description = s.optString("description").ifBlank { s.optString("title") }.trim(),
                url = s.optString("url").takeIf { it.startsWith("http") },
                externalUrl = s.optString("externalUrl").takeIf { it.isNotBlank() },
                ytId = s.optString("ytId").takeIf { it.isNotBlank() },
                infoHash = s.optString("infoHash").takeIf { it.isNotBlank() },
                headers = headers,
                bingeGroup = hints?.optString("bingeGroup")?.takeIf { it.isNotBlank() },
                fileIdx = if (s.has("fileIdx")) s.optInt("fileIdx") else null,
                videoSize = hints?.optLong("videoSize")?.takeIf { it > 0 },
                clearKey = ClearKey.ofStream(s),
                nzbUrl = s.optString("nzbUrl").takeIf { it.startsWith("http") },
                trackers = s.optJSONArray("sources")?.let { list ->
                    (0 until list.length()).map { list.optString(it) }.filter { it.startsWith("tracker:") }.map { it.removePrefix("tracker:") }
                }.orEmpty(),
            )
        }
    }
}

/** What one add-on answered. */
data class AddonStreams(val addon: String, val streams: List<Stream>, val loading: Boolean, val failed: Boolean)

/** The title (and episode) sources are being looked for. */
data class StreamRequest(val meta: MetaDetail, val video: Video?) {
    val type: String get() = meta.type
    val videoId: String get() = video?.id ?: meta.id
}

/** The source list: asks every add-on with streams at the same time and shows answers as they arrive. */
class StreamModel(
    private val scope: CoroutineScope,
    private val store: () -> AddonStore,
    private val media: () -> MediaStore,
    private val plugins: () -> PluginStore,
) {
    var request by mutableStateOf<StreamRequest?>(null)
        private set
    var answers by mutableStateOf<List<AddonStreams>>(emptyList())
        private set
    private var jobs: List<Job> = emptyList()

    /** True once the automatic start was tried (or skipped) for this request, so coming back shows the list. */
    var autoplayHandled by mutableStateOf(false)

    val loading: Boolean get() = answers.any { it.loading }

    /** True when the list was opened by going on to the next episode from the player. */
    var fromUpNext = false
        private set
    /** Opened by a watch party's Watch: the list is never shown, and leaving the player leaves this page too. */
    var partyOnly = false

    /** Sources that autoplay has already tried for this request. */
    val tried = mutableSetOf<String>()

    /** The source the player last had, so coming back to the list stands on it and not at the top. */
    var played: Stream? = null

    /**
     * Told of each add-on's answer as it comes, also one asked for ahead of time: the debrid services are asked then
     * which torrents they hold, so the list has nothing left to wait for when it opens.
     */
    var found: (suspend (List<Stream>) -> Unit)? = null

    /** Answers asked for ahead of time, for the episode that comes next. */
    private var ahead: Pair<String, Map<String, Deferred<List<Stream>>>>? = null
    /** When [ahead] was asked for: links from debrid services expire, so answers older than AHEAD_FRESH_MS are asked again. */
    private var aheadAt = 0L

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun open(meta: MetaDetail, video: Video?, upNext: Boolean = false) {
        close()
        val req = StreamRequest(meta, video)
        autoplayHandled = false
        fromUpNext = upNext
        partyOnly = false
        tried.clear()
        request = req
        val asks = asks(req)
        val fresh = System.currentTimeMillis() - aheadAt < AHEAD_FRESH_MS
        val early = ahead?.takeIf { it.first == req.videoId && fresh }?.second.orEmpty()
        // Answers fetched ahead for another episode are no longer wanted. Those for this one are kept, so coming back
        // to Play a little later lists them at once again.
        if (early.isEmpty()) {
            ahead?.second?.values?.forEach { it.cancel() }
            ahead = null
        }
        // What already came through shows at once, with the page; the rest fill in as each add-on answers.
        fun ready(name: String): List<Stream>? = early[name]?.takeIf { it.isCompleted && !it.isCancelled }
            ?.let { runCatching { it.getCompleted() }.getOrNull() }?.takeIf { it.isNotEmpty() }
        answers = asks.map { (name, _) ->
            ready(name)?.let { AddonStreams(name, it, loading = false, failed = false) } ?: AddonStreams(name, emptyList(), loading = true, failed = false)
        }
        jobs = asks.mapIndexed { index, (name, ask) ->
            if (ready(name) != null) return@mapIndexed scope.launch { }
            scope.launch {
                // An answer asked for ahead of time is used when it came through; otherwise ask again.
                val result = runCatching { early[name]?.let { runCatching { it.await() }.getOrNull()?.takeIf { l -> l.isNotEmpty() } } ?: ask() }
                if (request !== req) return@launch
                answers = answers.toMutableList().also {
                    it[index] = AddonStreams(name, result.getOrDefault(emptyList()), loading = false, failed = result.isFailure)
                }
            }
        }
    }

    /** The viewer's own servers are asked first, then the add-ons, then the plugin providers. */
    private fun asks(req: StreamRequest): List<Pair<String, suspend () -> List<Stream>>> =
        media().servers.map { server -> server.name to suspend { media().streams(server, req.meta, req.video) } } +
            store().addons.filter { it.serves("stream", req.type, req.videoId) }
                .map { addon -> addon.name to suspend { store().streams(addon, req.type, req.videoId) } } +
            plugins().sources(req.type).map { (repository, provider) ->
                provider.name to suspend { plugins().streams(repository, provider, req.meta, req.video) }
            }

    /** Looks for sources ahead of time: the next episode while one plays, or what Play would open on a title's page. */
    fun preload(meta: MetaDetail, video: Video?) {
        val req = StreamRequest(meta, video)
        if (ahead?.first == req.videoId && System.currentTimeMillis() - aheadAt < AHEAD_FRESH_MS) return
        ahead?.second?.values?.forEach { it.cancel() }
        aheadAt = System.currentTimeMillis()
        ahead = req.videoId to asks(req).associate { (name, ask) ->
            name to scope.async {
                runCatching { ask() }.getOrDefault(emptyList()).also { list -> runCatching { found?.invoke(list) } }
            }
        }
    }

    /** After a start that failed: true when autoplay may try another source. */
    fun retry(tries: Int): Boolean {
        if (request == null || tried.size >= tries) return false
        autoplayHandled = false
        return true
    }

    fun close() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        request = null
        answers = emptyList()
        played = null
    }
}

/** What the player is playing: the source, the names shown, the title and episode, and where to start. */
data class PlayRequest(
    val stream: Stream,
    val title: String,
    val subtitle: String?,
    val meta: MetaDetail? = null,
    val video: Video? = null,
    val startMs: Long = 0L,
    /** The length [startMs] was measured against, so it can be moved to the same share of this file. */
    val startLengthMs: Long = 0L,
    /** Started by Morivia rather than picked by the viewer, so another source may be tried if it fails. */
    val auto: Boolean = false,
    /** Which engine plays it: null follows the profile's player choice. */
    val mpv: Boolean? = null,
    /** Raised to start the same request again in a fresh player. */
    val attempt: Int = 0,
    /** Opens the Watch party panel as soon as the standard player starts. */
    val openParty: Boolean = false,
    /** The standard player could not play this video, so MPV keeps it whatever trouble it has with it. */
    val standardFailed: Boolean = false,
    /** The subtitle track MPV was showing when it handed the video over, for the standard player to show too. */
    val subtitlePick: SubtitlePick? = null,
    /** The live channel playing, by its key; channel up and down move along the list it came from. */
    val channel: String? = null,
    /** Dolby Vision profile 5 on a screen without Dolby Vision: MPV rebuilds the colours with libplacebo. */
    val reshapeDolbyVision: Boolean = false,
    /** The sound could not go out undecoded, so this run decodes it in the app. */
    val decodedAudio: Boolean = false,
) {
    val type: String? get() = meta?.type
    val videoId: String? get() = video?.id ?: meta?.id

    /** The episode after this one, in season order; specials are left out. */
    val nextVideo: Video? get() = video?.let { meta?.videoAfter(it) }
}

private val DEBRID_IN_LINK = Regex("""/(torbox|premiumize|realdebrid|real-debrid|alldebrid|debridlink|debrid-link|offcloud|putio|easydebrid)/""", RegexOption.IGNORE_CASE)
private val HASH_IN_LINK = Regex("""/([0-9a-fA-F]{40})(?:/|$)""")
private val UNCACHED_MARK = Regex("""\[(?:RD|TB|PM|AD|DL|ED|OC|PO)?\s*download\]|\buncached\b|\bnot cached\b|⏳""", RegexOption.IGNORE_CASE)

/**
 * How the add-ons' sources have done since the app opened. An add-on whose sources failed to start
 * twice in a row is tried last when Morivia picks a source by itself; one that works is trusted again.
 */
object SourceHealth {
    private val failures = mutableMapOf<String, Int>()

    fun failed(addon: String) { failures[addon] = (failures[addon] ?: 0) + 1 }

    fun worked(addon: String) { failures.remove(addon) }

    fun shaky(addon: String): Boolean = (failures[addon] ?: 0) >= 2
}

/** How long sources asked for ahead of time are used before they are asked for again. */
private const val AHEAD_FRESH_MS = 10 * 60 * 1000L
