package com.danielpetty.accessibilitv.home

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.PowerManager
import android.os.RemoteException
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import com.danielpetty.accessibilitv.core.guard.GuardLoss
import com.danielpetty.accessibilitv.core.guard.GuardMemory
import com.danielpetty.accessibilitv.core.guard.GuardStatus
import com.danielpetty.accessibilitv.core.guard.LoweredVolume
import com.danielpetty.accessibilitv.core.guard.VolumePlace
import com.danielpetty.accessibilitv.core.guard.turnDownWithoutGuard
import com.danielpetty.accessibilitv.core.link.FromGuard
import com.danielpetty.accessibilitv.core.link.ToGuard
import com.danielpetty.accessibilitv.core.subtitle.CaptionRevival
import com.danielpetty.accessibilitv.core.subtitle.needsSound
import com.danielpetty.accessibilitv.guard.AndroidVolume
import com.danielpetty.accessibilitv.guard.Output
import com.danielpetty.accessibilitv.guard.Outputs
import com.danielpetty.accessibilitv.link.text
import com.danielpetty.accessibilitv.listening.Listening
import com.danielpetty.accessibilitv.storage.AppFiles
import com.danielpetty.accessibilitv.storage.KeeperNote

/**
 * Watches over the guard from the main process. When the guard dies, its sound effect dies with it. This service then
 * turns the volume down at once and brings the guard back.
 */
class KeeperService : Service() {
    private val thread = HandlerThread("keeper").apply { start() }
    internal val handler = Handler(thread.looper)
    private val incoming = Messenger(Handler(thread.looper) { receive(it); true })
    private val switch by lazy { GuardSwitch(applicationContext) }

    /** The accessibility services of other apps that were on beside the guard when it last said something. */
    private var otherServices: Set<String>? = null

    /** What was known of an earlier loss of the guard when it came the last time, and when that was. */
    private var lossBefore = GuardLoss()
    private var arrivedMs = 0L
    private val revival by lazy { CaptionRevival(home.note.read().askedForSound) }
    private val homeScreen by lazy {
        packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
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
                // If it still talks but is not in the list, another app has just replaced that. Then what was there before counts.
                if (switch.isInList) otherServices = switch.otherServices
                bringSubtitlesBack(said.status)
            }
            is FromGuard.Loud -> home.noteLoud(said.moment)
            // Whatever a guard says that has died in the meantime is no longer right.
            is FromGuard.TookOver -> if (guard == Guard.line) home.note.update { it.copy(turnedDown = emptyMap()) }
            is FromGuard.Goodbye -> {
                val wanted = !isSwitchedOffByPerson()
                home.note.update { it.copy(guardWanted = wanted) }
                if (wanted) {
                    guardLost()
                } else {
                    disconnect()
                    handler.postDelayed({ GuardWatch(applicationContext).tellThatItIsOff() }, PENDING, PATIENCE_MS)
                }
            }
            null -> Unit
        }
    }

    /**
     * Some TVs switch the guard off by themselves, while they start or in standby. And who sets up another app may have been
     * told to replace the whole list of such services with that one. A person at the switch only takes the guard off the list.
     */
    private fun isSwitchedOffByPerson() = SystemClock.elapsedRealtime() >= JUST_STARTED_MS &&
        getSystemService(PowerManager::class.java).isInteractive &&
        switch.otherServices == otherServices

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
            input = status.isInput,
        )
        // First of all, because loading the speech model could end this app.
        home.note.update { it.copy(askedForSound = revival.asked) }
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
        lossBefore = home.note.read().loss
        arrivedMs = SystemClock.elapsedRealtime()
        handler.removeCallbacksAndMessages(PENDING)
        try {
            // This tells of the end of the guard sooner than anything else does.
            guard.binder.linkToDeath({ handler.postAtFrontOfQueue { if (Guard.line == guard) guardLost() } }, 0)
        } catch (e: RemoteException) {
            return guardLost()
        }
        home.note.update {
            // If the guard dies before it has noted that itself, nobody else would know how loud the TV was. So it stays here until then.
            if (it.turnedDown.isNotEmpty()) Guard.tell(ToGuard.TakeOver(it.turnedDown))
            it.copy(guardWanted = true, loss = GuardLoss())
        }
        GuardWatch(applicationContext).start()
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
        handler.removeCallbacksAndMessages(PENDING)
        val hasDiedSoon = SystemClock.elapsedRealtime() - arrivedMs < PROVEN_MS
        home.note.update { turnDown(if (hasDiedSoon) it.copy(loss = lossBefore) else it) }
        // Newer versions of Android soon stop an app in the background, but not while it works on one of these.
        handler.postDelayed({ sendBroadcast(Intent(this, StartReceiver::class.java)) }, PENDING, PATIENCE_MS)
    }

    private companion object {
        /** Whatever waits for later. It only makes sense until the guard comes or goes the next time. */
        val PENDING = Any()

        /** The guard says something several times a second, or once a second while the TV sleeps. */
        const val SILENT_MS = 3_000L

        /** Android itself brings the guard back within a second or so, if at all. */
        const val PATIENCE_MS = 4_000L

        /** A guard that dies sooner each time is no better than one that does not start. Both are tried less and less often. */
        const val PROVEN_MS = 10_000L

        /** Slow TVs need more than a minute until they are ready. */
        const val JUST_STARTED_MS = 180_000L

        /** On some TVs, part of the home screen belongs to this app. */
        const val RECOMMENDATIONS = "com.google.android.tvrecommendations"
    }
}

