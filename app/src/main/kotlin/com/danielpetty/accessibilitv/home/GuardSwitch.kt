package com.danielpetty.accessibilitv.home

import android.Manifest
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import com.danielpetty.accessibilitv.guard.GuardService

/** The switch in the TV's accessibility settings that starts the guard. */
class GuardSwitch(private val context: Context) {
    private val resolver: ContentResolver = context.contentResolver
    private val guard = ComponentName(context, GuardService::class.java)

    val isOn: Boolean
        get() = guard in services().map(ComponentName::unflattenFromString) && Settings.Secure.getInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1

    /** The app may only move the switch itself after `adb shell pm grant`. */
    val canBeMoved: Boolean
        get() = context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun turnOff() = write(others())

    fun turnOn() {
        write(others() + guard.flattenToString())
        Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
    }

    private fun services() = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().split(':').filter { it.isNotBlank() }

    /** The accessibility services of other apps stay as they are. */
    private fun others() = services().filter { ComponentName.unflattenFromString(it) != guard }

    private fun write(services: List<String>) {
        Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, services.joinToString(":"))
    }
}
