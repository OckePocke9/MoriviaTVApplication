package com.morivia.tv.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID

/** Jellyfin, Emby and Silo speak the same language; Plex has its own. */
enum class ServerKind(val label: String) { Jellyfin("Jellyfin"), Emby("Emby"), Plex("Plex"), Silo("Silo") }

data class ServerLibrary(val id: String, val name: String, val type: String, val enabled: Boolean)

data class MediaServer(
    val id: String,
    val kind: ServerKind,
    val name: String,
    val url: String,
    val token: String,
    val userId: String,
    val libraries: List<ServerLibrary>,
)

/** Which file on which server a stream came from, so watching can be reported back. */
data class ServerItem(val serverId: String, val itemId: String, val sourceId: String)

/** A Quick Connect code waiting to be approved. */
data class ServerCode(val code: String, val secret: String)

/** A Plex link code waiting to be approved. */
data class PlexPin(val id: Long, val code: String)

/** A Plex server this account can reach, with the first address that answered. */
data class PlexServer(val name: String, val url: String, val token: String, val relayed: Boolean)

/** A person in a Plex Home. */
data class PlexUser(val uuid: String, val name: String, val protected: Boolean)

class MediaServerException(message: String, val code: Int = 0) : Exception(message)

/** The viewer's own media servers: signing in, their libraries as catalog rows, and their files as sources. */
class MediaStore(private val context: Context, private val scope: CoroutineScope) {
    private var prefs: SharedPreferences? = null

    var servers by mutableStateOf<List<MediaServer>>(emptyList())
        private set

    /** Titles with an IMDb id are described by the add-ons rather than by the server. */
    var addonMetadata by mutableStateOf(true)
        private set

    var revision by mutableIntStateOf(0)
        private set

    private val device: String by lazy {
        val shared = context.getSharedPreferences("morivia_device", Context.MODE_PRIVATE)
        shared.getString("id", null) ?: UUID.randomUUID().toString().also { shared.edit { putString("id", it) } }
    }

    fun loadFor(profileId: String) {
        val p = context.getSharedPreferences("morivia_media_$profileId", Context.MODE_PRIVATE)
        prefs = p
        addonMetadata = p.getBoolean("addon_metadata", true)
        servers = runCatching { JSONArray(p.getString("servers", "[]")).objectList().mapNotNull(::read) }.getOrDefault(emptyList())
        revision++
    }

    fun deleteFor(profileId: String) {
        context.getSharedPreferences("morivia_media_$profileId", Context.MODE_PRIVATE).edit { clear() }
    }

    private fun read(o: JSONObject): MediaServer? {
        val kind = ServerKind.entries.firstOrNull { it.name == o.optString("kind") } ?: return null
        return MediaServer(
            id = o.optString("id"), kind = kind, name = o.optString("name"), url = o.optString("url"),
            token = o.optString("token"), userId = o.optString("user"),
            libraries = o.optJSONArray("libraries").objectList().map {
                ServerLibrary(it.optString("id"), it.optString("name"), it.optString("type"), it.optBoolean("on", true))
            },
        )
    }

    private fun save(list: List<MediaServer>) {
        servers = list
        val array = JSONArray()
        list.forEach { s ->
            val libraries = JSONArray()
            s.libraries.forEach { libraries.put(JSONObject().put("id", it.id).put("name", it.name).put("type", it.type).put("on", it.enabled)) }
            array.put(
                JSONObject().put("id", s.id).put("kind", s.kind.name).put("name", s.name).put("url", s.url)
                    .put("token", s.token).put("user", s.userId).put("libraries", libraries),
            )
        }
        prefs?.edit { putString("servers", array.toString()) }
        revision++
    }

    fun changeAddonMetadata(value: Boolean) {
        addonMetadata = value
        prefs?.edit { putBoolean("addon_metadata", value) }
        revision++
    }

