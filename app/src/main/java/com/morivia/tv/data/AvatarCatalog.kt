package com.morivia.tv.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.morivia.tv.design.MORIVIA_AVATARS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** One step of a catalog picture, in fractions of the picture's side. */
sealed interface ArtOp {
    /** The colour: the profile's ink, the detail colour that stands out on it, or the warm flame colour. */
    val color: ArtColor
    val alpha: Float
    /** A turn in degrees around ([pivotX], [pivotY]) before the step is drawn; 0 for none. */
    val turn: Float
    val pivotX: Float
    val pivotY: Float

    data class Dot(val x: Float, val y: Float, val r: Float, override val color: ArtColor, override val alpha: Float, override val turn: Float, override val pivotX: Float, override val pivotY: Float) : ArtOp
    data class Oval(val left: Float, val top: Float, val width: Float, val height: Float, override val color: ArtColor, override val alpha: Float, override val turn: Float, override val pivotX: Float, override val pivotY: Float) : ArtOp
    data class Box(val left: Float, val top: Float, val width: Float, val height: Float, val corner: Float, override val color: ArtColor, override val alpha: Float, override val turn: Float, override val pivotX: Float, override val pivotY: Float) : ArtOp
    data class Shape(val points: List<Pair<Float, Float>>, override val color: ArtColor, override val alpha: Float, override val turn: Float, override val pivotX: Float, override val pivotY: Float) : ArtOp
    data class Line(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val width: Float, override val color: ArtColor, override val alpha: Float, override val turn: Float, override val pivotX: Float, override val pivotY: Float) : ArtOp
    data class Arc(val left: Float, val top: Float, val width: Float, val height: Float, val start: Float, val sweep: Float, val stroke: Float, override val color: ArtColor, override val alpha: Float, override val turn: Float, override val pivotX: Float, override val pivotY: Float) : ArtOp
    /** Moves (M), lines (L), cubic (C) and quadratic (Q) curves, closed with Z. */
    data class Path(val steps: List<Pair<Char, List<Float>>>, override val color: ArtColor, override val alpha: Float, override val turn: Float, override val pivotX: Float, override val pivotY: Float) : ArtOp
}

enum class ArtColor { INK, DETAIL, FLAME }

/** A picture from the account server's catalog (379). */
data class CatalogArt(val id: String, val title: String, val sortOrder: Int, val draw: List<ArtOp>)

/**
 * The profile pictures on offer: the account server's catalog (public.profile_art), read at most once a day and kept
 * on the TV. Until it has come, or when it cannot be read, the 13 pictures built into the app are what is shown.
 */
object AvatarCatalog {
    private const val PREFS = "morivia_avatar_catalog"
    private const val KEY_ROWS = "rows"
    private const val KEY_READ_AT = "read_at"
    private const val READ_EVERY_MS = 24L * 60 * 60 * 1000
    // An empty answer (no catalog yet) is asked again sooner, so pictures put on the server show up the same day.
    private const val EMPTY_AGAIN_MS = 60L * 60 * 1000
    const val MAX_OPS = 64
    private const val MAX_DRAW_CHARS = 16_384
    private val ID = Regex("^[a-z0-9_]{1,32}$")

    /** The catalog's pictures in its order; empty until it has been read once. */
    var catalog by mutableStateOf<List<CatalogArt>>(emptyList())
        private set

    private var loaded = false

    /** The pictures the editor offers, in order: the catalog's, or the built-in ones when there is none. */
    val ids: List<String> get() = catalog.map { it.id }.ifEmpty { MORIVIA_AVATARS }

    /** A drawing for a picture that is not built in; null for the built-in ones and for unknown names. */
    fun drawing(id: String): List<ArtOp>? = if (id in MORIVIA_AVATARS) null else catalog.firstOrNull { it.id == id }?.draw

    /** The name shown under a catalog picture that is not built in; null for the built-in ones (named as always). */
    fun title(id: String): String? = if (id in MORIVIA_AVATARS) null else catalog.firstOrNull { it.id == id }?.title

    /** Whether a picture of this name can be drawn (built in, or in the catalog). */
    fun knows(id: String): Boolean = id in MORIVIA_AVATARS || catalog.any { it.id == id }

    /** Whether a stored picture name may be taken from the account: empty (none), built in, or a catalog id. */
    fun acceptable(id: String): Boolean = id.isEmpty() || id in MORIVIA_AVATARS || ID.matches(id)

