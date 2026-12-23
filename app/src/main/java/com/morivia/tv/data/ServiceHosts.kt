package com.morivia.tv.data

import android.content.Context
import com.morivia.tv.BuildConfig

/**
 * Where the tracking services are asked (389). Release builds always ask the services themselves. Debug builds only
 * (a test aid, like the account server switch): a file debug_service_url in the app's own folder points all three at
 * a local test server instead, each under its own path.
 */
object ServiceHosts {
    @Volatile private var local: String? = null

    fun load(context: Context) {
        if (!BuildConfig.DEBUG) return
        local = runCatching { java.io.File(context.filesDir, "debug_service_url").readText().trim().trimEnd('/') }
            .getOrNull()?.takeIf { it.startsWith("http://10.0.2.2:") }
    }

    val trakt: String get() = local?.let { "$it/trakt" } ?: "https://api.trakt.tv"
    val simkl: String get() = local?.let { "$it/simkl" } ?: "https://api.simkl.com"
    val mdblist: String get() = local?.let { "$it/mdblist" } ?: "https://api.mdblist.com"

    /** Where sign-ins are renewed: the same test server in a debug build, so a test never reaches the real services. */
    val traktAuth: String get() = local?.let { "$it/trakt-auth" } ?: "https://auth.trakt.tv"
}