    fun remove(server: MediaServer) = save(servers.filter { it.id != server.id })

    fun toggle(server: MediaServer, libraryId: String) {
        save(
            servers.map { s ->
                if (s.id != server.id) s else s.copy(libraries = s.libraries.map { if (it.id == libraryId) it.copy(enabled = !it.enabled) else it })
            },
        )
    }

    /** Reads the library list again, keeping what the viewer switched off. */
    suspend fun refresh(server: MediaServer) {
        val found = libraries(server)
        val off = server.libraries.filter { !it.enabled }.map { it.id }.toSet()
        save(servers.map { if (it.id == server.id) it.copy(libraries = found.map { l -> l.copy(enabled = l.id !in off) }) else it })
    }

    private suspend fun add(server: MediaServer) {
        val ready = server.copy(libraries = libraries(server))
        // Signing in again to the same server replaces it.
        save(servers.filter { it.url != ready.url || it.kind != ready.kind } + ready)
    }

    // Requests ------------------------------------------------------------------------------

    private fun authorization(token: String?): String {
        val name = Build.MODEL.orEmpty().replace("\"", "").ifBlank { "TV" }
        val base = "MediaBrowser Client=\"MoriviaTV\", Device=\"$name\", DeviceId=\"$device\", Version=\"${com.morivia.tv.BuildConfig.VERSION_NAME}\""
        return if (token == null) base else "$base, Token=\"$token\""
    }

    private fun jellyfin(url: String, token: String?): Request.Builder = Request.Builder()
        .url(url)
        .header("Accept", "application/json")
        .header("Authorization", authorization(token))
        .header("X-Emby-Authorization", authorization(token))
        .apply { if (token != null) header("X-Emby-Token", token) }

    private fun plex(url: String, token: String?): Request.Builder = Request.Builder()
        .url(url)
        .header("Accept", "application/json")
        .header("X-Plex-Product", "MoriviaTV")
        .header("X-Plex-Client-Identifier", device)
        .header("X-Plex-Device-Name", "Morivia TV")
        .apply { if (token != null) header("X-Plex-Token", token) }

    private suspend fun send(request: Request): String = withContext(Dispatchers.IO) {
        MoriviaHttp.client.newCall(request).execute().use {
            val body = it.body?.string().orEmpty()
            if (!it.isSuccessful) throw MediaServerException("HTTP ${it.code}", it.code)
            body
        }
    }

    private suspend fun get(server: MediaServer, path: String): JSONObject {
        val url = server.url + path
        val request = if (server.kind == ServerKind.Plex) plex(url, server.token) else jellyfin(url, server.token)
        return JSONObject(send(request.build()))
    }

    private fun json(value: JSONObject) = value.toString().toRequestBody("application/json".toMediaType())

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")

    private fun clean(address: String): String {
        val trimmed = address.trim().trimEnd('/')
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"
    }

    // Signing in: Jellyfin, Emby, Silo -------------------------------------------------------

    private suspend fun serverName(url: String, kind: ServerKind): String = runCatching {
        JSONObject(send(jellyfin("$url/System/Info/Public", null).build())).optString("ServerName")
    }.getOrNull()?.ifBlank { null } ?: kind.label

    /** The password is only used here; the server gives back a token that is kept instead. */
    suspend fun signIn(kind: ServerKind, address: String, user: String, password: String) {
        val url = clean(address)
        val body = JSONObject().put("Username", user).put("Pw", password)
        val answer = JSONObject(send(jellyfin("$url/Users/AuthenticateByName", null).post(json(body)).build()))
        keep(kind, url, answer)
    }

    private suspend fun keep(kind: ServerKind, url: String, answer: JSONObject) {
        val token = answer.optString("AccessToken")
        val user = answer.optJSONObject("User")?.optString("Id").orEmpty()
        if (token.isBlank() || user.isBlank()) throw MediaServerException("No session")
        add(MediaServer(UUID.randomUUID().toString().take(8), kind, serverName(url, kind), url, token, user, emptyList()))
    }

