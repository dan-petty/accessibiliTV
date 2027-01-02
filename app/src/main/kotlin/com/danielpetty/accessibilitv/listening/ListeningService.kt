package com.danielpetty.accessibilitv.listening

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.danielpetty.accessibilitv.R
import com.danielpetty.accessibilitv.connect.Helpers
import com.danielpetty.accessibilitv.core.guard.source
import com.danielpetty.accessibilitv.core.learn.RecentSound
import com.danielpetty.accessibilitv.core.learn.SoundNamer
import com.danielpetty.accessibilitv.core.learn.VOICE
import com.danielpetty.accessibilitv.core.link.ToGuard
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.subtitle.BackupSpeech
import com.danielpetty.accessibilitv.core.subtitle.BlockedSound
import com.danielpetty.accessibilitv.core.subtitle.CaptionFrame
import com.danielpetty.accessibilitv.core.subtitle.CaptionStatus
import com.danielpetty.accessibilitv.core.subtitle.Listener
import com.danielpetty.accessibilitv.core.subtitle.LocalSpeech
import com.danielpetty.accessibilitv.core.subtitle.NoSpeech
import com.danielpetty.accessibilitv.core.subtitle.SpeechEngine
import com.danielpetty.accessibilitv.core.subtitle.SpeechState
import com.danielpetty.accessibilitv.core.subtitle.SubtitleMaker
import com.danielpetty.accessibilitv.core.subtitle.charsPerLine
import com.danielpetty.accessibilitv.core.subtitle.needsSound
import com.danielpetty.accessibilitv.core.subtitle.tvUnderstands
import com.danielpetty.accessibilitv.guard.orNull
import com.danielpetty.accessibilitv.home.Guard
import com.danielpetty.accessibilitv.home.home
import com.danielpetty.accessibilitv.ui.MainActivity
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

/**
 * Hears what other apps play, for as long as somebody needs it: for subtitles, and to find out what a loud sound was.
 *
 * [AskActivity] starts it with the answer of the person. Android wants a notification for as long as it runs. No sound is
 * ever written down, and none leaves the TV except to the computer in the home, if there is one.
 */
