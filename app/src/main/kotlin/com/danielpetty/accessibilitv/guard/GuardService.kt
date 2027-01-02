package com.danielpetty.accessibilitv.guard

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import com.danielpetty.accessibilitv.core.guard.GuardStatus
import com.danielpetty.accessibilitv.core.guard.Warnings
import com.danielpetty.accessibilitv.core.guard.source
import com.danielpetty.accessibilitv.core.guard.warning
import com.danielpetty.accessibilitv.core.link.FromGuard
import com.danielpetty.accessibilitv.core.link.ToGuard
import com.danielpetty.accessibilitv.home.appLabel
import com.danielpetty.accessibilitv.storage.AppFiles
import java.io.FileDescriptor
import java.io.PrintWriter

/**
 * Keeps the guard running, in a process of its own.
 *
 * Android starts an accessibility service together with the TV, keeps it going and lets it draw over other apps. It
 * learns which app is in front, and has no permission to see what other apps show.
 */
class GuardService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var overlay: Overlay
    private lateinit var home: HomeLink
    private var loop: GuardLoop? = null

    // These belong to the thread of the guard. The first one may be read by others.
    @Volatile
    private var reported: GuardStatus? = null
    private var reportedMs = 0L
    private val warnings = Warnings()

    override fun onServiceConnected() {
        // Android may call this twice.
        if (loop != null) return
        home = HomeLink(this, ::receive).apply { open() }
        loop = GuardLoop(
            this, AppFiles(this), ::report,
            onLoud = { home.send(FromGuard.Loud(it)) },
            onTookOver = { home.send(FromGuard.TookOver) },
        ).also {
            overlay = Overlay(this, it::answerSoundCheck)
            it.start()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        loop?.screenChanged(appInFront(event))
    }

    override fun onInterrupt() = Unit

    /** For `adb shell dumpsys activity service accessibilitv`, which helps to find out what goes wrong on a TV. */
    override fun dump(file: FileDescriptor?, writer: PrintWriter, words: Array<out String>?) {
        writer.println("App in front: ${loop?.appInFront}")
        writer.println("Open inputs: ${loop?.openInputs}")
        writer.println(reported ?: "The guard has not said anything yet.")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        stop()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        stop()
        super.onDestroy()
    }

    private fun stop() {
        val loop = loop ?: return
        this.loop = null
        loop.stop()
        overlay.hideAll()
        home.send(FromGuard.Goodbye)
        home.close()
    }

    private fun receive(message: ToGuard) {
        // Without the loop, the guard has just been switched off.
        val loop = loop ?: return
        when (message) {
            is ToGuard.ShowNotice -> overlay.showNotice(message.text)
            is ToGuard.ShowSubtitles -> overlay.showSubtitles(message.frame, message.style)
            else -> Unit
        }
        loop.receive(message)
    }

    /** Runs on the thread of the guard, after each of its steps. */
    private fun report(status: GuardStatus) {
        val nowMs = SystemClock.elapsedRealtime()
        val before = reported
        val urgent = before == null || status.copy(loudnessDb = before.loudnessDb, gainDb = before.gainDb) != before
        if (urgent || nowMs - reportedMs >= REPORT_EVERY_MS) {
            home.send(FromGuard.Status(status))
            reportedMs = nowMs
            reported = status
        }
        if (status.check != before?.check) main.post { overlay.showCheck(status.check, appLabel(status.app)) }
        if (warnings.isDue(status, nowMs)) status.warning(status.source(::appLabel)).let { main.post { overlay.showNotice(it) } }
    }

    private companion object {
        const val REPORT_EVERY_MS = 250L
    }
}

/** These parts of Android only show something on top of an app. The settings look like a small panel, but Android calls them a full screen. */
private val NOT_APPS = setOf("android", "com.android.systemui", "com.android.tv.settings")

/** The app that has come to the front, or null when [event] does not say so. This app itself does not count. */
internal fun Context.appInFront(event: AccessibilityEvent): String? {
    // Smaller windows lie on top of an app, such as the volume bar that some makers put on their TVs.
    if (!event.isFullScreen) return null
    val app = event.packageName?.toString() ?: return null
    val keyboard = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
    return app.takeUnless { it == packageName || it == keyboard || it in NOT_APPS }
}
