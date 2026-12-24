package com.danielpetty.accessibilitv.listening

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import com.danielpetty.accessibilitv.core.subtitle.needsSound
import com.danielpetty.accessibilitv.home.home

/**
 * Has nothing to show. It is only there because Android asks for the sound of other apps on behalf of an activity.
 *
 * The question speaks of recording the screen. There is no other one for sound, and this app never looks at the screen.
 */
class AskActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Otherwise the question is on the screen already.
        if (savedInstanceState != null) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            askForSound()
        } else {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), RECORD_AUDIO)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) askForSound() else refused()
    }

    private fun askForSound() {
        val projections = getSystemService(MediaProjectionManager::class.java)
        val question = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Without this, Android first asks for a single app to share, which would leave all others silent.
            projections.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            projections.createScreenCaptureIntent()
        }
        try {
            startActivityForResult(question, SOUND)
        } catch (e: ActivityNotFoundException) {
            Log.w("AskActivity", "This TV cannot ask for the sound of other apps")
            refused()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (resultCode != RESULT_OK || data == null) return refused()
        // Somebody may have switched everything off again while Android was asking.
        if (home.settings.value.needsSound) startForegroundService(Intent(this, ListeningService::class.java).putExtra(Intent.EXTRA_INTENT, data))
        finish()
    }

    private fun refused() {
        if (intent.getBooleanExtra(JUST_SWITCHED_ON, false)) {
            Listening.update { it.copy(wasRefused = true) }
            home.change { it.copy(subtitles = it.subtitles.copy(enabled = false), learning = it.learning.copy(nameSounds = false)) }
        }
        finish()
    }

    companion object {
        const val JUST_SWITCHED_ON = "just switched on"
        private const val RECORD_AUDIO = 1
        private const val SOUND = 2
    }
}
