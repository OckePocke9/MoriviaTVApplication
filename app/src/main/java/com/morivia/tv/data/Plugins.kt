package com.morivia.tv.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** One source provider of a plugin repository: a name and the script that finds streams. */
data class PluginProvider(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val types: List<String>,
    val script: String,
)

/** A repository the viewer added: Morivia's plugin format, described in docs/PLUGINS.md. */
data class PluginRepository(
    val url: String,
    val name: String,
    val version: String,
    val description: String,
    val providers: List<PluginProvider>,
)

class PluginException(message: String) : Exception(message)

/** The profile's plugin repositories and which of their providers are on. */
class PluginStore(private val context: Context) {
    private var profileId: String? = null

    var repositories by mutableStateOf<List<PluginRepository>>(emptyList())
        private set
    var enabled by mutableStateOf(true)
        private set
    private var off by mutableStateOf<Set<String>>(emptySet())

    private fun prefs(id: String) = context.stored("morivia_plugins_$id")

    private fun folder(id: String) = File(context.filesDir, "plugins/$id")

    fun loadFor(id: String) {
        profileId = id
        val p = prefs(id)
        enabled = p.getBoolean("enabled", true)
        off = p.getStringSet("off", emptySet()).orEmpty().toSet()
        repositories = runCatching {
            // One that cannot be read leaves the others standing.
            JSONArray(p.getString("repositories", "[]")).objectList().mapNotNull { o ->
                runCatching { parse(o.getString("url"), o.getJSONObject("manifest")) }.getOrNull()
            }
        }.getOrDefault(emptyList())
    }

    fun deleteFor(id: String) {
        prefs(id).edit { clear() }
        folder(id).deleteRecursively()
        if (id == profileId) {
            repositories = emptyList()
            off = emptySet()
        }
    }

    private fun key(repository: PluginRepository, provider: PluginProvider) = "${repository.url}|${provider.id}"

    fun isOn(repository: PluginRepository, provider: PluginProvider) = key(repository, provider) !in off

    fun setOn(repository: PluginRepository, provider: PluginProvider, value: Boolean) {
        off = if (value) off - key(repository, provider) else off + key(repository, provider)
        profileId?.let { prefs(it).edit { putStringSet("off", off) } }
    }

    fun changeEnabled(value: Boolean) {
        enabled = value
        profileId?.let { prefs(it).edit { putBoolean("enabled", value) } }
    }

    /** The providers to ask for a title of this type. */
    fun sources(type: String): List<Pair<PluginRepository, PluginProvider>> =
        if (!enabled) emptyList()
        else repositories.flatMap { r -> r.providers.filter { isOn(r, it) && (it.types.isEmpty() || type in it.types) }.map { r to it } }

    /**
     * An address as typed: a full web address of a repository's folder or manifest.json,
     * or the short form "owner/repository" for a GitHub repository.
     */
    fun address(typed: String): String {
        var text = typed.trim()
        if (Regex("^[A-Za-z0-9-]+/[A-Za-z0-9_.-]+$").matches(text)) text = "https://raw.githubusercontent.com/$text/HEAD/manifest.json"
        if (!text.startsWith("http://") && !text.startsWith("https://")) text = "https://$text"
        val url = text.toHttpUrlOrNull() ?: throw PluginException("address")
        return if (url.encodedPath.endsWith(".json")) url.toString() else url.toString().trimEnd('/') + "/manifest.json"
    }