class ListeningService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.e("Listening", "Something went wrong", e) })
    private val main = Handler(Looper.getMainLooper())
    private val recent = RecentSound()
    private val blocked = BlockedSound()
    private val saidBlockedMs = mutableMapOf<String, Long>()
    private var projection: MediaProjection? = null
    private var sound: AppSound? = null
    private var serving: Job? = null

    @Volatile
    private var maker: SubtitleMaker? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val answer = checkNotNull(intent?.answer()) { "nobody has agreed" }
            val projections = getSystemService(MediaProjectionManager::class.java)
            listenTo(checkNotNull(projections.getMediaProjection(Activity.RESULT_OK, answer)) { "Android did not give anything" })
            // Not any earlier, because Android ends the whole app when a service like this stops before it has its notification.
            if (serving == null) serving = scope.launch {
                combine(home.settings, home.keys.filterNotNull(), ::Pair)
                    .distinctUntilChangedBy { (settings, keys) -> settings.forListening() to keys }
                    .collectLatest { (settings, keys) -> if (settings.needsSound) serve(settings, Helpers(settings, keys)) else stopSelf() }
            }
        } catch (e: RuntimeException) {
            Log.w("Listening", "Android does not hand out the sound of other apps: $e")
            stopSelf()
        }
        // The answer only counts once, so Android could not start this again by itself.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        letGo()
        Listening.update { CaptionStatus(wasRefused = it.wasRefused, isWithoutSound = it.isWithoutSound) }
        super.onDestroy()
    }

    private fun Intent.answer(): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(Intent.EXTRA_INTENT)
        }

    private fun listenTo(fresh: MediaProjection) {
        letGo()
        projection = fresh
        fresh.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    // Android has taken it back, for example because another app hears everything now.
                    if (projection == fresh) stopSelf()
                }
            },
            main,
        )
        val power = getSystemService(PowerManager::class.java)
        sound = AppSound(
            fresh,
            isAwake = { power.isInteractive },
            ::heard,
            // Otherwise the end of a sentence would come on the screen when the TV wakes up hours later.
            onSleep = { maker?.pause() },
            onLost = { main.post { if (projection == fresh) soundLost() } },
        )
        Listening.update { it.copy(isRunning = true, wasRefused = false, isWithoutSound = false) }
    }

    /** Android has agreed to hand out the sound of other apps, and yet it does not. */
    private fun soundLost() {
        Listening.update { it.copy(isWithoutSound = true) }
        stopSelf()
    }

    private fun letGo() {
        sound?.close()
        sound = null
        val old = projection
        projection = null
        orNull("Giving the sound of other apps back") { old?.stop() }
    }

    /** Runs on the thread of the sound and must not wait for anything. */
    private fun heard(samples: ShortArray) {
        maker?.hear(samples)
        recent.add(samples, System.currentTimeMillis())
        blocked.sound(samples, Guard.status.value, SystemClock.elapsedRealtime())
    }

    /** Everything but the look of the subtitles, which can change without starting over, unless less text fits on a line. */
    private fun Settings.forListening() =
        listOf(subtitles.copy(textScale = 1.0, atTop = false, backgroundOpacity = 0.0), subtitles.charsPerLine(), learning.nameSounds, assistant, hub)

    private suspend fun serve(settings: Settings, helpers: Helpers) = supervisorScope {
        val analyst = if (settings.learning.nameSounds) helpers.soundAnalyst() else null
        if (analyst != null) launch {
            SoundNamer(analyst, recent) { moment, what ->
                home.nameLoud(moment.at, what)
                val overForMs = System.currentTimeMillis() - moment.at - moment.durationMs
                if (what != VOICE && overForMs < STILL_FRESH_MS) maker?.describe(what, canWaitMs = STILL_FRESH_MS - overForMs)
            }.name(home.loudMoments)
        }
        if (settings.subtitles.enabled) showSubtitles(settings, helpers)
    }

    /** Runs until it is cancelled. */
    private suspend fun CoroutineScope.showSubtitles(settings: Settings, helpers: Helpers) {
        val care = helpers.phraseCare { trouble -> Listening.update { it.copy(careTrouble = trouble) } }
        if (care != null) launch { care.stayReady() }
        val home = helpers.speech()
        val listener = if (home == null) Listener.TV else Listener.HOME
        Listening.update { it.copy(listener = listener, homeTrouble = null, speech = SpeechState.CONNECTING, careTrouble = null) }
        val engine = engine(home, tvUnderstands = settings.subtitles.tvUnderstands())
        val maker = SubtitleMaker(engine, settings.subtitles, care, this, SystemClock::elapsedRealtime) { state -> Listening.update { it.copy(speech = state) } }
        this@ListeningService.maker = maker
        try {
            var shown = CaptionFrame.EMPTY
            var shownMs = 0L
            while (true) {
                delay(LOOK_EVERY_MS)
                val nowMs = SystemClock.elapsedRealtime()
                val frame = maker.frame()
                if (frame != shown || !frame.isEmpty && nowMs - shownMs >= REPEAT_MS) {
                    show(frame)
                    shown = frame
                    shownMs = nowMs
                }
                lookForBlockedSound(nowMs)
            }
        } finally {
            this@ListeningService.maker = null
            maker.close()
            show(CaptionFrame.EMPTY)
            Listening.update { it.copy(listener = Listener.TV, homeTrouble = null) }
        }
    }

    /** The computer in the home listens if there is one, and the TV itself for as long as it cannot. */
    private fun CoroutineScope.engine(home: SpeechEngine?, tvUnderstands: Boolean): SpeechEngine {
        val tv = if (tvUnderstands) LocalSpeech(SystemClock::elapsedRealtime) { VoskRecogniser(this@ListeningService) } else NoSpeech
        if (home == null || !tvUnderstands) return home ?: tv
        return BackupSpeech(home, tv, scope = this) { tvListens, homeState ->
            Listening.update { it.copy(listener = if (tvListens) Listener.TV else Listener.HOME, homeTrouble = homeState.takeIf { tvListens }) }
        }
    }

    private fun show(frame: CaptionFrame) {
        Guard.tell(ToGuard.ShowSubtitles(frame, home.settings.value.subtitles))
    }

    private fun lookForBlockedSound(nowMs: Long) {
        val what = blocked.blocked?.takeIf { it.app != null }?.source(home::label)
        if (what == Listening.status.value.blocked) return
        Listening.update { it.copy(blocked = what) }
        if (what == null || nowMs - (saidBlockedMs[what] ?: -SAY_AGAIN_MS) < SAY_AGAIN_MS) return
        saidBlockedMs[what] = nowMs
        Guard.tell(ToGuard.ShowNotice("$what keeps its sound to itself, so there are no subtitles for it."))
    }

    private fun notification(): Notification {
        val channel = NotificationChannel(CHANNEL, getString(R.string.listening_channel), NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.launcher_foreground)
            .setContentTitle(getString(R.string.listening_title))
            .setContentText(getString(R.string.listening_text))
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .build()
    }

    private companion object {
        const val NOTIFICATION = 1
        const val CHANNEL = "listening"
        const val LOOK_EVERY_MS = 100L

        /** The guard takes subtitles off the screen when it hears nothing new for a few seconds. */
        const val REPEAT_MS = 3_000L

        /** A description that comes later than this would seem to belong to something else. */
        const val STILL_FRESH_MS = 4_000L
        const val SAY_AGAIN_MS = 12 * 3_600_000L
    }
}
