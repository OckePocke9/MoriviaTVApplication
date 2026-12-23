package com.morivia.tv.data

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/**
 * Tells the account which TVs it is signed in on: right after every sign-in (and at a start already
 * signed in), and again when the app comes to the front, at most every fifteen minutes. The list itself is shown on
 * morivia.app only. Never for a guest; a failure is silent and holds nothing up.
 */
class DeviceRegistration(
    private val context: Context,
    private val account: AccountStore,
    private val installationId: () -> String,
) {
    private val lock = Mutex()
    private var lastAt = 0L

    /** Signed in, or a start with an account: always sent. */
    suspend fun signedIn() = register(force = true)

    /** Back in front: sent when the last time was long enough ago. */
    suspend fun foreground() = register(force = false)

    fun signedOut() { lastAt = 0L }

    private suspend fun register(force: Boolean) {
        if (!account.signedIn) return
        lock.withLock {
            val now = SystemClock.elapsedRealtime()
            if (!force && lastAt > 0L && now - lastAt < EVERY_MS) return
            try {
                account.userRpc("device_register", params(BuildInfo.versionName, BuildInfo.versionCode))
                lastAt = SystemClock.elapsedRealtime()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Silent: the next sign-in or return to the front tries again.
            }
        }
    }

    /** This TV's name as the account shows it; also sent with a sign-in code request (386). Never logged. */
    fun name(): String = deviceName(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
        } else {
            null
        },
        Build.MANUFACTURER.orEmpty(),
        Build.MODEL.orEmpty(),
    )

    private fun params(versionName: String, versionCode: Int) = JSONObject()
        .put("p_installation_id", installationId())
        .put("p_device_name", name())
        .put("p_platform", "Android TV " + Build.VERSION.RELEASE.orEmpty().trim().ifBlank { Build.VERSION.SDK_INT.toString() })
        .put("p_app_name", "Morivia")
        .put("p_app_version", "$versionName ($versionCode)")

    private object BuildInfo {
        val versionName: String get() = com.morivia.tv.BuildConfig.VERSION_NAME
        val versionCode: Int get() = com.morivia.tv.BuildConfig.VERSION_CODE
    }

    companion object {
        /** On returning to the front, sent at most this often. */
        const val EVERY_MS = 15 * 60_000L
        private const val NAME_MAX = 160

        /** The name the viewer gave the TV; else its maker and model, without the maker twice; else "Android TV". */
        fun deviceName(configured: String?, maker: String, model: String): String {
            configured?.trim()?.takeIf { it.isNotEmpty() }?.let { return it.take(NAME_MAX) }
            val m = maker.trim()
            val d = model.trim()
            val name = when {
                d.isEmpty() -> "Android TV"
                m.isEmpty() || d.startsWith(m, ignoreCase = true) -> d
                else -> "$m $d"
            }
            return name.take(NAME_MAX)
        }
    }
}