    suspend fun startQuickConnect(address: String): ServerCode {
        val url = clean(address)
        val answer = JSONObject(send(jellyfin("$url/QuickConnect/Initiate", null).post(ByteArray(0).toRequestBody()).build()))
        return ServerCode(answer.getString("Code"), answer.getString("Secret"))
    }

    /** True once the code was approved and the server was added. */
    suspend fun checkQuickConnect(kind: ServerKind, address: String, code: ServerCode): Boolean {
        val url = clean(address)
        val state = JSONObject(send(jellyfin("$url/QuickConnect/Connect?secret=${encode(code.secret)}", null).build()))
        if (!state.optBoolean("Authenticated")) return false
        val body = JSONObject().put("Secret", code.secret)
        keep(kind, url, JSONObject(send(jellyfin("$url/Users/AuthenticateWithQuickConnect", null).post(json(body)).build())))
        return true
    }

    // Signing in: Plex ----------------------------------------------------------------------

    suspend fun startPlexPin(): PlexPin {
        val answer = JSONObject(send(plex("$PLEX/pins", null).post(ByteArray(0).toRequestBody()).build()))
        return PlexPin(answer.getLong("id"), answer.getString("code"))
    }

    /** The account token once the code was entered at plex.tv/link, else null. */
    suspend fun checkPlexPin(pin: PlexPin): String? {
        val answer = JSONObject(send(plex("$PLEX/pins/${pin.id}", null).build()))
        return if (answer.isNull("authToken")) null else answer.optString("authToken").ifBlank { null }
    }

    suspend fun plexUsers(token: String): List<PlexUser> = runCatching {
        val text = send(plex("$PLEX/home/users", token).build())
        JSONObject(text).optJSONArray("users").objectList().map {
            PlexUser(it.optString("uuid"), it.optString("title"), it.optBoolean("protected"))
        }
    }.getOrDefault(emptyList())

    /** The token for another person in the Plex Home. */
    suspend fun plexSwitch(token: String, user: PlexUser, pin: String?): String {
        val query = if (pin.isNullOrBlank()) "" else "?pin=${encode(pin)}"
        val answer = JSONObject(send(plex("$PLEX/home/users/${user.uuid}/switch$query", token).post(ByteArray(0).toRequestBody()).build()))
        return answer.getString("authToken")
    }

    /** The servers this account can use, each at the best address that answers: home network first, relay last. */
    suspend fun plexServers(token: String): List<PlexServer> {
        val text = send(plex("$PLEX/resources?includeHttps=1&includeRelay=1", token).build())
        return coroutineScope {
            JSONArray(text).objectList()
                .filter { "server" in it.optString("provides") }
                .map { resource ->
                    async {
                        val access = resource.optString("accessToken").ifBlank { token }
                        val connections = resource.optJSONArray("connections").objectList()
                            .sortedBy { if (it.optBoolean("relay")) 2 else if (it.optBoolean("local")) 0 else 1 }
                        for (connection in connections) {
                            val uri = connection.optString("uri").trimEnd('/')
                            val answers = runCatching { send(plex("$uri/identity", access).build()) }.isSuccess
                            if (answers) return@async PlexServer(resource.optString("name"), uri, access, connection.optBoolean("relay"))
                        }
                        null
                    }
                }.awaitAll().filterNotNull()
        }
    }

    suspend fun addPlex(server: PlexServer) {
        add(MediaServer(UUID.randomUUID().toString().take(8), ServerKind.Plex, server.name, server.url, server.token, "", emptyList()))
    }

    // Libraries as catalogs -------------------------------------------------------------------

