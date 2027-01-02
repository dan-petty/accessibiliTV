package com.danielpetty.accessibilitv.home

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings.Global
import android.util.Log
import com.danielpetty.accessibilitv.connect.Helpers
import com.danielpetty.accessibilitv.connect.HomeNetwork
import com.danielpetty.accessibilitv.connect.Keys
import com.danielpetty.accessibilitv.connect.listening.LocalAiPairing
import com.danielpetty.accessibilitv.connect.listening.PairingResult
import com.danielpetty.accessibilitv.connect.speech.SpeechCheck
import com.danielpetty.accessibilitv.connect.speech.checkSpeechServer
import com.danielpetty.accessibilitv.core.assistant.AssistantCheck
import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable
import com.danielpetty.accessibilitv.core.assistant.KnownApp
import com.danielpetty.accessibilitv.core.assistant.LastAnswer
import com.danielpetty.accessibilitv.core.assistant.LoudReview
import com.danielpetty.accessibilitv.core.assistant.Supervisor
import com.danielpetty.accessibilitv.core.assistant.WishContext
import com.danielpetty.accessibilitv.core.assistant.WishOutcome
import com.danielpetty.accessibilitv.core.assistant.WishProblem
import com.danielpetty.accessibilitv.core.assistant.Wishes
import com.danielpetty.accessibilitv.core.assistant.asLine
import com.danielpetty.accessibilitv.core.assistant.asProblem
import com.danielpetty.accessibilitv.core.assistant.needsReview
import com.danielpetty.accessibilitv.core.guard.GuardMemory
import com.danielpetty.accessibilitv.core.guard.LoudLog
import com.danielpetty.accessibilitv.core.guard.LoudMoment
import com.danielpetty.accessibilitv.core.guard.source
import com.danielpetty.accessibilitv.core.guard.troubleWithProtection
import com.danielpetty.accessibilitv.core.learn.SoundCheck
import com.danielpetty.accessibilitv.core.settings.AssistantProvider
import com.danielpetty.accessibilitv.core.settings.Hub
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.adjusted
import com.danielpetty.accessibilitv.core.storage.JsonFile
import com.danielpetty.accessibilitv.core.subtitle.homeSpeech
import com.danielpetty.accessibilitv.core.subtitle.needsSound
import com.danielpetty.accessibilitv.listening.Listening
import com.danielpetty.accessibilitv.storage.AppFiles
import com.danielpetty.accessibilitv.storage.KeptNote
import com.danielpetty.accessibilitv.storage.Secrets
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetAddress
import java.time.ZoneId

/** Both processes of the app start with this class. Only the main one ever asks for [home]. */
class TvApp : Application() {
    val home by lazy { Home(this) }
}

val Context.home: Home get() = (applicationContext as TvApp).home

/** Everything outside of the guard that has to outlive a screen. */
class Home(private val context: Context) {
    val files = AppFiles(context)
    val setup = Setup(context)

    /** What [KeeperService] and [GuardWatch] need to stand in for the guard. */
    val note = KeptNote(files.keeperNote, start = Global.getInt(context.contentResolver, Global.BOOT_COUNT, 0))
    val version: String = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    /** For work that may go on when a screen is closed. An accident in it must not end the app. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.e("Home", "Something went wrong", e) })
    private val writer = Dispatchers.IO.limitedParallelism(1)

    private val secrets = Secrets(context)

    /** The settings in the file, and so those that the guard goes by. */
    private var kept = files.settings.read()
    private val chosen = MutableStateFlow(kept.sane())
    private val unsaved = MutableStateFlow(false)
    private val secret = MutableStateFlow<Keys?>(null)
    private val loud = MutableStateFlow(files.loudLog.read())
    private val justLoud = MutableSharedFlow<LoudMoment>(extraBufferCapacity = 8)
    private val allowed = MutableStateFlow(SetupState())
    private val installed = MutableStateFlow(emptyList<KnownApp>())
    private val found = MutableStateFlow(GuardMemory())
    private val assistantAnswer = LastAnswer<AssistantCheck>()
    private val speechAnswer = LastAnswer<SpeechCheck>()
    private val soundAnswer = LastAnswer<SoundCheck>()
    private var wishing: Job? = null
    private var nextReviewAt = 0L

