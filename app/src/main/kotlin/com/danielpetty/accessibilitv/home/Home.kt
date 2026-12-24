package com.danielpetty.accessibilitv.home

import android.app.Application
import android.content.Context
import android.util.Log
import com.danielpetty.accessibilitv.core.assistant.KnownApp
import com.danielpetty.accessibilitv.core.guard.GuardMemory
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.storage.AppFiles
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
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

    /** For work that may go on when a screen is closed. An accident in it must not end the app. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.e("Home", "Something went wrong", e) })
    private val writer = Dispatchers.IO.limitedParallelism(1)

    private val chosen = MutableStateFlow(files.settings.read().sane())
    private val allowed = MutableStateFlow(SetupState())
    private val installed = MutableStateFlow(emptyList<KnownApp>())
    private val found = MutableStateFlow(GuardMemory())

    val settings: StateFlow<Settings> = chosen.asStateFlow()

    /** These three change outside of the app, so [look] has to be called now and then. */
    val setupState: StateFlow<SetupState> = allowed.asStateFlow()
    val apps: StateFlow<List<KnownApp>> = installed.asStateFlow()

    /** What the guard has found out about apps and outputs. */
    val findings: StateFlow<GuardMemory> = found.asStateFlow()

    fun change(edit: (Settings) -> Settings) {
        chosen.updateAndGet { edit(it).sane() }
        scope.launch(writer) {
            try {
                // The latest choice counts, even if several are waiting to be written.
                files.settings.write(chosen.value)
            } catch (e: IOException) {
                Log.w("Home", "Could not write the settings: $e")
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
