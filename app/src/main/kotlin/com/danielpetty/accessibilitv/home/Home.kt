package com.danielpetty.accessibilitv.home

import android.app.Application
import android.content.Context
import android.util.Log
import com.danielpetty.accessibilitv.connect.Keys
import com.danielpetty.accessibilitv.core.assistant.KnownApp
import com.danielpetty.accessibilitv.core.guard.GuardMemory
import com.danielpetty.accessibilitv.core.guard.LoudLog
import com.danielpetty.accessibilitv.core.guard.LoudMoment
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.storage.JsonFile
import com.danielpetty.accessibilitv.core.subtitle.needsSound
import com.danielpetty.accessibilitv.listening.Listening
import com.danielpetty.accessibilitv.storage.AppFiles
import com.danielpetty.accessibilitv.storage.Secrets
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Both processes of the app start with this class. Only the main one ever asks for [home]. */
class TvApp : Application() {
    val home by lazy { Home(this) }
}

val Context.home: Home get() = (applicationContext as TvApp).home

/** Everything outside of the guard that has to outlive a screen. */
class Home(private val context: Context) {
    val files = AppFiles(context)
    val setup = Setup(context)
    val version: String = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    /** For work that may go on when a screen is closed. An accident in it must not end the app. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.e("Home", "Something went wrong", e) })
    private val writer = Dispatchers.IO.limitedParallelism(1)

    private val secrets = Secrets(context)

    private val chosen = MutableStateFlow(files.settings.read().sane())
    private val secret = MutableStateFlow<Keys?>(null)
    private val loud = MutableStateFlow(files.loudLog.read())
    private val justLoud = MutableSharedFlow<LoudMoment>(extraBufferCapacity = 8)
    private val allowed = MutableStateFlow(SetupState())
    private val installed = MutableStateFlow(emptyList<KnownApp>())
    private val found = MutableStateFlow(GuardMemory())

    val settings: StateFlow<Settings> = chosen.asStateFlow()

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

    init {
        scope.launch(Dispatchers.IO) { secret.value = secrets.read() }
        scope.launch {
            // Whoever switches this on is looking at the app, so Android may ask right away. After a restart it may not.
            settings.map { it.needsSound }.distinctUntilChanged().drop(1).collect { if (it) Listening.ask(context, justSwitchedOn = true) }
        }
    }

    fun change(edit: (Settings) -> Settings) {
        chosen.update { edit(it).sane() }
        keep(files.settings, chosen)
    }

    /** False when this TV cannot keep keys safe, and then it does not keep them at all. */
    suspend fun changeKeys(edit: (Keys) -> Keys): Boolean = withContext(writer) {
        val changed = edit(secret.value ?: secrets.read())
        secrets.write(changed).also { if (it) secret.value = changed }
    }

    fun noteLoud(moment: LoudMoment) {
        loud.update { it.plus(moment, chosen.value.learning.keepDays) }
        keep(files.loudLog, loud)
        justLoud.tryEmit(moment)
    }

    /** Somebody has found out what the moment that began then was. */
    fun nameLoud(at: Long, what: String) {
        loud.update { it.named(at, what) }
        keep(files.loudLog, loud)
    }

    fun forgetLoud() {
        loud.value = LoudLog()
        keep(files.loudLog, loud)
    }

    private fun <T> keep(file: JsonFile<T>, latest: StateFlow<T>) {
        scope.launch(writer) {
            try {
                // The latest value counts, even if several are waiting to be written.
                file.write(latest.value)
            } catch (e: IOException) {
                Log.w("Home", "Could not write a file: $e")
            }
        }
    }

    fun look() {
        scope.launch(Dispatchers.IO) {
            allowed.value = setup.look()
            found.value = files.guardMemory.read()
            if (installed.value.isEmpty()) installed.value = context.installedApps()
        }
    }

    /** The guard needs a moment to write down what it has just been told. */
    fun lookSoon() {
        scope.launch {
            delay(300)
            look()
        }
    }

    fun label(app: String?): String = installed.value.firstOrNull { it.packageName == app }?.label ?: context.appLabel(app)

    /** Opens another app, as the home screen of the TV would. */
    fun open(app: String): Boolean {
        val packages = context.packageManager
        val start = packages.getLeanbackLaunchIntentForPackage(app) ?: packages.getLaunchIntentForPackage(app) ?: return false
        context.startActivity(start)
        return true
    }
}