    private suspend fun download(url: String, limit: Long): String = withContext(Dispatchers.IO) {
        MoriviaHttp.client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw PluginException("HTTP ${response.code}")
            val source = response.body?.source() ?: throw PluginException("empty")
            source.request(limit + 1)
            if (source.buffer.size > limit) throw PluginException("too large")
            response.body?.string().orEmpty()
        }
    }

    private fun parse(url: String, o: JSONObject): PluginRepository {
        if (o.optString("format") != FORMAT) throw PluginException("format")
        val base = url.toHttpUrl()
        val providers = o.optJSONArray("providers").objectList().mapNotNull { p ->
            val id = p.optString("id")
            val script = p.optString("script").takeIf { it.isNotBlank() }?.let { base.resolve(it)?.toString() }
            if (id.isBlank() || script == null) return@mapNotNull null
            val types = p.optJSONArray("types")
            PluginProvider(
                id = id,
                name = p.optString("name").ifBlank { id },
                version = p.optString("version", "1"),
                description = p.optString("description"),
                types = if (types == null) emptyList() else (0 until types.length()).map { types.optString(it) },
                script = script,
            )
        }.distinctBy { it.id }
        return PluginRepository(
            url = url,
            name = o.optString("name").ifBlank { base.host },
            version = o.optString("version", "1"),
            description = o.optString("description"),
            providers = providers,
        )
    }

    private fun fileFor(id: String, url: String): File {
        val hash = MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(folder(id), "$hash.js")
    }

    private val refreshed = HashSet<String>()

    /** Brings the repositories up to date, once per app start for each profile. One that can't be reached keeps its copy. */
    suspend fun refresh() {
        val id = profileId ?: return
        if (!refreshed.add(id)) return
        for (url in repositories.map { it.url }) {
            if (profileId != id) return
            try {
                add(url, onlyKnown = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The copy already here stays in use.
            }
        }
    }

    /** Fetches the scripts of repositories that came from the account and are not on this TV yet. */
    suspend fun fetchMissing() {
        val id = profileId ?: return
        for (repository in repositories.toList()) {
            if (profileId != id) return
            if (repository.providers.all { fileFor(id, it.script).exists() }) continue
            try {
                add(repository.url, onlyKnown = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Tried again at the next fetch.
            }
        }
    }

    /** Fetches a repository and its scripts, then adds it or replaces the copy already here. */
    suspend fun add(typed: String, onlyKnown: Boolean = false): PluginRepository {
        val id = profileId ?: throw PluginException("profile")
        val url = address(typed)
        val manifest = try {
            JSONObject(download(url, MANIFEST_LIMIT))
        } catch (e: org.json.JSONException) {
            throw PluginException("format")
        }
        val repository = parse(url, manifest)
        if (repository.providers.isEmpty()) throw PluginException("empty")
        val scripts = repository.providers.map { it to download(it.script, SCRIPT_LIMIT) }
        withContext(Dispatchers.IO) {
            folder(id).mkdirs()
            scripts.forEach { (provider, text) -> fileFor(id, provider.script).writeText(text) }
        }
        if (profileId != id) throw PluginException("profile")
        // Removed while it was being fetched: it stays removed.
        if (onlyKnown && repositories.none { it.url == url }) return repository
        val at = repositories.indexOfFirst { it.url == url }
        repositories = if (at < 0) repositories + repository else repositories.toMutableList().also { it[at] = repository }
        manifests[url] = manifest
        save()
        return repository
    }

    private val manifests = HashMap<String, JSONObject>()

    private fun save() {
        val id = profileId ?: return
        val stored = prefs(id).getString("repositories", "[]")
        val known = runCatching { JSONArray(stored).objectList().associate { it.getString("url") to it.getJSONObject("manifest") } }
            .getOrDefault(emptyMap())
        val array = JSONArray()
        repositories.forEach { r ->
            val manifest = manifests[r.url] ?: known[r.url] ?: return@forEach
            array.put(JSONObject().put("url", r.url).put("manifest", manifest))
        }
        prefs(id).edit { putString("repositories", array.toString()) }
    }

    /** Puts the repositories named in [urls] in that order; others keep their place at the end. */
    fun arrange(urls: List<String>) {
        repositories = repositories.sortedBy { urls.indexOf(it.url).let { at -> if (at < 0) Int.MAX_VALUE else at } }
        save()
    }

    fun remove(repository: PluginRepository) {
        val id = profileId ?: return
        repository.providers.forEach { fileFor(id, it.script).delete() }
        repositories = repositories.filterNot { it.url == repository.url }
        manifests.remove(repository.url)
        off = off.filterNot { it.startsWith("${repository.url}|") }.toSet()
        prefs(id).edit { putStringSet("off", off) }
        save()
    }

    /** Asks one provider for the streams of a title or episode. */
    suspend fun streams(repository: PluginRepository, provider: PluginProvider, meta: MetaDetail, video: Video?): List<Stream> {
        val id = profileId ?: return emptyList()
        val script = withContext(Dispatchers.IO) {
            val file = fileFor(id, provider.script)
            if (file.exists()) file.readText() else null
        } ?: throw PluginException("missing")
        val request = JSONObject()
            .put("type", meta.type)
            .put("imdbId", meta.id.takeIf { it.startsWith("tt") } ?: JSONObject.NULL)
            .put("id", video?.id ?: meta.id)
            .put("title", meta.name)
            .put("year", meta.releaseInfo?.take(4)?.toIntOrNull() ?: JSONObject.NULL)
            .put("season", video?.season ?: JSONObject.NULL)
            .put("episode", video?.episode ?: JSONObject.NULL)
        val answer = try {
            PluginRunner.streams(script, request, repository.url.toHttpUrl().host)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw PluginException(e.message ?: "script")
        }
        return answer.objectList().mapNotNull { s ->
            val link = s.optString("url").takeIf { it.startsWith("http://") || it.startsWith("https://") }
            val hash = s.optString("infoHash").takeIf { it.isNotBlank() }
            if (link == null && hash == null) return@mapNotNull null
            val headers = s.optJSONObject("headers")
            Stream(
                addon = provider.name,
                name = listOf(s.optString("name").ifBlank { provider.name }, s.optString("quality"))
                    .filter { it.isNotBlank() }.joinToString("\n"),
                description = listOf(s.optString("description"), s.optString("size")).filter { it.isNotBlank() }.joinToString("\n"),
                url = link,
                externalUrl = null,
                ytId = null,
                infoHash = hash.takeIf { link == null },
                headers = headers?.keys()?.asSequence()?.associateWith { headers.optString(it) }.orEmpty(),
                bingeGroup = s.optString("group").takeIf { it.isNotBlank() },
                fileIdx = if (s.has("fileIdx")) s.optInt("fileIdx") else null,
                plugin = true,
            )
        }
    }

    private companion object {
        const val FORMAT = "morivia-plugins"
        const val MANIFEST_LIMIT = 256L * 1024
        const val SCRIPT_LIMIT = 1024L * 1024
    }
}
