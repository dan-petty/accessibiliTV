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
import kotlinx.coroutines.delay

/** The switch in the TV's accessibility settings that starts the guard. [context] has to be that of the whole app. */
class GuardSwitch(private val context: Context) {
    private val resolver: ContentResolver = context.contentResolver
    private val guard = ComponentName(context, GuardService::class.java)

    val isOn: Boolean
        get() = isInList && Settings.Secure.getInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1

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
        if (isInList) {
            write(others())
            delay(PAUSE_MS)
        }
        write(others() + guard.flattenToString())
        Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
    }

    /** Android starts a guard that has died again by itself, but after a second accident in a short time it waits for half an hour. This ends the wait. */
    suspend fun startNow() {
        // Asking for the service is enough. What it answers does not matter.
        val nobody = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) = Unit
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        if (context.bindService(Intent(context, GuardService::class.java), nobody, Context.BIND_AUTO_CREATE)) {
            delay(ASKING_MS)
            context.unbindService(nobody)
        }
    }

    private val isInList get() = guard in services().map(ComponentName::unflattenFromString)

    private fun services() = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().split(':').filter { it.isNotBlank() }

    /** The accessibility services of other apps stay as they are. */
    private fun others() = services().filter { ComponentName.unflattenFromString(it) != guard }

    private fun write(services: List<String>) {
        Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, services.joinToString(":"))
    }

    private companion object {
        /** With a shorter pause some TVs do not notice that anything has changed. */
        const val PAUSE_MS = 2_000L
        const val ASKING_MS = 3_000L
    }
}
