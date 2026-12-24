package com.danielpetty.accessibilitv.core.guard

import kotlinx.serialization.Serializable

/** What the TV shows during a [SoundCheck]. */
@Serializable
enum class CheckStep {
    /** Asks the person to start something with steady sound. */
    WAIT_FOR_SOUND,

    /** Says that the sound is about to go off. */
    ANNOUNCE,
    SILENT,

    /** Asks whether the sound went off. */
    ASK,
}

/**
 * Finds out for one app whether its sound really goes through the guard.
 *
 * The meter sits ahead of the effect, so no measurement can prove what comes out of the speakers. The guard switches
 * the sound off for a moment instead and asks the person whether it went quiet.
 */
class SoundCheck(val app: String, private val startMs: Long) {
    private var soundSinceMs: Long? = null

    /** The current step, or null when nobody answered in time. [playing] is true while the app plays something. */
    fun step(playing: Boolean, nowMs: Long): CheckStep? {
        val since = soundSinceMs
        if (since == null) {
            if (nowMs - startMs > PATIENCE_MS) return null
            if (playing) soundSinceMs = nowMs
            return CheckStep.WAIT_FOR_SOUND
        }
        val elapsed = nowMs - since
        return when {
            elapsed < LISTEN_MS -> CheckStep.WAIT_FOR_SOUND
            elapsed < LISTEN_MS + ANNOUNCE_MS -> CheckStep.ANNOUNCE
            elapsed < LISTEN_MS + ANNOUNCE_MS + SILENT_MS -> CheckStep.SILENT
            elapsed < LISTEN_MS + ANNOUNCE_MS + SILENT_MS + PATIENCE_MS -> CheckStep.ASK
            else -> null
        }
    }

    companion object {
        /** Long enough to notice, short enough not to miss much. */
        const val SILENT_MS = 3_000L
        const val ANNOUNCE_MS = 4_000L
        const val LISTEN_MS = 2_000L
        const val PATIENCE_MS = 120_000L
    }
}
