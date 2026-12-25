package com.danielpetty.accessibilitv.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.danielpetty.accessibilitv.core.subtitle.needsSound
import com.danielpetty.accessibilitv.home.home
import com.danielpetty.accessibilitv.listening.Listening

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppTheme { MainScreen(home) } }
        if (savedInstanceState == null) bringSubtitlesBack()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        bringSubtitlesBack()
    }

    /** After a restart of the TV, Android has forgotten the permission. Whoever opens the app can give it again. */
    private fun bringSubtitlesBack() {
        if (home.settings.value.needsSound) Listening.ask(this)
    }

    override fun onStart() {
        super.onStart()
        home.isInView = true
    }

    override fun onStop() {
        home.isInView = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // The person may also come back from the settings of the TV.
        home.opened()
    }
}
