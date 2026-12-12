package com.morivia.tv.data

import androidx.core.content.edit

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.morivia.tv.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import java.io.File

/** A newer Morivia published on GitHub. */
data class AppRelease(val version: String, val notes: String, val apkUrl: String, val size: Long)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object Current : UpdateState
    data object Failed : UpdateState
    data class Downloading(val release: AppRelease, val percent: Int) : UpdateState
    data class Ready(val release: AppRelease, val file: File) : UpdateState
}

/** Looks for new versions in Morivia's GitHub releases and downloads them; the viewer decides when to install. */
class UpdateStore(private val context: Context, private val scope: CoroutineScope, private val onReady: () -> Unit) {
    private val prefs = context.getSharedPreferences("morivia_updates", Context.MODE_PRIVATE)

    var state by mutableStateOf<UpdateState>(UpdateState.Idle)
        private set

    /** A quiet look once a day. */
    fun checkDaily() {
        if (BuildConfig.UPDATE_URL.isNotBlank() && System.currentTimeMillis() - prefs.getLong("checked", 0) > DAY_MS) check(quiet = true)
    }

    fun check(quiet: Boolean = false) {
        if (state is UpdateState.Checking || state is UpdateState.Downloading) return
        // No address to look at: this build is the newest there is.
        if (BuildConfig.UPDATE_URL.isBlank()) {
            state = UpdateState.Current
            return
        }
        state = UpdateState.Checking
        scope.launch {
            val found = runCatching { newest() }
            prefs.edit { putLong("checked", System.currentTimeMillis()) }
            val release = found.getOrNull()
            if (release == null) {
                state = when {
                    found.isSuccess -> UpdateState.Current
                    quiet -> UpdateState.Idle
                    else -> UpdateState.Failed
                }
                return@launch
            }
            runCatching { download(release) }
                .onSuccess { state = UpdateState.Ready(release, it); onReady() }
                .onFailure { state = UpdateState.Failed }
        }
    }

    /**
     * The newest Android release above this version, or null. Releases without an .apk (such as the
     * Apple TV builds in the same repository) and tags that are not a version are skipped, so they never
     * hide an Android update.
     */
    private suspend fun newest(): AppRelease? {
        val releases = JSONArray(MoriviaHttp.getText(BuildConfig.UPDATE_URL))
        var best: AppRelease? = null
        for (i in 0 until releases.length()) {
            val release = releases.optJSONObject(i) ?: continue
            // Test versions only when asked for; the Apple TV builds are skipped below by their tag.
            if (release.optBoolean("draft") || (release.optBoolean("prerelease") && !AppPrefs.betaUpdates)) continue
            val version = androidVersion(release.optString("tag_name")) ?: continue
            if (!isNewer(version, BuildConfig.VERSION_NAME)) continue
            if (best != null && !isNewer(version, best.version)) continue
            val assets = release.optJSONArray("assets") ?: JSONArray()
            val apks = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
                .filter { it.optString("name").endsWith(".apk") }
            // The file made for this processor, else one for every processor.
            val apk = apks.firstOrNull { it.optString("name").contains(Build.SUPPORTED_ABIS.first()) }
                ?: apks.firstOrNull { it.optString("name").contains("universal") }
                ?: apks.firstOrNull()
                ?: continue
            best = AppRelease(version, release.optString("body").trim(), apk.optString("browser_download_url"), apk.optLong("size"))
        }
        return best
    }

    /** "v0.2", "0.2" or "android-v0.2" give "0.2"; tags of other apps (such as "appletv-v…") give null. */
    private fun androidVersion(tag: String): String? {
        val t = tag.trim().lowercase()
        val bare = when {
            t.startsWith("android-v") -> t.removePrefix("android-v")
            t.startsWith("v") -> t.removePrefix("v")
            else -> t
        }
        return bare.takeIf { it.isNotEmpty() && it[0].isDigit() }
    }

    private fun isNewer(version: String, current: String): Boolean {
        fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val a = parts(version)
        val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val d = (a.getOrElse(i) { 0 }) - (b.getOrElse(i) { 0 })
            if (d != 0) return d > 0
        }
        return false
    }

    private suspend fun download(release: AppRelease): File {
        state = UpdateState.Downloading(release, 0)
        val folder = File(context.cacheDir, "updates").apply { mkdirs() }
        val file = File(folder, "morivia-${release.version.filter { it.isLetterOrDigit() || it == '.' || it == '-' }}.apk")
        if (!(file.exists() && file.length() == release.size)) {
            folder.listFiles()?.forEach { it.delete() }
            withContext(Dispatchers.IO) {
                MoriviaHttp.client.newCall(Request.Builder().url(release.apkUrl).build()).execute().use { response ->
                    if (!response.isSuccessful) error("HTTP ${response.code}")
                    val body = response.body ?: error("empty")
                    val total = body.contentLength().takeIf { it > 0 } ?: release.size
                    val part = File(folder, file.name + ".part")
                    body.byteStream().use { input ->
                        part.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var done = 0L
                            var shown = 0
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                done += read
                                val percent = if (total > 0) (done * 100 / total).toInt() else 0
                                if (percent != shown) {
                                    shown = percent
                                    state = UpdateState.Downloading(release, percent)
                                }
                            }
                        }
                    }
                    if (!part.renameTo(file)) error("could not save")
                }
            }
        }
        // Only a Morivia package is ever offered; Android checks its signature when installing.
        val info = context.packageManager.getPackageArchiveInfo(file.path, 0)
        if (info?.packageName != context.packageName) {
            file.delete()
            error("not Morivia")
        }
        return file
    }

    /** Hands the downloaded file to Android's installer, which asks before installing. */
    fun install(activity: Context) {
        val ready = state as? UpdateState.Ready ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            // Android wants the viewer's permission first; the installer asks again if this page is missing.
            val allow = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, ("package:" + context.packageName).toUri())
            if (runCatching { activity.startActivity(allow) }.isSuccess) return
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", ready.file)
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { activity.startActivity(view) }.onFailure { state = UpdateState.Failed }
    }

    private companion object {
        const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}