    private suspend fun libraries(server: MediaServer): List<ServerLibrary> {
        if (server.kind == ServerKind.Plex) {
            val container = get(server, "/library/sections").optJSONObject("MediaContainer")
            return container?.optJSONArray("Directory").objectList().mapNotNull {
                val type = when (it.optString("type")) {
                    "movie" -> "movie"
                    "show" -> "series"
                    else -> return@mapNotNull null
                }
                ServerLibrary(it.optString("key"), it.optString("title"), type, true)
            }
        }
        return get(server, "/Users/${server.userId}/Views").optJSONArray("Items").objectList().mapNotNull {
            val type = when (it.optString("CollectionType")) {
                "movies" -> "movie"
                "tvshows" -> "series"
                else -> return@mapNotNull null
            }
            ServerLibrary(it.optString("Id"), it.optString("Name"), type, true)
        }
    }

    /** Each server's switched-on libraries, shaped like an add-on so Home, See All and Search can use them. */
    fun sources(): List<Addon> = servers.mapNotNull { server ->
        val catalogs = server.libraries.filter { it.enabled }.map {
            AddonCatalog(it.type, it.id, it.name, listOf(CatalogExtra("skip", false, emptyList()), CatalogExtra("search", false, emptyList())))
        }
        if (catalogs.isEmpty()) {
            null
        } else {
            Addon(
                manifestUrl = "$SOURCE_PREFIX${server.id}/manifest.json", id = SOURCE_PREFIX + server.id, version = "1",
                name = server.name, description = "", logo = null, types = listOf("movie", "series"), idPrefixes = null,
                resources = emptyList(), catalogs = catalogs, rawManifest = "",
            )
        }
    }

    private fun server(id: String): MediaServer? = servers.firstOrNull { it.id == id }

    suspend fun titles(addon: Addon, catalog: AddonCatalog, extras: Map<String, String>): List<MetaPreview> {
        val server = server(addon.id.removePrefix(SOURCE_PREFIX)) ?: return emptyList()
        val start = extras["skip"]?.toIntOrNull() ?: 0
        val search = extras["search"]
        if (server.kind == ServerKind.Plex) {
            val path = "/library/sections/${catalog.id}/all?sort=addedAt:desc&includeGuids=1" +
                "&X-Plex-Container-Start=$start&X-Plex-Container-Size=$PAGE" +
                (search?.let { "&title=${encode(it)}" } ?: "")
            return metadata(get(server, path)).map { plexPreview(server, it) }
        }
        val path = "/Users/${server.userId}/Items?ParentId=${catalog.id}&Recursive=true" +
            "&IncludeItemTypes=${if (catalog.type == "movie") "Movie" else "Series"}&Fields=$FIELDS" +
            "&SortBy=DateCreated&SortOrder=Descending&StartIndex=$start&Limit=$PAGE" +
            (search?.let { "&SearchTerm=${encode(it)}" } ?: "")
        return get(server, path).optJSONArray("Items").objectList().map { jellyfinPreview(server, it) }
    }

    private fun itemKey(server: MediaServer, itemId: String) = "$ID_PREFIX${server.id}:$itemId"

    private fun imdbOf(o: JSONObject): String? {
        val providers = o.optJSONObject("ProviderIds") ?: return null
        return providers.optString("Imdb").ifBlank { providers.optString("IMDB") }.takeIf { it.startsWith("tt") }
    }

    private fun plexImdb(o: JSONObject): String? = o.optJSONArray("Guid").objectList()
        .firstNotNullOfOrNull { it.optString("id").takeIf { id -> id.startsWith("imdb://") }?.removePrefix("imdb://") }

    private fun jellyfinImage(server: MediaServer, itemId: String, kind: String, width: Int) =
        "${server.url}/Items/$itemId/Images/$kind?maxWidth=$width&api_key=${server.token}"

    private fun plexImage(server: MediaServer, path: String): String? =
        path.takeIf { it.isNotBlank() }?.let { "${server.url}$it?X-Plex-Token=${server.token}" }

