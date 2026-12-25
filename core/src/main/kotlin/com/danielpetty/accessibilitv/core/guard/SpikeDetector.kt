package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.audio.dbToPower
import com.danielpetty.accessibilitv.core.audio.powerToDb
import kotlin.math.exp
import kotlin.math.max

/** One sudden loud sound, described by numbers only. */
data class LoudEvent(
    /** Start, on the clock that the readings used. */
    val atMs: Long,
    /** The loudest half second ahead of the guard, in dB relative to speech. A shorter bang was louder than this. */
    val peakDb: Double,
    val durationMs: Long = 0,
)

/**
 * Notices sudden loud sounds, for the log. It has no part in holding them down.
 *
 * It takes the readings of Android's meter, each of which covers the last half second. A sound counts when it stands
 * 10 dB above what came before and also 10 dB above speech. Below that, the start of a sentence after a pause
 * would count as well.
 */
class SpikeDetector {
    /** Power, averaged over about a sentence. */
    private var average = 0.0
    private var background: Double? = null
    private var lastMs: Long? = null
    private var event: LoudEvent? = null
    private var calmSinceMs: Long? = null

    /** The sound that is loud right now, if any. */
    val current: LoudEvent? get() = event

    /**
     * Adds one reading. Returns a sound that has ended. [speechDb] is the level of speech in the same programme. That is an
     * estimate and can jump, but what came before stays as loud as it was.
     */
    fun add(nowMs: Long, levelDb: Double, speechDb: Double = 0.0): LoudEvent? {
        val elapsed = lastMs?.let { nowMs - it } ?: 0
        if (elapsed !in 0..GAP_MS) reset()
        lastMs = nowMs
        val power = dbToPower(levelDb)
        val before = background ?: levelDb.also { average = power }
        val hot = levelDb > max(before, speechDb) + JUMP_DB
        val loudDb = levelDb - speechDb

        val running = event ?: LoudEvent(nowMs, loudDb).takeIf { hot }
        event = running?.copy(peakDb = max(running.peakDb, loudDb))
        val lasted = nowMs - (running?.atMs ?: nowMs)
        val calmSince = if (hot && lasted < LONGEST_MS) null else calmSinceMs ?: nowMs
        calmSinceMs = calmSince
        var finished: LoudEvent? = null
        if (calmSince != null && (nowMs - calmSince >= END_MS || lasted >= LONGEST_MS)) {
            // The meter shows a sound for another half second after its end.
            finished = event?.let { it.copy(durationMs = max(SHORTEST_MS, calmSince - it.atMs - WINDOW_MS)) }
            event = null
        }

        // What counts as "before" follows slowly and stands still during silence. What has been loud for long is normal now.
        val seconds = elapsed / 1000.0
        val keep = exp(-elapsed / AVERAGE_MS)
        average = keep * average + (1 - keep) * power
        background = when {
            finished != null && hot -> levelDb
            loudDb > IGNORED_BELOW_DB -> powerToDb(average).coerceIn(before - DOWN_PER_SECOND * seconds, before + UP_PER_SECOND * seconds)
            else -> before
        }
        return finished
    }

    fun reset() {
        background = null
        lastMs = null
        event = null
        calmSinceMs = null
    }

    companion object {
        /** Syllables of normal speech stand up to about 8 dB above its average, so this leaves them out. */
        const val JUMP_DB = 10.0

        /** What the meter shows at once. So a sound may have begun this long before it is noticed. */
        const val WINDOW_MS = 500L
        private const val AVERAGE_MS = 1_500.0
        private const val SHORTEST_MS = 100L
        private const val END_MS = 300L
        private const val LONGEST_MS = 15_000L
        private const val GAP_MS = 1_000L
        private const val IGNORED_BELOW_DB = -28.0
        private const val UP_PER_SECOND = 5.0
        private const val DOWN_PER_SECOND = 1.0
    }
}