    val settings: StateFlow<Settings> = chosen.asStateFlow()

    /** The last change could not be saved yet, so the guard does not know about it. */
    val isUnsaved: StateFlow<Boolean> = unsaved.asStateFlow()

    /** Null until they have been read, which takes a moment. */
    val keys: StateFlow<Keys?> = secret.asStateFlow()
    val loudLog: StateFlow<LoudLog> = loud.asStateFlow()

    /** Each loud moment, as soon as the guard has reported it. */
    val loudMoments: SharedFlow<LoudMoment> = justLoud.asSharedFlow()

    /** These three change outside of the app, so [look] has to be called now and then. */
    val setupState: StateFlow<SetupState> = allowed.asStateFlow()
    val apps: StateFlow<List<KnownApp>> = installed.asStateFlow()

    /** What the guard has found out about apps and outputs. */
    val findings: StateFlow<GuardMemory> = found.asStateFlow()

    /** What the assistant said when it was last asked who it is. Null while nobody knows. */
    val assistantCheck: StateFlow<AssistantCheck?> = assistantAnswer.value

    /** What the computer in the home made of recorded speech when it was last tried. */
    val speechCheck: StateFlow<SpeechCheck?> = speechAnswer.value
    val soundCheck: StateFlow<SoundCheck?> = soundAnswer.value

    /** The person has a page of this app in front of them. */
    @Volatile
    var isInView = false

    /** The latest wish, and what has become of it. */
    val wishes = Wishes(::change)

    init {
        scope.launch(Dispatchers.IO) { secret.value = secrets.read() }
        scope.launch(writer) { chosen.collectLatest(::keep) }
        scope.launch {
            // Whoever switches this on is looking at the app, so Android may ask right away. But a wish can come true when a
            // film is already on, and then [KeeperService] waits for a better moment, as it does after a restart.
            settings.map { it.needsSound }.distinctUntilChanged().drop(1).collect { if (it && isInView) Listening.ask(context, justSwitchedOn = true) }
        }
    }

    fun change(edit: (Settings) -> Settings) = chosen.update { edit(it).sane() }

    /** Does not give up, because until it is in the file, a change makes no difference to the sound. */
    private suspend fun keep(wanted: Settings) {
        while (wanted != kept) {
            if (write(files.settings, wanted)) {
                kept = wanted
            } else {
                unsaved.value = true
                delay(TRY_AGAIN_MS)
            }
        }
        unsaved.value = false
    }

    /** False when this TV cannot keep keys safe, and then it does not keep them at all. */
    suspend fun changeKeys(edit: (Keys) -> Keys): Boolean = withContext(writer) {
        val changed = edit(secret.value ?: secrets.read())
        secrets.write(changed).also { if (it) secret.value = changed }
    }

    /** Finds out whether the assistant answers, and which models it has. With [isInDoubt], its last answer does not count any more. */
    suspend fun checkAssistant(isInDoubt: Boolean = false) = withContext(Dispatchers.Default) {
        val settings = chosen.value
        val keys = secret.filterNotNull().first()
        val helpers = Helpers(settings, keys)
        assistantAnswer.renew(about = Triple(settings.assistant.provider, settings.hub, keys), isInDoubt) {
            try {
                if (helpers.hasAssistant) AssistantCheck(helpers.offeredModels()) else null
            } catch (e: AssistantUnavailable) {
                AssistantCheck(problem = e.trouble.asProblem)
            }
        }
    }

