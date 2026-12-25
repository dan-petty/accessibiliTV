package com.danielpetty.accessibilitv.home

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import com.danielpetty.accessibilitv.guard.GuardService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** The switch in the TV's accessibility settings that starts the guard. [context] has to be that of the whole app. */
class GuardSwitch(private val context: Context) {
    private val resolver: ContentResolver = context.contentResolver
    private val guard = ComponentName(context, GuardService::class.java)

    val isOn: Boolean
        get() = isInList && Settings.Secure.getInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1

    /** Android has started the guard then, or has given it up. */
    val isInList: Boolean
        get() = guard in services().map(ComponentName::unflattenFromString)

    /** The accessibility services of other apps that are on. Some TVs write them in another order, or with longer names. */
    val otherServices: Set<String>
        get() = others().mapNotNull { ComponentName.unflattenFromString(it)?.flattenToString() }.toSet()

    /** The app may only move the switch itself after `adb shell pm grant`. */
    val canBeMoved: Boolean
        get() = context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** Android has the guard running. It gives up a guard that ends too often, or that the TV does not let start, and leaves the switch on. */
    val guardRuns: Boolean
        get() = context.getSystemService(AccessibilityManager::class.java)
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { ComponentName.unflattenFromString(it.id) == guard }

    /** If the switch is on already, it goes off first. Only then does Android start a guard that it has given up. */
    suspend fun turnOn() {
        if (!isInList) {
            putOnList()
            // Android 11 can take a guard that somebody has stopped with the rest of the app for one that it has given up.
            startNow()
            if (guardRuns) return
        }
        write(others())
        delay(PAUSE_MS)
        putOnList()
    }

    private fun putOnList() {
        write(others() + guard.flattenToString())
        Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
    }

    /**
     * Android starts a guard that has died again by itself, but after a second accident in a short time it waits for half an
     * hour. This ends the wait. When it returns, a guard that Android has not given up is running.
     *
     * It must not return any sooner. If the switch goes off and on while the guard is still starting, Android ends up with
     * two lines to it, and the guard no longer hears what happens on the screen.
     */
    suspend fun startNow() {
        val started = CompletableDeferred<Unit>()
        // Asking for the service is enough. What it answers does not matter, only when.
        val nobody = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                started.complete(Unit)
            }

            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        val isStarting = context.bindService(Intent(context, GuardService::class.java), nobody, Context.BIND_AUTO_CREATE)
        // Android tells everybody who waits for the guard at the same time, so then its line for the accessibility service is up.
        if (isStarting && withTimeoutOrNull(STARTING_MS) { started.await() } != null) delay(TELLING_MS)
        context.unbindService(nobody)
    }

    private fun services() = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().split(':').filter { it.isNotBlank() }

    /** The accessibility services of other apps stay as they are. */
    private fun others() = services().filter { ComponentName.unflattenFromString(it) != guard }

    private fun write(services: List<String>) {
        Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, services.joinToString(":"))
    }

    private companion object {
        /** With a shorter pause some TVs do not notice that anything has changed. */
        const val PAUSE_MS = 2_000L

        /** Slow TVs need many seconds to start a process while they wake up. */
        const val STARTING_MS = 15_000L
        const val TELLING_MS = 1_000L
    }
}
