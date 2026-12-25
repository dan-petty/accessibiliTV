package com.danielpetty.accessibilitv.home

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.danielpetty.accessibilitv.core.guard.GuardStatus
import com.danielpetty.accessibilitv.core.guard.turnDownWithoutGuard
import com.danielpetty.accessibilitv.core.link.FromGuard
import com.danielpetty.accessibilitv.core.link.ToGuard
import com.danielpetty.accessibilitv.core.subtitle.CaptionRevival
import com.danielpetty.accessibilitv.core.subtitle.needsSound
import com.danielpetty.accessibilitv.guard.AndroidVolume
import com.danielpetty.accessibilitv.guard.GuardService
import com.danielpetty.accessibilitv.guard.Outputs
import com.danielpetty.accessibilitv.link.text
import com.danielpetty.accessibilitv.listening.Listening
import com.danielpetty.accessibilitv.storage.AppFiles
import com.danielpetty.accessibilitv.storage.KeeperNote
import java.io.IOException

/**
 * Watches over the guard from the main process. When the guard dies, its sound effect dies with it. This service then
 * turns the volume down at once and brings the guard back.
 */
class KeeperService : Service() {
    private val thread = HandlerThread("keeper").apply { start() }
    private val handler = Handler(thread.looper)
    private val incoming = Messenger(Handler(thread.looper) { receive(it); true })
    private lateinit var files: AppFiles
    private var note = KeeperNote()
    private val revival by lazy { CaptionRevival(note.askedForSound) }
    private val homeScreen by lazy {
        packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    }

    override fun onCreate() {
        super.onCreate()
        files = AppFiles(this)
        note = files.keeperNote.read()
        // Android counts how often the TV was started. The note about asking is only good for one of these times.
        val start = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, 0)
        if (note.start != start) keep(note.copy(start = start, askedForSound = CaptionRevival.Asked()))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_NOT_STICKY

    override fun onBind(intent: Intent?): IBinder = incoming.binder

    override fun onDestroy() {
        thread.quitSafely()
        super.onDestroy()
    }

    private fun receive(message: Message) {
        val guard = message.replyTo ?: return
        if (guard != Guard.line) guardArrived(guard)
        // A guard that is stuck is no better than none, and nobody may believe that it works.
        handler.removeCallbacks(guardSilent)
        handler.postDelayed(guardSilent, SILENT_MS)
        when (val said = message.text?.let(FromGuard::decode)) {
            is FromGuard.Status -> {
                Guard.heard(said.status)
                bringSubtitlesBack(said.status)
            }
            is FromGuard.Loud -> home.noteLoud(said.moment)
            is FromGuard.Goodbye -> {
                keep(note.copy(guardWanted = false))
                disconnect()
            }
            null -> Unit
        }
    }

    /** After a restart, Android has forgotten that this app may hear the others. */
    private fun bringSubtitlesBack(status: GuardStatus) {
        val settings = home.settings.value
        val missing = settings.needsSound && !Listening.status.value.isRunning
        val nowMs = SystemClock.elapsedRealtime()
        val step = revival.next(
            nowMs = nowMs,
            missing = missing,
            allowedForGood = missing && Listening.isAllowedForGood(this),
            // Until something else opens, the guard does not know what is in front. After a restart that is the home screen.
            onHomeScreen = status.app in setOf(null, homeScreen, RECOMMENDATIONS),
            justStarted = nowMs < JUST_STARTED_MS,
            playing = status.playing,
        )
        // First of all, because loading the speech model could end this app.
        keep(note.copy(askedForSound = revival.asked))
        if (step != CaptionRevival.Step.NONE) Log.i("Keeper", "Subtitles lack the sound of other apps: $step. In front is ${status.app}, home is $homeScreen")
        when (step) {
            CaptionRevival.Step.ASK -> Listening.ask(this)
            CaptionRevival.Step.REMIND -> if (settings.subtitles.enabled) {
                Guard.tell(ToGuard.ShowNotice("Subtitles need your permission again. Open accessibiliTV to give it."))
            }
            CaptionRevival.Step.NONE -> Unit
        }
    }

    private fun guardArrived(guard: Messenger) {
        Guard.line = guard
        handler.removeCallbacksAndMessages(REVIVAL)
        try {
            // This tells of the end of the guard sooner than anything else does.
            guard.binder.linkToDeath({ handler.postAtFrontOfQueue { if (Guard.line == guard) guardLost() } }, 0)
        } catch (e: RemoteException) {
            return guardLost()
        }
        if (note.turnedDown.isNotEmpty()) Guard.tell(ToGuard.TakeOver(note.turnedDown))
        keep(note.copy(guardWanted = true, turnedDown = emptyMap()))
    }

    private val guardSilent = Runnable { Guard.heard(null) }

    private fun disconnect() {
        handler.removeCallbacks(guardSilent)
        Guard.line = null
        Guard.heard(null)
    }

    private fun guardLost() {
        Log.w("Keeper", "The guard is gone")
        disconnect()
        val protection = files.settings.read().sane().protection
        if (protection.enabled) {
            val audio = getSystemService(AudioManager::class.java)
            val volume = AndroidVolume(audio, Outputs(audio, contentResolver))
            val lowered = note.turnedDown + files.guardMemory.read().loweredVolumes
            turnDownWithoutGuard(volume, protection.lowerUnprotectedDb, lowered, files.owedSound.read())?.let {
                keep(note.copy(turnedDown = note.turnedDown + (volume.output to it)))
            }
        }
        REVIVE_AFTER_MS.forEachIndexed { attempt, ms -> handler.postDelayed({ revive(attempt) }, REVIVAL, ms) }
    }

    /** Android starts the guard again by itself, but after a second accident in a short time it waits for half an hour. */
    private fun revive(attempt: Int) {
        Log.w("Keeper", "The guard has not come back, attempt $attempt to revive it")
        val switch = GuardSwitch(this)
        if (attempt == 0 || !switch.canBeMoved) {
            // Asking for the service makes Android start it now. What it answers does not matter.
            if (bindService(Intent(this, GuardService::class.java), nudge, Context.BIND_AUTO_CREATE)) {
                handler.postDelayed({ unbindService(nudge) }, NUDGE_MS)
            }
        } else {
            switch.turnOff()
            handler.postDelayed(switch::turnOn, SWITCH_PAUSE_MS)
        }
    }

    private val nudge = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) = Unit
        override fun onServiceDisconnected(name: ComponentName) = Unit
    }

    private fun keep(changed: KeeperNote) {
        if (changed == note) return
        note = changed
        try {
            files.keeperNote.write(changed)
        } catch (e: IOException) {
            Log.w("Keeper", "Could not write a file: $e")
        }
    }

    private companion object {
        val REVIVAL = Any()

        /** The guard says something several times a second, or once a second while the TV sleeps. */
        const val SILENT_MS = 3_000L

        /** Android itself takes a second or so. It stops this service about a minute after the guard is gone. */
        val REVIVE_AFTER_MS = longArrayOf(4_000, 12_000, 30_000)
        const val NUDGE_MS = 3_000L

        /** With a shorter pause some TVs do not notice that anything has changed. */
        const val SWITCH_PAUSE_MS = 2_000L

        /** Slow TVs need more than a minute until they are ready. */
        const val JUST_STARTED_MS = 180_000L

        /** On some TVs, part of the home screen belongs to this app. */
        const val RECOMMENDATIONS = "com.google.android.tvrecommendations"
    }
}
