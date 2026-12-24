package com.danielpetty.accessibilitv.home

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.danielpetty.accessibilitv.guard.AndroidPathReport
import com.danielpetty.accessibilitv.guard.Outputs
import com.danielpetty.accessibilitv.guard.SessionListener
import com.danielpetty.accessibilitv.listening.Listening

/** What the TV has already allowed. */
data class SetupState(
    /** The guard is switched on. Nothing works without it. */
    val guard: Boolean = false,
    /** The guard may see how loud the TV is. */
    val loudness: Boolean = false,
    /** The guard may see what other apps say about the thing that they are playing. */
    val sessions: Boolean = false,
    /** Apps are told to send plain stereo. */
    val surroundOff: Boolean = false,
    /** This app can switch the guard back on by itself. */
    val revival: Boolean = false,
    /** The guard may ask Android where the sound of an app goes. */
    val paths: Boolean = false,
    /** Android hands out the sound of other apps without asking each time. */
    val sound: Boolean = false,
) {
    /** The steps that decide how well the protection works. */
    val isComplete: Boolean get() = guard && loudness && sessions && surroundOff
}

/** Finds out what is still missing, and opens the right page in the settings of the TV. */
class Setup(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val outputs = Outputs(audio, context.contentResolver)
    private val switch = GuardSwitch(context)

    fun look() = SetupState(
        guard = switch.isOn,
        loudness = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        sessions = ComponentName(context, SessionListener::class.java) in listeners(),
        surroundOff = outputs.isSurroundOff(),
        revival = switch.canBeMoved,
        paths = AndroidPathReport.isAllowed(context),
        sound = Listening.isAllowedForGood(context),
    )

    /** Switches the guard on without leaving the app, if a computer has allowed that before. */
    fun switchGuardOn(): Boolean = switch.canBeMoved.also { if (it) switch.turnOn() }

    fun openAccessibility() = open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))

    fun openSessions() = open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))

    /** The person has let this app change the settings of the TV. */
    private val mayChangeSettings: Boolean get() = Settings.System.canWrite(context) || switch.canBeMoved

    /** False when the TV does not let this app do that. */
    private fun turnSurroundOff(): Boolean {
        if (!mayChangeSettings) return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2) {
                audio.setEncodedSurroundMode(AudioManager.ENCODED_SURROUND_OUTPUT_NEVER)
            } else {
                Settings.Global.putInt(context.contentResolver, Outputs.SURROUND_SETTING, Outputs.SURROUND_NEVER)
            }
            outputs.isSurroundOff()
        } catch (e: SecurityException) {
            Log.i("Setup", "The TV does not let this app turn surround sound off: ${e.message}")
            false
        }
    }

    /** Turns surround sound off, or opens the page on which the person can do that or allow it. */
    fun changeSurround() = when {
        turnSurroundOff() -> Unit
        mayChangeSettings -> open(Intent(Settings.ACTION_SOUND_SETTINGS))
        else -> open(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")))
    }

    /** Not every TV has every page. The settings themselves are always there. */
    private fun open(page: Intent) {
        for (intent in listOf(page, Intent(Settings.ACTION_SETTINGS))) {
            try {
                return context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: ActivityNotFoundException) {
                Log.i("Setup", "This TV has no page for ${intent.action}")
            } catch (e: SecurityException) {
                Log.i("Setup", "This TV does not open the page for ${intent.action}")
            }
        }
    }

    private fun listeners() = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
        .split(':').mapNotNull(ComponentName::unflattenFromString)
}
