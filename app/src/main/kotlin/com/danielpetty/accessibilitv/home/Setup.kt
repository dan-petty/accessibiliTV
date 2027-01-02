package com.danielpetty.accessibilitv.home

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.danielpetty.accessibilitv.guard.Outputs
import com.danielpetty.accessibilitv.guard.SessionListener
import com.danielpetty.accessibilitv.guard.SystemReport
import com.danielpetty.accessibilitv.listening.Listening

/** What the TV has already allowed. */
data class SetupState(
    /** The guard is switched on. Nothing works without it. */
    val guard: Boolean = false,
    /** The guard may see how loud the TV is. */
    val loudness: Boolean = false,
    /** The app may say on the screen that the protection has stopped. */
    val messages: Boolean = false,
    /** The guard may see what other apps say about the thing that they are playing. */
    val sessions: Boolean = false,
    /** Apps are told to send plain stereo. */
    val surroundOff: Boolean = false,
    /** This app can switch the guard back on by itself. */
    val revival: Boolean = false,
    /** The guard may ask Android where the sound of an app goes, and whether the TV shows a channel or an HDMI input. */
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

    /** The page of the TV that was opened last. */
    @Volatile
    private var opened: String? = null
    private var openedMs = 0L

    /** Pages that this TV announces but does not have. */
    @Volatile
    private var missing = emptySet<String>()

    fun look() = SetupState(
        guard = switch.isOn,
        loudness = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        messages = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled(),
        sessions = ComponentName(context, SessionListener::class.java) in listeners(),
        surroundOff = outputs.isSurroundOff(),
        revival = switch.canBeMoved,
        paths = SystemReport.isAllowed(context),
        sound = Listening.isAllowedForGood(context),
    )

    /** Starts the guard if a computer has allowed that before, or opens the page on which the person can do it. */
    suspend fun switchGuardOn() {
        if (switch.canBeMoved) GuardWatch(context).switchOn() else open(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    }

    fun openSessions() = open(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)

    /** Turns surround sound off if a computer has allowed that before, or opens the page on which the person can do it. */
    fun changeSurround() {
        if (switch.canBeMoved) Settings.Global.putInt(context.contentResolver, Outputs.SURROUND_SETTING, Outputs.SURROUND_NEVER)
        if (!outputs.isSurroundOff()) open(Settings.ACTION_SOUND_SETTINGS)
    }

    /**
     * Call this whenever the app is in front again. On some TVs with Android 10 or 11 the settings announce a page that they do
     * not have, and end when they look for it. Then the app is back sooner than a person could be.
     */
    fun cameBack() {
        val page = opened ?: return
        opened = null
        if (page == Settings.ACTION_SETTINGS || SystemClock.elapsedRealtime() - openedMs >= TOO_SOON_MS) return
        Log.i("Setup", "The page for $page is gone at once")
        missing += page
        open(page)
    }

    /** Not every TV has every page. The settings themselves are always there. */
    private fun open(page: String) {
        for (action in listOf(page, Settings.ACTION_SETTINGS) - missing) {
            val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            // In place of a page that is missing, some TVs only have a note that nothing can open it.
            if (intent.resolveActivity(context.packageManager)?.packageName.orEmpty().endsWith("frameworkpackagestubs")) continue
            try {
                openedMs = SystemClock.elapsedRealtime()
                opened = action
                return context.startActivity(intent)
            } catch (e: ActivityNotFoundException) {
                Log.i("Setup", "This TV has no page for $action")
            } catch (e: SecurityException) {
                Log.i("Setup", "This TV does not open the page for $action")
            }
        }
    }

    private fun listeners() = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
        .split(':').mapNotNull(ComponentName::unflattenFromString)

    private companion object {
        /** Slow TVs need more than a second to start their settings. */
        const val TOO_SOON_MS = 2_000L
    }
}