    private fun jellyfinPreview(server: MediaServer, o: JSONObject): MetaPreview {
        val id = o.optString("Id")
        val imdb = imdbOf(o)?.takeIf { addonMetadata }
        return MetaPreview(
            id = imdb ?: itemKey(server, id),
            type = if (o.optString("Type") == "Series") "series" else "movie",
            name = o.optString("Name"),
            poster = jellyfinImage(server, id, "Primary", 400),
            background = jellyfinImage(server, id, "Backdrop", 1280).takeIf { (o.optJSONArray("BackdropImageTags")?.length() ?: 0) > 0 },
            description = o.optString("Overview").ifBlank { null },
            releaseInfo = o.optInt("ProductionYear").takeIf { it > 0 }?.toString(),
            genres = o.optJSONArray("Genres").strings(),
        )
    }

    private fun plexPreview(server: MediaServer, o: JSONObject): MetaPreview {
        val imdb = plexImdb(o)?.takeIf { addonMetadata }
        return MetaPreview(
            id = imdb ?: itemKey(server, o.optString("ratingKey")),
            type = if (o.optString("type") == "show") "series" else "movie",
            name = o.optString("title"),
            poster = plexImage(server, o.optString("thumb")),
            background = plexImage(server, o.optString("art")),
            description = o.optString("summary").ifBlank { null },
            releaseInfo = o.optInt("year").takeIf { it > 0 }?.toString(),
            genres = o.optJSONArray("Genre").objectList().map { it.optString("tag") },
        )
    }

    private fun metadata(o: JSONObject): List<JSONObject> = o.optJSONObject("MediaContainer")?.optJSONArray("Metadata").objectList()

    // Title pages -----------------------------------------------------------------------------

    /** Details from the server itself, for titles known only to it ("ms:server:item"). */
    suspend fun meta(type: String, id: String): MetaDetail? {
        val (serverId, itemId) = id.removePrefix(ID_PREFIX).split(':', limit = 2).takeIf { it.size == 2 } ?: return null
        val server = server(serverId) ?: return null
        return runCatching {
            if (server.kind == ServerKind.Plex) plexMeta(server, itemId, type, id) else jellyfinMeta(server, itemId, type, id)
        }.getOrNull()
    }

    private suspend fun jellyfinMeta(server: MediaServer, itemId: String, type: String, key: String): MetaDetail {
        val o = get(server, "/Users/${server.userId}/Items/$itemId")
        val preview = jellyfinPreview(server, o).copy(id = key)
        val videos = if (type == "series") {
            get(server, "/Shows/$itemId/Episodes?userId=${server.userId}&Fields=Overview").optJSONArray("Items").objectList().map { e ->
                val season = e.optInt("ParentIndexNumber")
                val number = e.optInt("IndexNumber")
                Video(
                    id = "$key:$season:$number",
                    title = e.optString("Name"),
                    season = season,
                    episode = number,
                    overview = e.optString("Overview").ifBlank { null },
                    thumbnail = jellyfinImage(server, e.optString("Id"), "Primary", 400),
                    released = e.optString("PremiereDate").take(10).ifBlank { null },
                )
            }
        } else {
            emptyList()
        }
        val people = o.optJSONArray("People").objectList()
        val minutes = o.optLong("RunTimeTicks") / (TICKS_PER_MS * 60_000)
        return MetaDetail.from(preview).copy(
            videos = videos,
            runtime = minutes.takeIf { it > 0 }?.let { "$it min" },
            ageRating = o.optString("OfficialRating").ifBlank { null },
            cast = people.filter { it.optString("Type") == "Actor" }.map { it.optString("Name") }.take(20),
            directors = people.filter { it.optString("Type") == "Director" }.map { it.optString("Name") },
            source = server.name,
        )
    }