    /**
     * Plays recorded speech to the computer in the home, to find out what it understands and how fast it is. While it makes
     * subtitles, it is left alone. With [isInDoubt], its last answers do not count any more.
     */
    suspend fun checkComputer(isInDoubt: Boolean = false) = withContext(Dispatchers.Default) {
        val settings = chosen.value
        val keys = secret.filterNotNull().first()
        val helpers = Helpers(settings, keys)
        val recording by lazy { context.recordedSpeech() }
        if (Listening.status.value.homeSpeech == null) speechAnswer.renew(about = settings.hub to keys.speech, isInDoubt) {
            helpers.speech("en")?.let { checkSpeechServer(it, recording) }
        }
        soundAnswer.renew(about = settings.hub to keys.listening, isInDoubt) {
            try {
                helpers.soundAnalyst()?.listen(recording)?.let { SoundCheck() }
            } catch (e: AssistantUnavailable) {
                SoundCheck(e.trouble)
            }
        }
    }

    /**
     * Keeps where the computer in the home is. A blank [password] leaves the one from before. A [code] makes the computer
     * accept questions about sounds from this TV. Returns what is wrong, or null.
     */
    suspend fun connect(hub: Hub, password: String, code: String): String? = withContext(Dispatchers.IO) {
        if (password.isNotEmpty() && !changeKeys { it.with(speech = password) }) return@withContext NO_SAFE_PLACE
        change { it.copy(hub = hub) }
        if (code.isEmpty()) return@withContext null
        try {
            when (val answer = LocalAiPairing(HomeNetwork(hub.host), hub.analysisPort).pair(code, tvName = Build.MODEL)) {
                is PairingResult.Paired -> if (changeKeys { it.with(listening = answer.key) }) {
                    change { it.copy(learning = it.learning.copy(nameSounds = true)) }
                    null
                } else {
                    NO_SAFE_PLACE
                }
                PairingResult.Mistyped -> "The code does not look like that. The rest is saved."
                PairingResult.Refused -> "The computer does not know this code. It works once and for ten minutes, and hub/pair.sh makes another one. The rest is saved."
            }
        } catch (e: AssistantUnavailable) {
            Log.i("Home", "The computer in the home did not take the code: ${e.trouble}")
            "The computer could not be asked about the code. Is it switched on, and are the address and the port for sounds right? The rest is saved."
        }
    }

    /** False when the TV cannot take its passwords away right now, and then it stays connected. */
    suspend fun forgetComputer(): Boolean {
        if (!changeKeys { it.with(speech = "", listening = "", model = "") }) return false
        change {
            val assistant = if (it.assistant.provider == AssistantProvider.HOME_SERVER) it.assistant.from(AssistantProvider.OFF) else it.assistant
            it.copy(hub = Hub(), assistant = assistant, learning = it.learning.copy(nameSounds = false))
        }
        return true
    }

    /**
     * Hands a wish to the assistant, who goes on with it even when nobody looks at the screen. An earlier one that is still
     * being worked on is given up. [again] says that it is the same wish once more, because the last answer was a failure.
     */
    fun wish(text: String, again: Boolean = false) {
        wishing?.cancel()
        // Whoever shows this wish next finds it there already.
        wishing = scope.launch(Dispatchers.Main.immediate, CoroutineStart.UNDISPATCHED) {
            wishes.fulfil(text, again) { from -> withContext(Dispatchers.IO) { ask(text, from) } }
        }
    }

    private suspend fun ask(wish: String, settings: Settings): WishOutcome {
        val model = Helpers(settings, secret.filterNotNull().first()).assistant()
            ?: return WishOutcome("", emptyList(), emptyList(), WishProblem.KEY_REFUSED)
        val recent = loud.value.moments.asReversed().map { it.asLine(::label, ZoneId.systemDefault()) }
        return Supervisor(model, installed.value).fulfil(wish, settings, WishContext(Guard.whilePlaying?.source(::label), trouble(), recent))
    }

