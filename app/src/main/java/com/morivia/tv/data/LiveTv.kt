package com.morivia.tv.data

import android.util.Xml
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPInputStream

/**
 * A place the viewer gets live channels from: an M3U playlist or an Xtream Codes login, from a
 * provider of their own. Morivia ships no channels and points to no provider.
 */
data class LiveSource(
    val id: String,
    val name: String,
    /** [M3U] or [XTREAM]. */
    val kind: String,
    /** The playlist's address, or the Xtream server. */
    val url: String,
    val user: String = "",
    val password: String = "",
    /** XMLTV guide; for Xtream it is found from the login when left empty. */
    val guide: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("kind", kind).put("url", url)
        .put("user", user).put("password", password).put("guide", guide)

    /** The Xtream server without a trailing slash. */
    val server: String get() = url.trimEnd('/')

    companion object {
        const val M3U = "m3u"
        const val XTREAM = "xtream"

        fun from(o: JSONObject) = LiveSource(
            o.optString("id"), o.optString("name"), o.optString("kind", M3U), o.optString("url"),
            o.optString("user"), o.optString("password"), o.optString("guide"),
        )
    }
}

data class LiveChannel(
    /** Unique in the app: the source's id and the channel's own. */
    val key: String,
    val sourceId: String,
    val name: String,
    val logo: String?,
    val group: String,
    val url: String,
    /** The id the guide knows the channel by. */
    val guideId: String?,
    /** Days back the provider keeps, for catch-up; 0 when it keeps none. */
    val archiveDays: Int,
    /** Xtream's stream number, for catch-up addresses. */
    val streamId: String? = null,
    /** Unlocks the channel when the provider protects it with ClearKey. */
    val clearKey: ClearKey? = null,
)

data class LiveProgramme(val start: Long, val end: Long, val title: String, val description: String?)

/**
 * The profile's live sources, their channels and guide. Sources are kept in the profile's settings,
 * per profile, so they follow the account to every TV and never mix between profiles.
 */
class LiveTvStore(private val settings: ProfileSettings) {
    var sources by mutableStateOf<List<LiveSource>>(emptyList())
        private set
    var channels by mutableStateOf<List<LiveChannel>>(emptyList())
        private set
    var favourites by mutableStateOf<Set<String>>(emptySet())
        private set
    var loading by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    /** Guide by the channel's guide id, a day back and two ahead. */
    var guide by mutableStateOf<Map<String, List<LiveProgramme>>>(emptyMap())
        private set
    private var loadedFor: String? = null
    /** The guide an M3U playlist names in its first line (url-tvg), by source. */
    private val playlistGuides = mutableMapOf<String, String>()

    private var profile = ""

    /** Switches to a profile's sources and favourites. */
    fun loadFor(profileId: String) {
        profile = profileId
        load()
    }

