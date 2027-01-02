package com.danielpetty.accessibilitv.guard

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.danielpetty.accessibilitv.core.guard.CarefulVolume
import com.danielpetty.accessibilitv.core.guard.GuardController
import com.danielpetty.accessibilitv.core.guard.GuardEngine
import com.danielpetty.accessibilitv.core.guard.GuardMemory
import com.danielpetty.accessibilitv.core.guard.GuardStatus
import com.danielpetty.accessibilitv.core.guard.InputFinder
import com.danielpetty.accessibilitv.core.guard.LoudMoment
import com.danielpetty.accessibilitv.core.guard.OpenInput
import com.danielpetty.accessibilitv.core.guard.OutputTraits
import com.danielpetty.accessibilitv.core.guard.OwedSound
import com.danielpetty.accessibilitv.core.guard.TvState
import com.danielpetty.accessibilitv.core.learn.LearnedResponse
import com.danielpetty.accessibilitv.core.link.ToGuard
import com.danielpetty.accessibilitv.core.storage.JsonFile
import com.danielpetty.accessibilitv.storage.AppFiles
import java.io.IOException
import java.time.LocalTime
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Runs the [GuardEngine] on a thread of its own: twenty times a second while something plays or the volume moves, and less
 * often while nothing does. The functions here may be called from any thread.
 */