    /** Why loud sounds may get through in the app that played last, or null when nothing speaks for that. */
    fun trouble(): String? {
        val last = Guard.whilePlaying
        return troubleWithProtection(Guard.status.value, last, found.value, switchedOn = allowed.value.guard, last.source(::label), isSaved = !unsaved.value)
    }

    /** The guard has reported a loud moment. Later it may report the same one again, when it knows more about it. */
    fun noteLoud(moment: LoudMoment) {
        val isNew = loud.value.moments.none(moment::isSameAs)
        loud.update { it.plus(moment, chosen.value.learning.keepDays) }
        keepLoud()
        if (isNew) justLoud.tryEmit(moment)
        if (chosen.value.learning.adjustItself && loud.value.needsReview(System.currentTimeMillis()) && SystemClock.elapsedRealtime() >= nextReviewAt) {
            // Whoever cannot be asked now is asked again later, and not at every loud sound.
            nextReviewAt = SystemClock.elapsedRealtime() + REVIEW_PAUSE_MS
            scope.launch { review() }
        }
    }

    /** Lets the assistant look at the loud moments, and holds down further what keeps getting through. */
    private suspend fun review() {
        val now = System.currentTimeMillis()
        val model = Helpers(chosen.value, secret.filterNotNull().first()).assistant() ?: return
        val further = try {
            LoudReview(model, ::label).of(loud.value, chosen.value, now)
        } catch (e: AssistantUnavailable) {
            return Unit.also { Log.i("Home", "The assistant could not look at the loud moments: ${e.trouble}") }
        }
        change { if (it.learning.adjustItself) it.adjusted(further) else it }
        loud.update { it.copy(reviewedAt = now) }
        keepLoud()
    }

    /** Somebody has found out what the moment that began then was. */
    fun nameLoud(at: Long, what: String) {
        loud.update { it.named(at, what) }
        keepLoud()
    }

    fun forgetLoud() {
        loud.value = LoudLog()
        keepLoud()
    }

    /** The latest moments count, even if several versions are waiting to be written. */
    private fun keepLoud() = scope.launch(writer) { write(files.loudLog, loud.value) }

    /** False when that did not work. */
    private fun <T> write(file: JsonFile<T>, value: T): Boolean = try {
        file.write(value)
        true
    } catch (e: IOException) {
        Log.w("Home", "Could not write a file: $e")
        false
    }

    fun look() {
        scope.launch(Dispatchers.IO) {
            allowed.value = setup.look()
            found.value = files.guardMemory.read()
            installed.value = context.installedApps()
        }
    }

    /** Somebody has opened the app. Some TVs end an app so thoroughly that Android leaves it alone until then. */
    fun opened() {
        setup.cameBack()
        look()
        scope.launch {
            GuardWatch(context).look(atOnce = true)
            allowed.value = setup.look()
        }
    }

    fun switchGuardOn() {
        scope.launch {
            setup.switchGuardOn()
            look()
        }
    }

    fun changeSurround() {
        setup.changeSurround()
        look()
    }

    /** The guard needs a moment to write down what it has just been told. */
    fun lookSoon() {
        scope.launch {
            delay(300)
            look()
        }
    }

    fun label(app: String?): String = installed.value.firstOrNull { it.packageName == app }?.label ?: context.appLabel(app)

    /** Where a phone in the home finds this TV. */
    fun address(): InetAddress? = context.homeAddress()

    /** Opens another app, as the home screen of the TV would. */
    fun open(app: String): Boolean {
        val packages = context.packageManager
        val start = packages.getLeanbackLaunchIntentForPackage(app) ?: packages.getLaunchIntentForPackage(app) ?: return false
        context.startActivity(start)
        return true
    }

    private companion object {
        const val REVIEW_PAUSE_MS = 3_600_000L
        const val TRY_AGAIN_MS = 30_000L
        const val NO_SAFE_PLACE = "This TV cannot keep keys and passwords safe right now, so they were not saved."
    }
}