    /** Reads the kept catalog from the TV, once. */
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ROWS, null) ?: return
        catalog = runCatching { parseRows(raw) }.getOrDefault(emptyList())
    }

    /** Reads the catalog from the server when the kept one is a day old; a failure keeps what there is. */
    suspend fun refresh(context: Context, server: AccountServer) {
        load(context)
        if (!server.configured) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val readAt = prefs.getLong(KEY_READ_AT, 0L)
        val every = if (catalog.isEmpty()) EMPTY_AGAIN_MS else READ_EVERY_MS
        if (readAt in (now - every + 1)..now) return
        val raw = runCatching {
            withContext(Dispatchers.IO) {
                val request = Request.Builder()
                    .url(server.url + "/rest/v1/profile_art?select=id,title,sort_order,draw&active=eq.true&order=sort_order.asc,id.asc")
                    .header("apikey", server.key)
                    .header("Authorization", "Bearer ${server.key}")
                    .header("Accept", "application/json")
                    .build()
                MoriviaHttp.client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) null else response.body?.string()
                }
            }
        }.getOrNull() ?: return
        val rows = runCatching { parseRows(raw) }.getOrNull() ?: return
        prefs.edit { putString(KEY_ROWS, raw).putLong(KEY_READ_AT, now) }
        catalog = rows
    }

    /** The server's rows; a row that is not right is left out, and nothing here throws for bad data. */
    fun parseRows(raw: String): List<CatalogArt> {
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val seen = HashSet<String>()
        return buildList {
            for (i in 0 until array.length()) {
                val row = array.optJSONObject(i) ?: continue
                val id = row.optString("id")
                if (!ID.matches(id) || !seen.add(id)) continue
                val title = row.optString("title").trim().take(40)
                if (title.isEmpty()) continue
                val draw = row.optJSONArray("draw") ?: continue
                if (draw.toString().length >= MAX_DRAW_CHARS) continue
                val ops = parseDraw(draw)
                if (ops.isEmpty()) continue
                add(CatalogArt(id, title, row.optInt("sort_order"), ops))
            }
        }.sortedWith(compareBy({ it.sortOrder }, { it.id }))
    }

    /** Known steps only, at most [MAX_OPS]; every place and size is kept inside the picture. */
    fun parseDraw(draw: JSONArray): List<ArtOp> = buildList {
        for (i in 0 until draw.length()) {
            if (size >= MAX_OPS) break
            val o = draw.optJSONObject(i) ?: continue
            runCatching { parseOp(o) }.getOrNull()?.let(::add)
        }
    }

    private fun unit(o: JSONObject, key: String): Float? {
        if (!o.has(key)) return null
        val v = o.optDouble(key, Double.NaN)
        if (v.isNaN() || v.isInfinite()) return null
        return v.toFloat().coerceIn(0f, 1f)
    }

    private fun angle(o: JSONObject, key: String, default: Float): Float {
        val v = o.optDouble(key, Double.NaN)
        if (v.isNaN() || v.isInfinite()) return default
        return v.toFloat().coerceIn(-360f, 360f)
    }

    private fun parseOp(o: JSONObject): ArtOp? {
        val color = when (o.optString("c", "ink")) {
            "ink" -> ArtColor.INK
            "detail" -> ArtColor.DETAIL
            "flame" -> ArtColor.FLAME
            else -> return null
        }
        val alpha = unit(o, "a") ?: 1f
        val turn = angle(o, "rot", 0f)
        val px = unit(o, "px") ?: 0.5f
        val py = unit(o, "py") ?: 0.5f
        fun u(key: String) = unit(o, key)
        return when (o.optString("k")) {
            "dot" -> ArtOp.Dot(u("x") ?: return null, u("y") ?: return null, u("r") ?: return null, color, alpha, turn, px, py)
            "oval" -> ArtOp.Oval(u("l") ?: return null, u("t") ?: return null, u("w") ?: return null, u("h") ?: return null, color, alpha, turn, px, py)
            "box" -> ArtOp.Box(u("l") ?: return null, u("t") ?: return null, u("w") ?: return null, u("h") ?: return null, u("cr") ?: 0f, color, alpha, turn, px, py)
            "line" -> ArtOp.Line(u("x1") ?: return null, u("y1") ?: return null, u("x2") ?: return null, u("y2") ?: return null, u("w") ?: return null, color, alpha, turn, px, py)
            "arc" -> ArtOp.Arc(u("l") ?: return null, u("t") ?: return null, u("w") ?: return null, u("h") ?: return null, angle(o, "start", 0f), angle(o, "sweep", 0f), u("sw") ?: return null, color, alpha, turn, px, py)
            "shape" -> {
                val p = o.optJSONArray("p") ?: return null
                if (p.length() < 6 || p.length() % 2 != 0 || p.length() > 2 * MAX_OPS) return null
                val values = (0 until p.length()).map { i ->
                    val v = p.optDouble(i, Double.NaN)
                    if (v.isNaN() || v.isInfinite()) return null
                    v.toFloat().coerceIn(0f, 1f)
                }
                ArtOp.Shape(values.chunked(2).map { it[0] to it[1] }, color, alpha, turn, px, py)
            }
            "path" -> {
                val d = o.optJSONArray("d") ?: return null
                if (d.length() < 2 || d.length() > 2 * MAX_OPS) return null
                val steps = (0 until d.length()).map { i ->
                    val step = d.optJSONArray(i) ?: return null
                    val kind = step.optString(0).singleOrNull() ?: return null
                    val count = when (kind) { 'M', 'L' -> 2; 'C' -> 6; 'Q' -> 4; 'Z' -> 0; else -> return null }
                    if (step.length() != count + 1) return null
                    kind to (1..count).map { j ->
                        val v = step.optDouble(j, Double.NaN)
                        if (v.isNaN() || v.isInfinite()) return null
                        v.toFloat().coerceIn(0f, 1f)
                    }
                }
                if (steps.first().first != 'M') return null
                ArtOp.Path(steps, color, alpha, turn, px, py)
            }
            else -> null
        }
    }
}
