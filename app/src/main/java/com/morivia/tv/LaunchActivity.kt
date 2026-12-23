package com.morivia.tv

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.morivia.tv.data.HomeScreenRow

/**
 * Opened by the home-screen tile. It starts (or brings back) MainActivity in MainActivity's own task and closes.
 * The tile follows the profile's theme by switching which launcher alias is enabled; because the app itself never
 * runs inside an alias's task, turning an alias off can't close the app.
 */
@android.annotation.SuppressLint("CustomSplashScreen") // Not a splash screen: it shows nothing and hands over at once.
class LaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        // A home-screen card carries a morivia:// link; the app gets it.
        intent?.data?.takeIf { it.scheme == HomeScreenRow.SCHEME }?.let { open.data = it }
        // Opened from the app tile itself: with more than one profile the app asks who is watching again.
        if (open.data == null) open.putExtra(MainActivity.EXTRA_FROM_TILE, true)
        // Debug builds only: the 383 test aid that walks the after-sign-in pages again.
        if (BuildConfig.DEBUG && intent.getBooleanExtra("morivia_debug_replay_sign_in", false)) open.putExtra("morivia_debug_replay_sign_in", true)
        // Debug builds only: the 388 test aid that holds the app up once while the loading line sweeps.
        if (BuildConfig.DEBUG && intent.hasExtra(MainActivity.EXTRA_DEBUG_BLOCK)) open.putExtra(MainActivity.EXTRA_DEBUG_BLOCK, intent.getIntExtra(MainActivity.EXTRA_DEBUG_BLOCK, 0))
        startActivity(open)
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
