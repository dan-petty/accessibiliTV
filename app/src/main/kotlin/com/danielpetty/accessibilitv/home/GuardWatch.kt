package com.danielpetty.accessibilitv.home

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import com.danielpetty.accessibilitv.core.guard.leaveAsChosen
import com.danielpetty.accessibilitv.guard.SessionListener
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Brings the guard back. [KeeperService] asks for that when the guard ends alone. But some TVs end the whole app, in standby
 * or for the sake of another one, and then nothing of it is left that could notice. So Android has it look again and again.
 */
class GuardWatch(private val context: Context) {
    private val switch = GuardSwitch(context)
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val jobs = context.getSystemService(JobScheduler::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val note = context.home.note

    /**
     * From now on, Android has the app [look] every minute, and for the first time in [firstMs]. That does not wake a TV
     * that sleeps. But if the time has come while it slept, the app looks as soon as it wakes up.
     */
    fun start(firstMs: Long = EVERY_MS) {
        val alarm = alarm(PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        alarms.setRepeating(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + firstMs, EVERY_MS, alarm)
        if (jobs.getPendingJob(JOB) != null) return
        val job = JobInfo.Builder(JOB, ComponentName(context, GuardJob::class.java)).setPeriodic(JobInfo.getMinPeriodMillis()).setPersisted(true)
        jobs.schedule(job.build())
    }

    private fun stop() {
        jobs.cancel(JOB)
        alarm(PendingIntent.FLAG_NO_CREATE)?.let {
            alarms.cancel(it)
            it.cancel()
        }
    }

    /**
     * If the guard is gone, this turns the TV down and tries to bring the guard back. If that was tried before without
     * success, it may wait with the next try, but not when a person is there who has asked for it [atOnce].
     */
    suspend fun look(atOnce: Boolean = false) {
        // It can take almost half a minute, and Android does not wait for two in a row.
        if (!looking.tryLock()) return
        try {
            if (!switch.guardRuns && !note.read().guardWanted) return stop()
            // Android forgets the alarm when the TV was off or somebody has stopped the app, and nobody can ask whether it has.
            start()
            if (switch.guardRuns || !context.isInFront) return
            turnDown()
            if (!isTimeToTry(atOnce)) return
            bringBack()
            turnDown()
        } finally {
            looking.unlock()
        }
    }

    /**
     * Only once for each output, because somebody who turns the TV up again means it. While the TV is silent, as some are in
     * standby, this does nothing, and the next look has to do it.
     */
    private fun turnDown() = note.update {
        val volume = context.mediaVolume()
        when {
            switch.guardRuns -> it
            volume.output !in it.turnedDown -> context.turnDown(it)
            else -> {
                val memory = context.home.files.guardMemory
                val version = memory.stamp
                val own = if (version == it.guardVersion) emptyMap() else memory.read().loweredVolumes
                val left = leaveAsChosen(volume, it.turnedDown, own)
                if (left == it.turnedDown) it else it.copy(turnedDown = left, guardVersion = version)
            }
        }
    }

    private fun isTimeToTry(atOnce: Boolean): Boolean {
        val nowMs = SystemClock.elapsedRealtime()
        val awake = power.isInteractive
        var isTime = false
        note.update { note ->
            var loss = note.loss
            if (loss.isTimeToTell(nowMs, awake) && tell()) loss = loss.told(nowMs)
            isTime = atOnce || loss.isTimeToTry(nowMs, awake)
            note.copy(loss = if (isTime) loss.tried(nowMs, awake) else loss)
        }
        return isTime
    }

    /** Nobody should have to find out by a loud sound. Returns false when there is no need for it. */
    private fun tell(): Boolean {
        // Newer versions of Android start a guard that they have given up when it is switched off and on. Android 10 does not.
        // One that is not even on the list, although the app has just put it there, is not allowed on this TV.
        val isGivenUp = switch.isInList && (switch.canBeMoved || Build.VERSION.SDK_INT < Build.VERSION_CODES.R)
        return say("Sound protection has stopped. ${if (isGivenUp) "Restart the TV to get it back." else SWITCH_IT_ON}")
    }

    /**
     * Whoever has switched the guard off knows that. But the line with which somebody has set up another app can do it as well,
     * and they look at their computer then.
     */
    fun tellThatItIsOff() {
        if (!switch.isInList) say("Sound protection is off. $SWITCH_IT_ON")
    }

    /** Android shows two short lines at most. */
    private fun say(message: String): Boolean {
        val home = context.home
        if (home.isInView || !home.settings.value.protection.enabled) return false
        Log.i("Watch", "Saying on the screen: $message")
        context.mainExecutor.execute { Toast.makeText(context, message, Toast.LENGTH_LONG).show() }
        return true
    }

    private suspend fun bringBack() {
        Log.w("Watch", "The guard is gone")
        switch.startNow()
        if (switch.guardRuns) return
        Log.w("Watch", if (switch.canBeMoved) "Android has given it up. Switching it off and on" else "Android has given it up, and only a person can switch it on")
        if (switch.canBeMoved) switch.turnOn()
        delay(PATIENCE_MS)
    }

    /** For a person who switches the guard on in the app. A guard that runs but says nothing starts anew. */
    suspend fun switchOn(): Unit = looking.withLock {
        // A guard that is well says something several times a second.
        if (Guard.status.value != null) return
        if (switch.isOn && !switch.guardRuns) {
            switch.startNow()
            if (switch.guardRuns) return
        }
        switch.turnOn()
    }

    private fun alarm(flag: Int): PendingIntent? =
        PendingIntent.getBroadcast(context, 0, Intent(context, StartReceiver::class.java), flag or PendingIntent.FLAG_IMMUTABLE)

    private companion object {
        const val JOB = 1

        /** Android does not take anything shorter. */
        const val EVERY_MS = 60_000L

        /** What Android needs to start the guard. */
        const val PATIENCE_MS = 5_000L
        const val SWITCH_IT_ON = "Open accessibiliTV to switch it on."
        val looking = Mutex()
    }
}

/** For the alarm and [SessionListener], and for the moments when the TV has started or the app was updated. */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val watch = GuardWatch(context.applicationContext)
        // Only what comes from Android itself has one.
        if (intent.action != null) {
            // Android usually has the guard running by then. But some TVs drop it at such moments.
            if (context.home.note.read().guardWanted) watch.start(firstMs = PATIENCE_MS) else watch.tellThatItIsOff()
            return
        }
        val pending = goAsync()
        context.home.scope.launch {
            try {
                watch.look()
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val PATIENCE_MS = 25_000L
    }
}

/**
 * Android keeps this going across restarts of the TV, but cannot do it more often than every quarter of an hour. Then it looks
 * as well, because Android 11 and 12 pass on an alarm only once an hour when nobody has opened the app for two days.
 */
class GuardJob : JobService() {
    override fun onStartJob(parameters: JobParameters): Boolean {
        home.scope.launch {
            try {
                GuardWatch(applicationContext).look()
            } finally {
                jobFinished(parameters, false)
            }
        }
        return true
    }

    override fun onStopJob(parameters: JobParameters) = false
}
