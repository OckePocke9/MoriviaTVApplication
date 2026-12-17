package com.morivia.tv.data

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.coroutineContext

/** What the Advanced page shows about this device, the network and the last crash. */
object Diagnostics {
    private const val CRASH_FILE = "last_crash.txt"
    private const val SPEED_URL = "https://speed.cloudflare.com/__down?bytes=25000000"
    private const val SPEED_LIMIT_MS = 10_000L

    /** Keeps the last crash on this device; nothing is sent anywhere. */
    fun recordCrashes(context: Context) {
        val file = File(context.filesDir, CRASH_FILE)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
                file.writeText("$time\n${error.stackTraceToString().take(4_000)}")
            }
            previous?.uncaughtException(thread, error)
        }
    }

    private const val PLAYBACK_FILE = "last_playback.txt"

    /** Keeps the report of the video just played; it holds no addresses. */
    fun savePlayback(context: Context, lines: List<Pair<String, String>>) {
        runCatching {
            File(context.filesDir, PLAYBACK_FILE).writeText(lines.joinToString("\n") { (label, value) -> "$label\t${value.replace('\n', ' ')}" })
        }
    }

    fun lastPlayback(context: Context): List<Pair<String, String>> = runCatching {
        File(context.filesDir, PLAYBACK_FILE).readLines().map { it.substringBefore('\t') to it.substringAfter('\t') }
    }.getOrDefault(emptyList())

    private const val REPORTS_FILE = "problem_reports.json"
    private const val MAX_REPORTS = 30

    /** A problem the viewer reported from the player. It is kept on this device only and holds no addresses. */
    data class ProblemReport(val time: Long, val reason: String, val title: String, val lines: List<Pair<String, String>>) {
        fun toJson(): org.json.JSONObject = org.json.JSONObject()
            .put("time", time).put("reason", reason).put("title", title)
            .put("lines", org.json.JSONArray(lines.map { (label, value) -> org.json.JSONArray().put(label).put(value) }))

        /** The report as plain text, for the file saved to Downloads. */
        fun text(): String = buildString {
            appendLine("${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(time))}  $reason")
            appendLine(title)
            lines.forEach { (label, value) -> appendLine("$label: $value") }
        }

        companion object {
            fun fromJson(o: org.json.JSONObject): ProblemReport {
                val a = o.optJSONArray("lines") ?: org.json.JSONArray()
                val lines = (0 until a.length()).mapNotNull { i ->
                    a.optJSONArray(i)?.let { it.optString(0) to it.optString(1) }
                }
                return ProblemReport(o.optLong("time"), o.optString("reason"), o.optString("title"), lines)
            }
        }
    }

    /** The reports, newest first. */
    fun reports(context: Context): List<ProblemReport> = runCatching {
        val a = org.json.JSONArray(File(context.filesDir, REPORTS_FILE).readText())
        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(ProblemReport::fromJson) }
    }.getOrDefault(emptyList())

    fun saveReport(context: Context, report: ProblemReport): Boolean = runCatching {
        val all = (listOf(report) + reports(context)).take(MAX_REPORTS)
        File(context.filesDir, REPORTS_FILE).writeText(org.json.JSONArray(all.map { it.toJson() }).toString())
    }.isSuccess

    fun clearReports(context: Context) {
        File(context.filesDir, REPORTS_FILE).delete()
    }

    /** The last crash as its time and its first line, or null when there has been none. */
    fun lastCrash(context: Context): String? {
        val file = File(context.filesDir, CRASH_FILE)
        if (!file.exists()) return null
        return file.readLines().take(2).joinToString("  ·  ")
    }

    fun device(): String = "${Build.MANUFACTURER} ${Build.MODEL}  ·  Android ${Build.VERSION.RELEASE}"

    private fun display(context: Context): Display? =
        context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)

    /** The current picture size and every refresh rate the screen offers. */
    fun screen(context: Context): String {
        val d = display(context) ?: return "—"
        val mode = d.mode
        val rates = d.supportedModes.map { Math.round(it.refreshRate * 100) / 100f }.distinct().sorted()
        return "${mode.physicalWidth} × ${mode.physicalHeight}  ·  ${rates.joinToString(", ") { it.toString().removeSuffix(".0") }} Hz"
    }

    /** The HDR formats the screen accepts. */
    @Suppress("DEPRECATION")
    fun hdr(context: Context): List<String> =
        display(context)?.hdrCapabilities?.supportedHdrTypes?.toList().orEmpty().mapNotNull {
            when (it) {
                Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "Dolby Vision"
                Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
                Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
                4 -> "HDR10+"
                else -> null
            }
        }

    /** The video formats this device can decode, marked when only in software. */
    fun decoders(): List<Pair<String, Boolean>> {
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
        return listOf(
            "H.264" to "video/avc",
            "HEVC" to "video/hevc",
            "VP9" to "video/x-vnd.on2.vp9",
            "AV1" to "video/av01",
            "Dolby Vision" to "video/dolby-vision",
        ).mapNotNull { (name, type) ->
            val found = codecs.filter { c -> c.supportedTypes.any { it.equals(type, ignoreCase = true) } }
            if (found.isEmpty()) return@mapNotNull null
            val hardware = Build.VERSION.SDK_INT >= 29 && found.any { it.isHardwareAccelerated }
            name to hardware
        }
    }

    /** One service checked by [reach]: its name and how long it took to answer, or null when it did not. */
    data class Reach(val name: String, val ms: Long?)

    /**
     * Whether each place Morivia talks to answers: the account server, TMDB and every installed add-on. Only the
     * time an answer takes is kept; nothing is sent but a plain request for a public address.
     */
    suspend fun reach(places: List<Pair<String, String>>): List<Reach> = withContext(Dispatchers.IO) {
        // A place that does not answer within six seconds counts as down, so the list never waits the full connect timeout.
        val client = MoriviaHttp.client.newBuilder().callTimeout(6, java.util.concurrent.TimeUnit.SECONDS).build()
        kotlinx.coroutines.coroutineScope {
            val scope = this
            places.map { (name, url) ->
                scope.async {
                    val start = System.nanoTime()
                    val ok = runCatching {
                        val request = Request.Builder().url(url).header("User-Agent", MoriviaHttp.USER_AGENT).build()
                        // Any answer from the server counts: an address may want a key and still be reachable.
                        client.newCall(request).execute().use { it.code in 100..499 }
                    }.getOrDefault(false)
                    Reach(name, if (ok) (System.nanoTime() - start) / 1_000_000 else null)
                }
            }.map { it.await() }
        }
    }

    /** The time a small request takes to come back, the middle one of five, in milliseconds. */
    suspend fun latency(): Long = withContext(Dispatchers.IO) {
        val client = MoriviaHttp.client
        val request = Request.Builder().url("https://speed.cloudflare.com/__down?bytes=0").header("User-Agent", MoriviaHttp.USER_AGENT).build()
        // The first one also opens the connection, so it is left out.
        val times = (0..5).map {
            val start = System.nanoTime()
            client.newCall(request).execute().use { response -> check(response.isSuccessful) }
            (System.nanoTime() - start) / 1_000_000
        }.drop(1).sorted()
        times[times.size / 2]
    }

    /** Downloads for up to ten seconds, by default test data, and returns the speed in Mbit/s. */
    suspend fun speed(url: String = SPEED_URL, headers: Map<String, String> = emptyMap()): Double = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("User-Agent", MoriviaHttp.USER_AGENT)
        headers.forEach { (name, value) -> request.header(name, value) }
        MoriviaHttp.client.newCall(request.build()).execute().use { response ->
            check(response.isSuccessful)
            val source = checkNotNull(response.body).byteStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            val start = System.nanoTime()
            while ((System.nanoTime() - start) / 1_000_000 < SPEED_LIMIT_MS) {
                coroutineContext.ensureActive()
                val read = source.read(buffer)
                if (read < 0) break
                total += read
            }
            total * 8 / ((System.nanoTime() - start) / 1e9) / 1e6
        }
    }
}
