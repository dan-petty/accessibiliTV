package com.danielpetty.accessibilitv.core.guard

/** Knows when to say on top of an app that it goes without protection: once that is certain, and not again for half a day. */
class Warnings {
    /** The app and output that go without protection right now, and since when. */
    private var unprotected: String? = null
    private var sinceMs = 0L
    private val warnedMs = mutableMapOf<String, Long>()

    /** Whether to say so now. Call this after each step of the guard. */
    fun isDue(status: GuardStatus, nowMs: Long): Boolean {
        // The same words go for every input of the TV, whatever shows it.
        val key = GuardMemory.checkKey(if (status.isInput) "input" else status.app, status.output).takeIf { status.isUnprotected }
        // Nothing but silence speaks against an app in doubt. So whatever can be heard from it speaks for it.
        val isHeard = status.isDoubtful && status.loudnessDb.let { it != null && it > SILENT_DB }
        if (key != unprotected || isHeard) sinceMs = nowMs
        unprotected = key
        if (key == null || nowMs - sinceMs < if (status.isDoubtful) LONG_SILENCE_MS else CERTAIN_MS) return false
        if (warnedMs[key].let { it != null && nowMs - it < AGAIN_MS }) return false
        warnedMs[key] = nowMs
        return true
    }

    private companion object {
        const val CERTAIN_MS = 3_000L

        /** Longer than films are silent. */
        const val LONG_SILENCE_MS = 30_000L
        const val AGAIN_MS = 12 * 3_600_000L

        /** Relative to normal speech. */
        const val SILENT_DB = -40.0
    }
}
