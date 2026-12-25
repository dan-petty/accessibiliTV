package com.danielpetty.accessibilitv.home

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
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
    private val outputs = Outputs(context.getSystemService(AudioManager::class.java), context.contentResolver)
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

    /** Starts the guard if a computer has allowed that before, or opens the page on which the person can do it. */
    suspend fun switchGuardOn() {
        if (!switch.canBeMoved) return open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        // A guard that runs says something several times a second.
        if (Guard.status.value == null) switch.turnOn()
    }

    fun openSessions() = open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))

    /** Turns surround sound off if a computer has allowed that before, or opens the page on which the person can do it. */
    fun changeSurround() {
        if (switch.canBeMoved) Settings.Global.putInt(context.contentResolver, Outputs.SURROUND_SETTING, Outputs.SURROUND_NEVER)
        if (!outputs.isSurroundOff()) open(Intent(Settings.ACTION_SOUND_SETTINGS))
    }

    /** Not every TV has every page. The settings themselves are always there. */
    private fun open(page: Intent) {
        for (intent in listOf(page, Intent(Settings.ACTION_SETTINGS))) {
            // In place of a page that is missing, some TVs only have a note that nothing can open it.
            if (intent.resolveActivity(context.packageManager)?.packageName.orEmpty().endsWith("frameworkpackagestubs")) continue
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
