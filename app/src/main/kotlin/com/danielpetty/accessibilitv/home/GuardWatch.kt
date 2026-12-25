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
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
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

    /**
     * From now on, Android has the app [look] every [everyMs], and for the first time in [firstMs]. That does not wake a TV
     * that sleeps. But if the time has come while it slept, the app looks as soon as it wakes up.
     */
    fun start(everyMs: Long = EVERY_MS, firstMs: Long = everyMs) {
        val alarm = alarm(PendingIntent.FLAG_UPDATE_CURRENT, everyMs) ?: return
        alarms.setRepeating(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + firstMs, everyMs, alarm)
        if (jobs.getPendingJob(JOB) != null) return
        val job = JobInfo.Builder(JOB, ComponentName(context, GuardJob::class.java)).setPeriodic(JobInfo.getMinPeriodMillis()).setPersisted(true)
        jobs.schedule(job.build())
    }

    /** Android has forgotten the alarm when the TV was off, and some TVs do not tell an app that they have started. */
    private fun startIfForgotten() {
        if (alarm(PendingIntent.FLAG_NO_CREATE) == null) start()
    }

    private fun stop() {
        jobs.cancel(JOB)
        alarm(PendingIntent.FLAG_NO_CREATE)?.let {
            alarms.cancel(it)
            it.cancel()
        }
    }

    /**
     * Brings the guard back if it is gone, or turns the TV down if that does not work. If the guard does not start at once, the
     * alarm from now on goes off half as often as every [everyMs]. Null leaves it as it is.
     */
    suspend fun look(everyMs: Long? = EVERY_MS) {
        // It can take almost half a minute, and Android does not wait for two in a row.
        if (!looking.tryLock()) return
        try {
            bringBack(everyMs)
        } finally {
            looking.unlock()
        }
    }

    private suspend fun bringBack(everyMs: Long?) {
        if (!switch.guardRuns && !context.home.note.read().guardWanted) return stop()
        startIfForgotten()
        if (switch.guardRuns || !isInFront) return
        Log.w("Watch", "The guard is gone")
        switch.startNow()
        if (switch.guardRuns) return
        Log.w("Watch", if (switch.canBeMoved) "Android has given it up. Switching it off and on" else "Android has given it up, and only a person can switch it on")
        // On a TV where nothing helps, it would otherwise write into the settings every minute.
        if (everyMs != null) start(everyMs = (2 * everyMs).coerceAtMost(LONGEST_MS))
        if (switch.canBeMoved) switch.turnOn()
        delay(PATIENCE_MS)
        context.home.note.update { note ->
            // Only once, because somebody who turns the TV up again means it.
            if (switch.guardRuns || note.turnedDown.isNotEmpty()) return@update note
            Log.w("Watch", "Nothing helps, so the TV is turned down")
            context.turnDown(note)
        }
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

    /** Android ends the guard while another profile of the TV is in use. Only since Android 12 an app may ask for that. */
    private val isInFront get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || context.getSystemService(UserManager::class.java).isUserForeground

    private fun alarm(flag: Int, everyMs: Long = EVERY_MS): PendingIntent? =
        PendingIntent.getBroadcast(context, 0, Intent(context, StartReceiver::class.java).putExtra(EVERY, everyMs), flag or PendingIntent.FLAG_IMMUTABLE)

    companion object {
        internal const val EVERY = "every"
        private const val JOB = 1

        /** Android does not take anything shorter. */
        private const val EVERY_MS = 60_000L
        private const val LONGEST_MS = 30 * 60_000L

        /** What Android needs to start the guard. */
        private const val PATIENCE_MS = 5_000L
        private val looking = Mutex()
    }
}

/** For the alarm, and for the moments when the TV has started or the app was updated. */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val watch = GuardWatch(context.applicationContext)
        val everyMs = intent.getLongExtra(GuardWatch.EVERY, 0)
        if (everyMs == 0L) {
            // Android usually has the guard running by then. But some TVs drop it at such moments.
            if (context.home.note.read().guardWanted) watch.start(firstMs = PATIENCE_MS)
            return
        }
        val pending = goAsync()
        context.home.scope.launch {
            try {
                watch.look(everyMs)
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
                GuardWatch(applicationContext).look(everyMs = null)
            } finally {
                jobFinished(parameters, false)
            }
        }
        return true
    }

    override fun onStopJob(parameters: JobParameters) = false
}
