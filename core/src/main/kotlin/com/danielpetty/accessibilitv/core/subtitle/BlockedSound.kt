package com.danielpetty.accessibilitv.core.subtitle

import com.danielpetty.accessibilitv.core.guard.Coverage
import com.danielpetty.accessibilitv.core.guard.GuardStatus

/**
 * Notices when an app keeps its sound to itself. Android then hands out silence and says nothing about it, so the only sign
 * is that the guard hears something at the same time.
 */
class BlockedSound {
    private var app: String? = null
    private var isInput = false
    private var silentSinceMs: Long? = null

    /** What the guard has last said about the one that does so, or null while nobody does. May be read from any thread. */
    @Volatile
    var blocked: GuardStatus? = null
        private set

    /** Takes a piece of what Android has handed out, and what the guard says about the same time. */
    fun sound(samples: ShortArray, guard: GuardStatus?, nowMs: Long) {
        if (PauseFinder.rms(samples) >= PauseFinder.SILENT) return start(guard)
        // That nobody gets hold of a channel of the TV says nothing about the app that shows it.
        if (guard?.app != app || (guard?.isInput == true) != isInput) start(guard)
        // Sound that goes past the guard is nothing that it could measure.
        val loudness = guard?.loudnessDb.takeUnless { guard?.coverage == Coverage.BYPASSED && !guard.isDoubtful }
        if (guard == null || !guard.playing || loudness != null && loudness < AUDIBLE_DB) {
            silentSinceMs = null
            return
        }
        val since = silentSinceMs ?: nowMs.also { silentSinceMs = it }
        // Without a reading of the loudness it could also be a quiet scene.
        if (nowMs - since >= if (loudness != null) CERTAIN_MS else UNMEASURED_MS) blocked = guard
    }

    private fun start(guard: GuardStatus?) {
        app = guard?.app
        isInput = guard?.isInput == true
        silentSinceMs = null
        blocked = null
    }

    private companion object {
        /** Relative to normal speech. Even this would be far above what counts as silence here. */
        const val AUDIBLE_DB = -20.0
        const val CERTAIN_MS = 8_000L
        const val UNMEASURED_MS = 30_000L
    }
}