    private suspend fun plexMeta(server: MediaServer, itemId: String, type: String, key: String): MetaDetail {
        val o = metadata(get(server, "/library/metadata/$itemId?includeGuids=1")).first()
        val preview = plexPreview(server, o).copy(id = key)
        val videos = if (type == "series") {
            metadata(get(server, "/library/metadata/$itemId/allLeaves")).map { e ->
                val season = e.optInt("parentIndex")
                val number = e.optInt("index")
                Video(
                    id = "$key:$season:$number",
                    title = e.optString("title"),
                    season = season,
                    episode = number,
                    overview = e.optString("summary").ifBlank { null },
                    thumbnail = plexImage(server, e.optString("thumb")),
                    released = e.optString("originallyAvailableAt").ifBlank { null },
                )
            }
        } else {
            emptyList()
        }
        val minutes = o.optLong("duration") / 60_000
        return MetaDetail.from(preview).copy(
            videos = videos,
            runtime = minutes.takeIf { it > 0 }?.let { "$it min" },
            ageRating = o.optString("contentRating").ifBlank { null },
            cast = o.optJSONArray("Role").objectList().map { it.optString("tag") }.take(20),
            directors = o.optJSONArray("Director").objectList().map { it.optString("tag") },
            source = server.name,
        )
    }

    // Sources ---------------------------------------------------------------------------------

    /** The server's own files for a movie or an episode. */
    suspend fun streams(server: MediaServer, meta: MetaDetail, video: Video?): List<Stream> {
        val own = meta.id.takeIf { it.startsWith("$ID_PREFIX${server.id}:") }?.substringAfterLast(':')
        if (meta.id.startsWith(ID_PREFIX) && own == null) return emptyList()
        if (own == null && !meta.id.startsWith("tt")) return emptyList()
        return if (server.kind == ServerKind.Plex) plexStreams(server, own, meta, video) else jellyfinStreams(server, own, meta, video)
    }

    private suspend fun jellyfinStreams(server: MediaServer, own: String?, meta: MetaDetail, video: Video?): List<Stream> {
        val type = if (video == null) "Movie" else "Series"
        val title = own ?: get(
            server,
            "/Users/${server.userId}/Items?Recursive=true&IncludeItemTypes=$type&Fields=ProviderIds&Limit=20&SearchTerm=${encode(meta.name)}",
        ).optJSONArray("Items").objectList().firstOrNull { imdbOf(it) == meta.id }?.optString("Id") ?: return emptyList()
        val item = if (video == null) {
            title
        } else {
            get(server, "/Shows/$title/Episodes?userId=${server.userId}&season=${video.season}").optJSONArray("Items").objectList()
                .firstOrNull { it.optInt("ParentIndexNumber") == video.season && it.optInt("IndexNumber") == video.episode }
                ?.optString("Id") ?: return emptyList()
        }
        return get(server, "/Users/${server.userId}/Items/$item?Fields=MediaSources").optJSONArray("MediaSources").objectList().map { source ->
            val id = source.optString("Id")
            val container = source.optString("Container").substringBefore(',')
            val height = source.optJSONArray("MediaStreams").objectList().firstOrNull { it.optString("Type") == "Video" }?.optInt("Height") ?: 0
            stream(
                server,
                name = source.optString("Name").ifBlank { meta.name },
                details = listOfNotNull(linesLabel(height), container.uppercase().ifBlank { null }, sizeLabel(source.optLong("Size"))),
                bytes = source.optLong("Size"),
                url = "${server.url}/Videos/$item/stream?static=true&mediaSourceId=$id&api_key=${server.token}",
                item = ServerItem(server.id, item, id),
            )
        }
    }

