package com.morivia.tv.data

import android.content.Context
import androidx.core.content.edit
import com.morivia.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object MoriviaHttp {
    /** Sent with every request; a request that names its own agent, such as a stream's, keeps it. */
    val USER_AGENT = "MoriviaTV/${BuildConfig.VERSION_NAME}"

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val request = chain.request()
                chain.proceed(if (request.header("User-Agent") != null) request else request.newBuilder().header("User-Agent", USER_AGENT).build())
            }
            .build()
    }

    suspend fun getText(url: String): String = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            response.body?.string().orEmpty()
        }
    }

    /** Hands the answer's body to [read] as it arrives, for files too large to hold as text. Blocks. */
    fun <T> stream(url: String, read: (java.io.InputStream) -> T): T =
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            read(response.body?.byteStream() ?: error("empty answer"))
        }

    // Read off the screen's thread (380): a catalog's answer is large, and read there it held the loading screen's
    // fade into a profile for a fifth of a second on the Streamer.
    suspend fun getJson(url: String): JSONObject = withContext(Dispatchers.IO) { JSONObject(getText(url)) }
}


/**
 * Posters for the wall behind the sign-in pages: the films most watched right now, from the public
 * list at [POPULAR]. Nothing is installed for it and it is used nowhere else in the app.
 */
class CatalogSource(context: Context) {
    private val cache = context.getSharedPreferences("morivia_cache", Context.MODE_PRIVATE)

    private suspend fun popularMovies(): List<String> {
        val metas = MoriviaHttp.getJson(POPULAR).optJSONArray("metas") ?: JSONArray()
        return (0 until metas.length()).mapNotNull { i -> metas.optJSONObject(i)?.optString("poster")?.takeIf { it.isNotBlank() } }
    }

    /** Saved so the wall shows at once at the next start. */
    fun savedWallPosters(): List<String> {
        val raw = cache.getString(KEY, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return List(array.length()) { array.optString(it) }.filter { it.isNotBlank() }
    }

    /**
     * The list is fetched again when it is half a day old. A film that is still popular keeps its
     * place on the wall; one that has dropped out gives its place to a film that is new on the list.
     */
    suspend fun refreshWallPosters(): List<String> {
        val saved = savedWallPosters()
        if (saved.size >= WALL_SIZE && System.currentTimeMillis() - cache.getLong(KEY_AT, 0) < REFRESH_MS) return saved
        val now = runCatching { popularMovies() }.getOrDefault(emptyList()).distinct().take(WALL_SIZE)
        if (now.size < WALL_SIZE) return saved.ifEmpty { now }
        val fresh = ArrayDeque(now.filter { it !in saved })
        val wall = if (saved.size != WALL_SIZE) now else saved.map { if (it in now) it else fresh.removeFirstOrNull() ?: it }
        cache.edit { putString(KEY, JSONArray(wall).toString()).putLong(KEY_AT, System.currentTimeMillis()) }
        return wall
    }

    companion object {
        const val POPULAR = "https://v3-cinemeta.strem.io/catalog/movie/top.json"
        private const val KEY = "wall_popular"
        private const val KEY_AT = "wall_popular_at"
        private const val REFRESH_MS = 12 * 60 * 60_000L
        const val WALL_SIZE = 48
    }
}