    private fun load() {
        val saved = settings.liveData(profile)
        sources = runCatching {
            val a = JSONArray(saved.optString("sources", "[]"))
            (0 until a.length()).map { LiveSource.from(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        favourites = runCatching {
            val a = JSONArray(saved.optString("favourites", "[]"))
            (0 until a.length()).map { a.getString(it) }.toSet()
        }.getOrDefault(emptySet())
        if (loadedFor != profile) {
            channels = emptyList()
            guide = emptyMap()
        }
    }

    private fun save() {
        settings.saveLiveData(
            profile,
            JSONObject()
                .put("sources", JSONArray(sources.map { it.toJson() }))
                .put("favourites", JSONArray(favourites.toList())),
        )
    }

    fun add(source: LiveSource) {
        sources = sources.filter { it.id != source.id } + source
        save()
        loadedFor = null
    }

    fun remove(id: String) {
        sources = sources.filter { it.id != id }
        favourites = favourites.filterNot { it.startsWith("$id|") }.toSet()
        channels = channels.filter { it.sourceId != id }
        save()
    }

    fun toggleFavourite(key: String) {
        favourites = if (key in favourites) favourites - key else favourites + key
        save()
    }

    fun favouriteChannels(): List<LiveChannel> = channels.filter { it.key in favourites }

    /** Reads the channels of every source, then the guide in the background. */
    suspend fun refresh(force: Boolean = false) {
        load()
        if (!force && loadedFor == profile && channels.isNotEmpty()) return
        if (sources.isEmpty()) {
            channels = emptyList()
            return
        }
        loading = true
        failed = false
        val read = sources.map { s -> runCatching { channelsOf(s) }.onFailure { android.util.Log.w("MoriviaLive", "A source could not be read: ${it.javaClass.simpleName}") }.getOrNull() }
        failed = read.any { it == null }
        channels = read.filterNotNull().flatten()
        loadedFor = profile
        loading = false
        guide = sources.map { s -> runCatching { guideOf(s) }.getOrDefault(emptyMap()) }.fold(emptyMap()) { a, b -> a + b }
    }

    /** What is on now, and next, on a channel. */
    fun nowAndNext(channel: LiveChannel, at: Long = System.currentTimeMillis()): Pair<LiveProgramme?, LiveProgramme?> {
        val list = channel.guideId?.let { guide[it] }.orEmpty()
        val now = list.firstOrNull { at in it.start until it.end }
        val next = list.firstOrNull { it.start >= (now?.end ?: at) }
        return now to next
    }

    fun programmes(channel: LiveChannel): List<LiveProgramme> = channel.guideId?.let { guide[it] }.orEmpty()

    /** The address of a programme that already aired, when the provider keeps an archive. */
    fun catchUp(channel: LiveChannel, programme: LiveProgramme): String? {
        if (channel.archiveDays <= 0 || programme.end > System.currentTimeMillis()) return null
        if (programme.start < System.currentTimeMillis() - channel.archiveDays * DAY_MS) return null
        val source = sources.firstOrNull { it.id == channel.sourceId } ?: return null
        val minutes = ((programme.end - programme.start) / 60_000L).coerceAtLeast(1)
        return when {
            source.kind == LiveSource.XTREAM && channel.streamId != null -> {
                val start = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).format(java.util.Date(programme.start))
                "${source.server}/timeshift/${source.user}/${source.password}/$minutes/$start/${channel.streamId}.ts"
            }
            // The common M3U form: the start time and length as query words.
            else -> {
                val joint = if ('?' in channel.url) "&" else "?"
                "${channel.url}${joint}utc=${programme.start / 1000}&lutc=${System.currentTimeMillis() / 1000}"
            }
        }
    }

    private suspend fun channelsOf(source: LiveSource): List<LiveChannel> = withContext(Dispatchers.IO) {
        when (source.kind) {
            LiveSource.XTREAM -> xtreamChannels(source)
            else -> MoriviaHttp.getText(source.url).let { text ->
                playlistGuide(text)?.let { playlistGuides[source.id] = it } ?: playlistGuides.remove(source.id)
                parseM3u(source.id, text)
            }
        }
    }

    private suspend fun xtreamChannels(source: LiveSource): List<LiveChannel> {
        val base = "${source.server}/player_api.php?username=${enc(source.user)}&password=${enc(source.password)}"
        val groups = runCatching {
            val a = JSONArray(MoriviaHttp.getText("$base&action=get_live_categories"))
            (0 until a.length()).associate { a.getJSONObject(it).let { c -> c.optString("category_id") to c.optString("category_name") } }
        }.getOrDefault(emptyMap())
        val a = JSONArray(MoriviaHttp.getText("$base&action=get_live_streams"))
        return (0 until a.length()).mapNotNull { i ->
            val c = a.optJSONObject(i) ?: return@mapNotNull null
            val id = c.optString("stream_id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            LiveChannel(
                key = "${source.id}|$id",
                sourceId = source.id,
                name = c.optString("name").trim(),
                logo = c.optString("stream_icon").takeIf { it.startsWith("http") },
                group = groups[c.optString("category_id")].orEmpty(),
                url = "${source.server}/live/${source.user}/${source.password}/$id.m3u8",
                guideId = c.optString("epg_channel_id").takeIf { it.isNotBlank() },
                archiveDays = if (c.optInt("tv_archive") == 1) c.optInt("tv_archive_duration") else 0,
                streamId = id,
            )
        }
    }

    private suspend fun guideOf(source: LiveSource): Map<String, List<LiveProgramme>> = withContext(Dispatchers.IO) {
        val address = source.guide.ifBlank {
            if (source.kind == LiveSource.XTREAM) "${source.server}/xmltv.php?username=${enc(source.user)}&password=${enc(source.password)}" else playlistGuides[source.id].orEmpty()
        }
        if (address.isBlank()) return@withContext emptyMap()
        val wanted = channels.filter { it.sourceId == source.id }.mapNotNull { it.guideId }.toSet()
        MoriviaHttp.stream(address) { input ->
            val raw = java.io.BufferedInputStream(input)
            raw.mark(2)
            val gz = raw.read() == 0x1f && raw.read() == 0x8b
            raw.reset()
            parseXmlTv(if (gz || address.endsWith(".gz")) GZIPInputStream(raw) else raw, wanted)
        }
    }

    companion object {
        private const val DAY_MS = 86_400_000L

        private fun enc(text: String) = java.net.URLEncoder.encode(text, "UTF-8")

        private val ATTRIBUTE = Regex("([\\w-]+)=\"([^\"]*)\"")

        /** The guide address in a playlist's #EXTM3U line (url-tvg or x-tvg-url); the first when several are listed. */
        fun playlistGuide(text: String): String? {
            val head = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
            if (!head.startsWith("#EXTM3U", ignoreCase = true)) return null
            val attrs = ATTRIBUTE.findAll(head).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
            return (attrs["url-tvg"] ?: attrs["x-tvg-url"])?.split(',')?.map { it.trim() }?.firstOrNull { it.startsWith("http") }
        }

        /** Reads an M3U playlist: #EXTINF lines with tvg-id, tvg-logo, group-title and catchup-days. */
        fun parseM3u(sourceId: String, text: String): List<LiveChannel> {
            val out = mutableListOf<LiveChannel>()
            var info: String? = null
            // Kodi-style lines between #EXTINF and the address: the ClearKey type and its keys or server.
            var licenseType: String? = null
            var licenseKey: String? = null
            text.lineSequence().map { it.trim() }.forEach { line ->
                when {
                    line.startsWith("#EXTINF", ignoreCase = true) -> { info = line; licenseType = null; licenseKey = null }
                    line.startsWith("#KODIPROP:", ignoreCase = true) -> {
                        val (name, value) = line.substringAfter(':').split('=', limit = 2).let { it[0].trim().lowercase() to it.getOrElse(1) { "" }.trim() }
                        when (name) {
                            "inputstream.adaptive.license_type" -> licenseType = value.lowercase()
                            "inputstream.adaptive.license_key" -> licenseKey = value
                        }
                    }
                    line.isEmpty() || line.startsWith("#") -> Unit
                    info != null -> {
                        val head = info!!
                        val attrs = ATTRIBUTE.findAll(head).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                        val name = head.substringAfterLast(',').trim().ifEmpty { attrs["tvg-name"].orEmpty() }
                        out += LiveChannel(
                            key = "$sourceId|${attrs["tvg-id"]?.takeIf { it.isNotBlank() } ?: line}",
                            sourceId = sourceId,
                            name = name,
                            logo = attrs["tvg-logo"]?.takeIf { it.startsWith("http") },
                            group = attrs["group-title"].orEmpty(),
                            url = line,
                            guideId = attrs["tvg-id"]?.takeIf { it.isNotBlank() },
                            archiveDays = (attrs["catchup-days"] ?: attrs["tvg-rec"])?.toIntOrNull() ?: 0,
                            clearKey = licenseKey?.takeIf { licenseType == null || "clearkey" in licenseType!! }
                                ?.let { ClearKey.parse(it.substringBefore('|')) },
                        )
                        info = null
                    }
                }
            }
            return out.distinctBy { it.key }
        }

        /** Reads an XMLTV guide, keeping only [wanted] channels from a day back to two days ahead. */
        fun parseXmlTv(input: java.io.InputStream, wanted: Set<String>): Map<String, List<LiveProgramme>> {
            val now = System.currentTimeMillis()
            val from = now - DAY_MS
            val to = now + 2 * DAY_MS
            val format = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            fun time(value: String?): Long? = value?.trim()?.let { v ->
                runCatching { format.parse(if (v.length > 14 && ' ' in v) v else v.take(14) + " +0000")?.time }.getOrNull()
            }
            val out = HashMap<String, MutableList<LiveProgramme>>()
            val parser = Xml.newPullParser()
            parser.setInput(input, null)
            var channel: String? = null
            var start: Long? = null
            var end: Long? = null
            var title: String? = null
            var desc: String? = null
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (parser.name) {
                        "programme" -> {
                            channel = parser.getAttributeValue(null, "channel")
                            start = time(parser.getAttributeValue(null, "start"))
                            end = time(parser.getAttributeValue(null, "stop"))
                            title = null
                            desc = null
                        }
                        "title" -> if (channel != null && title == null) title = parser.nextText()
                        "desc" -> if (channel != null && desc == null) desc = parser.nextText()
                    }
                } else if (event == XmlPullParser.END_TAG && parser.name == "programme") {
                    val c = channel
                    val s = start
                    val e = end
                    if (c != null && c in wanted && s != null && e != null && e > from && s < to) {
                        out.getOrPut(c) { mutableListOf() } += LiveProgramme(s, e, title.orEmpty(), desc)
                    }
                    channel = null
                }
                event = parser.next()
            }
            return out.mapValues { (_, list) -> list.sortedBy { it.start } }
        }
    }
}