    private suspend fun plexStreams(server: MediaServer, own: String?, meta: MetaDetail, video: Video?): List<Stream> {
        val title = own ?: run {
            val wanted = if (video == null) "movie" else "show"
            get(server, "/hubs/search?includeGuids=1&limit=20&query=${encode(meta.name)}")
                .optJSONObject("MediaContainer")?.optJSONArray("Hub").objectList()
                .flatMap { it.optJSONArray("Metadata").objectList() }
                .firstOrNull { it.optString("type") == wanted && plexImdb(it) == meta.id }
                ?.optString("ratingKey")
        } ?: return emptyList()
        val item = if (video == null) {
            metadata(get(server, "/library/metadata/$title")).firstOrNull()
        } else {
            metadata(get(server, "/library/metadata/$title/allLeaves"))
                .firstOrNull { it.optInt("parentIndex") == video.season && it.optInt("index") == video.episode }
        } ?: return emptyList()
        val key = item.optString("ratingKey")
        return item.optJSONArray("Media").objectList().mapNotNull { media ->
            val part = media.optJSONArray("Part").objectList().firstOrNull() ?: return@mapNotNull null
            val resolution = media.optString("videoResolution").let { if (it.all(Char::isDigit) && it.isNotBlank()) "${it}p" else it.uppercase() }
            stream(
                server,
                name = resolution.ifBlank { meta.name },
                details = listOfNotNull(media.optString("container").uppercase().ifBlank { null }, sizeLabel(part.optLong("size"))),
                bytes = part.optLong("size"),
                url = "${server.url}${part.optString("key")}?X-Plex-Token=${server.token}",
                item = ServerItem(server.id, key, part.optString("id")),
            )
        }
    }

    private fun stream(server: MediaServer, name: String, details: List<String>, url: String, item: ServerItem, bytes: Long) = Stream(
        addon = server.name, name = name, description = details.joinToString("  ·  "), url = url, externalUrl = null,
        ytId = null, infoHash = null, headers = emptyMap(), bingeGroup = "${server.id}", server = item,
        videoSize = bytes.takeIf { it > 0 },
    )

    // Watching ---------------------------------------------------------------------------------

    /** Tells the server where playback is, so its other apps carry on from the same place. */
    fun report(item: ServerItem, action: String, positionMs: Long, durationMs: Long) {
        val server = server(item.serverId) ?: return
        scope.launch {
            runCatching {
                if (server.kind == ServerKind.Plex) {
                    val state = when (action) {
                        "start" -> "playing"
                        "pause" -> "paused"
                        else -> "stopped"
                    }
                    send(
                        plex(
                            "${server.url}/:/timeline?ratingKey=${item.itemId}&key=%2Flibrary%2Fmetadata%2F${item.itemId}" +
                                "&state=$state&time=$positionMs&duration=$durationMs",
                            server.token,
                        ).build(),
                    )
                } else {
                    val path = when (action) {
                        "start" -> "/Sessions/Playing"
                        "pause" -> "/Sessions/Playing/Progress"
                        else -> "/Sessions/Playing/Stopped"
                    }
                    val body = JSONObject()
                        .put("ItemId", item.itemId)
                        .put("MediaSourceId", item.sourceId)
                        .put("PositionTicks", positionMs * TICKS_PER_MS)
                        .put("IsPaused", action == "pause")
                        .put("PlayMethod", "DirectStream")
                    send(jellyfin(server.url + path, server.token).post(json(body)).build())
                }
            }
        }
    }