/** Android ends the guard while another profile of the TV is in use. Only since Android 12 an app may ask for that. */
internal val Context.isInFront get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || getSystemService(UserManager::class.java).isUserForeground

internal fun Context.mediaVolume() = getSystemService(AudioManager::class.java).let { AndroidVolume(it, Outputs(it, contentResolver)) }

/** Without a guard, every moment counts more than a note in the file. */
private const val NOTE_MS = 100L

/** The best that is left while nothing holds loud sounds down. The guard needs the changed [note] to undo it. */
internal fun Context.turnDown(note: KeeperNote): KeeperNote {
    val files = AppFiles(this)
    val protection = files.settings.read().sane().protection
    if (!protection.enabled || !isInFront) return note
    val audio = getSystemService(AudioManager::class.java)
    val outputs = Outputs(audio, contentResolver)
    val volume = AndroidVolume(audio, outputs)
    val version = files.guardMemory.stamp
    val memory = files.guardMemory.read()
    val before = volume.step
    val onlyKnowsKeys = onlyKnowsKeys(outputs.inUse(), memory)
    val byDb = if (onlyKnowsKeys) 0.0 else protection.lowerUnprotectedDb
    val held = if (onlyKnowsKeys) emptyMap() else memory.held
    // Of two notes about the same output, the newer one counts.
    val known = if (version == note.guardVersion) memory.loweredVolumes + note.turnedDown else note.turnedDown + memory.loweredVolumes
    fun KeeperNote.with(lowered: Map<String, LoweredVolume>) = copy(turnedDown = turnedDown + lowered, guardVersion = version)
    val lowered = turnDownWithoutGuard(volume, byDb, known, files.owedSound.read(), held, { fresh -> home.note.update(NOTE_MS) { it.with(fresh) } })
    if (volume.step != before) Log.i("Keeper", "Nothing holds loud sounds down, so the volume of ${volume.output} went from $before to ${volume.step}")
    return if (lowered.isEmpty()) note else note.with(lowered)
}

/**
 * Whether a soundbar at this [output] takes any change of the volume for one press on a remote control, as far as the guard
 * knows. That is up to Android 12L. It would hardly help, and the soundbar would end up elsewhere each time that the guard is gone.
 */
private fun onlyKnowsKeys(output: Output, memory: GuardMemory): Boolean {
    if (Build.VERSION.SDK_INT > Build.VERSION_CODES.S_V2 || output.type !in setOf(AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC)) return false
    // Without such a soundbar, the TV turns the sound down itself. The guard finds that out in the first quiet half minute.
    return memory.outputs[output.name].let { it == null || !it.heard || it.volumePlace != VolumePlace.BEFORE_EFFECT }
}