class GuardLoop(
    private val context: Context,
    private val files: AppFiles,
    /** Called after every step, on the thread of the guard. */
    private val onStatus: (GuardStatus) -> Unit,
    /** Called after every loud moment, on the thread of the guard. */
    private val onLoud: (LoudMoment) -> Unit,
    /** Called once there is a note in storage of what the rest of the app has turned down. */
    private val onTookOver: () -> Unit,
) {
    private val thread = HandlerThread("guard", Process.THREAD_PRIORITY_AUDIO).apply { start() }
    private val handler = Handler(thread.looper)
    private val writer = Executors.newSingleThreadExecutor()

    /** Learning only gets the time that everything else leaves over. */
    private val learning = Handler(HandlerThread("learning", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }.looper)
    private var learn = Runnable {}
    private val audio = context.getSystemService(AudioManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)

    private val outputs = Outputs(audio, context.contentResolver)
    private val media = AndroidVolume(audio, outputs)
    private val volume = CarefulVolume(media, files.owedSound.read(), ::keepOwed)
    private val effect = AndroidEffect()
    private val meter = AndroidMeter()
    private val tone = QuietTone()
    private val report = AndroidPathReport(context, handler)
    private val inputReport = AndroidInputReport(context, handler)
    private val inputs = InputFinder(inputReport)
    private var engine = engineWith(files.guardMemory.read())
    private val players = Players(audio, handler, ::playerStarted, onChange = { engine.playersChanged(now()) })
    private val sessions = MediaSessions(
        context, handler,
        onSession = { engine.ads.onSession(it, now()) },
        onGone = { engine.ads.onSessionGone(it, now()) },
    )

    // The stamp comes first, so that a change in between is noticed later.
    private var settingsStamp = files.settings.stamp
    private var settings = files.settings.read().sane()
    private var minuteOfDay = 0
    private var lookedAroundMs = Long.MIN_VALUE / 2
    private var busyUntilMs = now() + BUSY_MS

    /** The step of the volume after the last look. */
    private var seenStep = volume.step
    private var speechMs = Long.MIN_VALUE / 2

    /** At the last look, something sounded that no player plays. */
    private var wasMusic = false

    /** What the log says already. */
    private var saidOutputs = emptyMap<String, OutputTraits>()

    /** Package name of the app in front. */
    @Volatile
    var appInFront: String? = null
        private set

    /** What Android said last about channels and HDMI inputs, those from the internet included. */
    val openInputs: List<OpenInput>? get() = inputReport.last

    private val deviceCallback = object : AudioDeviceCallback() {
        private var first = true

        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            // Android starts with a list of everything that is there already.
            if (!first) outputsChanged(added)
            first = false
        }

        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = outputsChanged(removed)

        private fun outputsChanged(devices: Array<out AudioDeviceInfo>) {
            // Android also lists a device for whoever records what plays, such as the subtitles of this app.
            if (devices.none { it.isSink && it.type != AudioDeviceInfo.TYPE_REMOTE_SUBMIX }) return
            engine.outputsChanged(now())
            hurry()
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            val nowMs = now()
            val pause = try {
                tick(nowMs)
            } catch (e: RuntimeException) {
                // Whatever went wrong, the guard starts over with what it knows and takes the effect back first.
                Log.e("Guard", "The guard stumbled and starts over", e)
                tone.stop()
                engine = engineWith(engine.memory).also { it.learned = engine.learned }
                GuardController.TICK_MS
            }
            handler.postDelayed(this, pause)
        }
    }

    fun start() {
        handler.post {
            // The rest of the app may start later than the guard. By then the guard would have gone by its own, older note.
            val note = files.keeperNote.read()
            engine.takeOver(note.turnedDown, isNewest = note.guardVersion == files.guardMemory.stamp)
            players.start()
            audio.registerAudioDeviceCallback(deviceCallback, handler)
            startLearning()
            ticker.run()
        }
    }

    /** Puts everything back as it was, and returns when that is done. */
    fun stop() {
        handler.post {
            handler.removeCallbacks(ticker)
            audio.unregisterAudioDeviceCallback(deviceCallback)
            players.stop()
            sessions.stop()
            engine.stop()
            learning.looper.quit()
            thread.quit()
        }
        thread.join(LAST_WORDS_MS)
        writer.shutdown()
        writer.awaitTermination(LAST_WORDS_MS, TimeUnit.MILLISECONDS)
    }

    /** Something else is on the screen: [app], or null when that is not certain or only lies on top of an app. */
    fun screenChanged(app: String?) {
        if (app != null) appInFront = app
        handler.post { inputs.askAgain() }
    }

    fun receive(message: ToGuard) {
        handler.post {
            when (message) {
                is ToGuard.CheckSound -> engine.startSoundCheck(message.app, now())
                is ToGuard.HasAdBreaks -> engine.ads.confirm(message.app, message.answer)
                is ToGuard.ForgetApp -> engine.forgetApp(message.app)
                is ToGuard.TakeOver -> {
                    engine.takeOver(message.lowered)
                    // The guard writes one thing after the other, so its note comes first.
                    writer.execute { onTookOver() }
                }
                // Whoever hands on what the overlay shows has no wish for the guard itself.
                is ToGuard.ShowSubtitles -> return@post run { if (message.frame.lines.any { !it.isSound }) speechMs = now() }
                is ToGuard.ShowNotice -> return@post
            }
            hurry()
        }
    }

    /** The person says whether the sound went off during the check. Null means that they do not want to say. */
    fun answerSoundCheck(wentQuiet: Boolean?) {
        handler.post { if (wentQuiet == null) engine.cancelSoundCheck() else engine.answerSoundCheck(wentQuiet) }
    }

    /** One step. Returns how long to wait before the next one. */
    private fun tick(nowMs: Long): Long {
        if (nowMs - lookedAroundMs >= LOOK_AROUND_MS) lookAround(nowMs)
        if (files.settings.stamp != settingsStamp) {
            settingsStamp = files.settings.stamp
            val learnt = settings.learning.enabled
            settings = files.settings.read().sane()
            if (settings.learning.enabled != learnt) startLearning()
        }
        val awake = power.isInteractive
        // While the test tone plays, Android would count it as music. Since version 13, it counts channels and HDMI inputs as well.
        val isMusic = !players.isPlaying && !tone.isPlaying && audio.isMusicActive
        if (isMusic && !wasMusic) inputs.askAgain()
        wasMusic = isMusic
        val input = inputs.find(nowMs, players.isPlaying, awake)
        val output = outputs.inUse()
        val tv = TvState(
            playing = players.isPlaying || isMusic && input == null,
            tunnelled = players.isTunnelled,
            app = input?.app ?: sessions.playing.let { apps -> appInFront?.takeIf { it in apps } ?: apps.firstOrNull() ?: appInFront },
            isInput = input != null,
            output = output.name,
            device = output.device,
            speech = nowMs - speechMs < SPEECH_LASTS_MS,
            minuteOfDay = minuteOfDay,
            awake = awake,
            others = players.hasOthers,
            wireless = output.type in Outputs.BLUETOOTH,
            // Android 13 refuses to change the volume of those that only know the keys of a remote control. That shows at once.
            soundbar = output.type in Outputs.SOUNDBARS && Build.VERSION.SDK_INT != Build.VERSION_CODES.TIRAMISU,
        )
        val status = engine.tick(nowMs, tv, settings)
        if (!learning.hasCallbacks(learn)) learning.post(learn)
        // Somebody may hold a volume key from now on. Seen less often, that looks more like a number that was set at once.
        if (status.playing || status.check != null || volume.step != seenStep) busyUntilMs = nowMs + BUSY_MS
        seenStep = volume.step
        onStatus(status)
        return when {
            nowMs < busyUntilMs -> GuardController.TICK_MS
            tv.awake -> IDLE_PAUSE_MS
            else -> ASLEEP_PAUSE_MS
        }
    }

    /** Goes on with the sounds that are known by now. Whoever does not want any to be known does not want to keep them either. */
    private fun startLearning() {
        val learned = if (settings.learning.enabled) LearnedResponse(files.knownSounds, settings.learning.keepDays) { what, e -> Log.w("Guard", what, e) } else null
        engine.learned = learned
        learn = Runnable { learned?.work() }
        if (learned == null) learning.post { files.knownSounds.deleteRecursively() }
    }

    private fun lookAround(nowMs: Long) {
        lookedAroundMs = nowMs
        minuteOfDay = LocalTime.now().toSecondOfDay() / 60
        sessions.refresh()
    }

    private fun playerStarted() {
        // Players also seem to start when a moment of silence ends.
        if (now() - media.mutedAtMs > SILENCE_ECHO_MS) engine.playerStarted(now())
        hurry()
    }

    /** Takes the next step now, and the ones after it in quick succession. */
    private fun hurry() {
        busyUntilMs = now() + BUSY_MS
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    private fun engineWith(memory: GuardMemory) = GuardEngine(
        effect, meter, volume, tone, report, memory,
        loudMoment = { onLoud(it.copy(at = System.currentTimeMillis() - now() + it.at)) },
        remember = ::remember,
    )

    private fun remember(memory: GuardMemory) {
        if (memory.outputs != saidOutputs) Log.i("Guard", "This is how the outputs handle sound: ${memory.outputs}")
        saidOutputs = memory.outputs
        write(files.guardMemory, memory)
    }

    /**
     * Before the guard takes all sound away for a moment, there has to be a note of it. Otherwise the TV would stay silent
     * if the guard died right then. Only when storage takes too long, protection counts more.
     */
    private fun keepOwed(owed: OwedSound) {
        val written = write(files.owedSound, owed)
        if (owed.muted == null) return
        try {
            written.get(NOTE_MS, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            Log.w("Guard", "Storage is slow, so the note on a moment of silence comes late")
        }
    }

    /** Storage can be slow while a film is being loaded, and the guard must not wait for it. */
    private fun <T> write(file: JsonFile<T>, value: T): Future<*> = writer.submit {
        try {
            file.write(value)
        } catch (e: IOException) {
            Log.w("Guard", "Could not write a file: $e")
        }
    }

    private fun now() = SystemClock.elapsedRealtime()

    private companion object {
        const val LOOK_AROUND_MS = 1_000L
        const val NOTE_MS = 100L

        /** Long enough after the last sound for the output check to run at full speed. */
        const val BUSY_MS = 60_000L
        const val IDLE_PAUSE_MS = 250L
        const val ASLEEP_PAUSE_MS = 1_000L
        const val SPEECH_LASTS_MS = 4_000L
        const val SILENCE_ECHO_MS = 1_500L
        const val LAST_WORDS_MS = 1_500L
    }
}
