package com.arena.inkbrain

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import com.arena.inkbrain.data.Prefs
import java.util.Locale

class MainActivity : Activity() {

    private var gameView: GameView? = null

    /** Applies the language chosen in settings before any resource lookup happens. */
    override fun attachBaseContext(newBase: Context) {
        val lang = runCatching { Prefs(newBase).language }.getOrNull()
        if (lang != null) {
            val config = Configuration(newBase.resources.configuration)
            config.setLocale(Locale.forLanguageTag(lang))
            super.attachBaseContext(newBase.createConfigurationContext(config))
        } else {
            super.attachBaseContext(newBase)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUi()
        // Never let a device-specific renderer/audio problem turn into a crash loop:
        // if the game view cannot be created we show a readable fallback screen.
        val view = runCatching { GameView(this) }.getOrElse { error ->
            val text = android.widget.TextView(this)
            text.text = "InkBrain не смог запуститься на этом устройстве.\n\n" +
                (error.message ?: error.javaClass.simpleName)
            text.textSize = 16f
            text.setPadding(48, 240, 48, 48)
            text
        }
        if (view is GameView) gameView = view
        setContentView(view)
    }

    private fun hideSystemUi() = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    override fun onResume() {
        super.onResume()
        hideSystemUi()
        gameView?.resumeAudio()
    }

    override fun onPause() {
        super.onPause()
        gameView?.pauseAudio()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (gameView?.onBack() != true) {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }
}