    /** What the server says was watched or started, for titles that have an IMDb id. */
    suspend fun history(server: MediaServer): TrackHistory {
        val watched = HashSet<String>()
        val progress = ArrayList<WatchEntry>()
        fun note(videoId: String, title: MetaPreview, season: Int?, episode: Int?, name: String?, done: Boolean, position: Long, duration: Long, at: Long) {
            if (done) {
                watched.add(videoId)
            } else if (position > 0 && duration > 0) {
                progress.add(WatchEntry(videoId, title, season, episode, name, null, position, duration, at))
            }
        }
        val now = System.currentTimeMillis()
        if (server.kind == ServerKind.Plex) {
            server.libraries.filter { it.enabled }.forEach { library ->
                val movie = library.type == "movie"
                val shows = if (movie) emptyMap() else {
                    metadata(get(server, "/library/sections/${library.id}/all?includeGuids=1"))
                        .mapNotNull { s -> plexImdb(s)?.let { s.optString("ratingKey") to (it to s.optString("title")) } }.toMap()
                }
                val path = "/library/sections/${library.id}/all?includeGuids=1" + if (movie) "" else "&type=4"
                metadata(get(server, path)).forEach { o ->
                    val done = o.optInt("viewCount") > 0
                    val position = o.optLong("viewOffset")
                    if (!done && position <= 0) return@forEach
                    val show = if (movie) null else shows[o.optString("grandparentRatingKey")]
                    val imdb = if (movie) plexImdb(o) else show?.first
                    if (imdb == null) return@forEach
                    val season = if (movie) null else o.optInt("parentIndex")
                    val episode = if (movie) null else o.optInt("index")
                    val title = trackedTitle(imdb, movie, show?.second ?: o.optString("title"), o.optInt("year"))
                    note(
                        if (movie) imdb else "$imdb:$season:$episode", title, season, episode,
                        if (movie) null else o.optString("title"), done && position <= 0, position, o.optLong("duration"), now,
                    )
                }
            }
        } else {
            val base = "/Users/${server.userId}/Items?Recursive=true&Fields=ProviderIds&EnableUserData=true"
            val shows = get(server, "$base&IncludeItemTypes=Series").optJSONArray("Items").objectList()
                .mapNotNull { s -> imdbOf(s)?.let { s.optString("Id") to (it to s.optString("Name")) } }.toMap()
            listOf("IsPlayed", "IsResumable").forEach { filter ->
                get(server, "$base&IncludeItemTypes=Movie,Episode&Filters=$filter").optJSONArray("Items").objectList().forEach { o ->
                    val movie = o.optString("Type") == "Movie"
                    val show = if (movie) null else shows[o.optString("SeriesId")]
                    val imdb = if (movie) imdbOf(o) else show?.first
                    if (imdb == null) return@forEach
                    val season = if (movie) null else o.optInt("ParentIndexNumber")
                    val episode = if (movie) null else o.optInt("IndexNumber")
                    val data = o.optJSONObject("UserData")
                    val position = (data?.optLong("PlaybackPositionTicks") ?: 0) / TICKS_PER_MS
                    note(
                        if (movie) imdb else "$imdb:$season:$episode",
                        trackedTitle(imdb, movie, show?.second ?: o.optString("Name"), o.optInt("ProductionYear")),
                        season, episode, if (movie) null else o.optString("Name"),
                        data?.optBoolean("Played") == true && position <= 0, position, o.optLong("RunTimeTicks") / TICKS_PER_MS, now,
                    )
                }
            }
        }
        return TrackHistory(watched, progress)
    }

    companion object {
        const val SOURCE_PREFIX = "morivia.media."
        const val ID_PREFIX = "ms:"
        const val PLEX_PAGE = "https://plex.tv/link"
        private const val PLEX = "https://plex.tv/api/v2"
        private const val PAGE = 50
        private const val FIELDS = "ProviderIds,Overview,Genres,ProductionYear,BackdropImageTags"
        private const val TICKS_PER_MS = 10_000L
    }
}

/** A file's size the way the source list reads it: in MB below a gigabyte, so a short film is not "0.0 GB". */
internal fun sizeLabel(bytes: Long): String? = when {
    bytes <= 0 -> null
    bytes < 1_000_000_000 -> "${(bytes / 1_000_000).coerceAtLeast(1)} MB"
    else -> "%.1f GB".format(java.util.Locale.ROOT, bytes / 1e9)
}

/** The picture's line count as a release name states it, so the source list can show its quality. */
internal fun linesLabel(height: Int): String? = when {
    height <= 0 -> null
    height >= 1600 -> "2160p"
    height >= 900 -> "1080p"
    height >= 650 -> "720p"
    else -> "480p"
}
