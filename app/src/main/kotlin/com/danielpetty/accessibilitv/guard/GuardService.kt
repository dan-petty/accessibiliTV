package com.danielpetty.accessibilitv.guard

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import com.danielpetty.accessibilitv.core.guard.GuardMemory
import com.danielpetty.accessibilitv.core.guard.GuardStatus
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

    /** The app and output that go without protection right now, and since when. */
    private var unprotected: Pair<String, Long>? = null
    private val warnedMs = mutableMapOf<String, Long>()

    override fun onServiceConnected() {
        // Android may call this twice.
        if (loop != null) return
        home = HomeLink(this, ::receive).apply { open() }
        loop = GuardLoop(this, AppFiles(this), ::report, onLoud = { home.send(FromGuard.Loud(it)) }).also {
            overlay = Overlay(this, it::answerSoundCheck)
            it.start()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val app = event.packageName?.toString() ?: return
        val keyboard = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
        if (app != packageName && app != keyboard && app !in NOT_APPS) loop?.appInFront = app
    }

    override fun onInterrupt() = Unit

    /** For `adb shell dumpsys activity service accessibilitv`, which helps to find out what goes wrong on a TV. */
    override fun dump(file: FileDescriptor?, writer: PrintWriter, words: Array<out String>?) {
        writer.println("App in front: ${loop?.appInFront}")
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
        warn(status, nowMs)
    }

    /** Says so on the screen when an app is not protected, but only once it is certain and not again for half a day. */
    private fun warn(status: GuardStatus, nowMs: Long) {
        if (!status.isUnprotected) return run { unprotected = null }
        val key = GuardMemory.checkKey(status.app, status.output)
        val since = unprotected?.takeIf { it.first == key }?.second ?: nowMs.also { unprotected = key to it }
        val warnedBefore = warnedMs[key]
        val certainMs = if (status.isDoubtful) LONG_SILENCE_MS else CERTAIN_MS
        if (nowMs - since < certainMs || warnedBefore != null && nowMs - warnedBefore < WARN_AGAIN_MS) return
        warnedMs[key] = nowMs
        val warning = status.warning(appLabel(status.app))
        main.post { overlay.showNotice(warning) }
    }

    private companion object {
        const val REPORT_EVERY_MS = 250L
        const val CERTAIN_MS = 3_000L

        /** Longer than films are silent. */
        const val LONG_SILENCE_MS = 30_000L
        const val WARN_AGAIN_MS = 12 * 3_600_000L

        /** Windows that appear on top of an app, such as the volume bar. */
        val NOT_APPS = setOf("android", "com.android.systemui")
    }
}
