package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.audio.SILENCE_DB
import com.danielpetty.accessibilitv.core.audio.dbToPower
import com.danielpetty.accessibilitv.core.audio.powerToDb
import kotlinx.serialization.Serializable
import kotlin.math.exp
import kotlin.math.max

/** One sudden loud sound, described by numbers only. It holds no audio. */
@Serializable
data class LoudEvent(
    /** Start, on the clock that the readings used. */
    val atMs: Long,
    /** How far the loudest moment stood above what came before, in dB. */
    val jumpDb: Double,
    /** The loudest moment ahead of the guard, in dB relative to normal speech. */
    val peakDb: Double,
    /** How long it took to get loud. */
    val riseMs: Long,
    val durationMs: Long,
)

/**
 * Notices sudden loud sounds, for the log and for learning. It has no part in holding them down.
 *
 * Levels are loudness ahead of the effect, relative to normal speech, with one reading about every 20 ms. A sound counts
 * when it stands 10 dB above what came before and also 10 dB above normal speech. Below that, the start of a sentence
 * after a pause would count as well.
 */
class SpikeDetector {
    /** Power, averaged over a syllable and over a sentence. */
    private var fast = 0.0
    private var slow = 0.0
    private var background: Double? = null
    private var lastMs: Long? = null
    private val recent = ArrayDeque<Pair<Long, Double>>()
    private var event: LoudEvent? = null
    private var belowSinceMs: Long? = null

    /** The sound that is loud right now, if any. */
    val current: LoudEvent? get() = event

    /** Adds one reading. Returns a finished event once it has ended. */
    fun add(nowMs: Long, levelDb: Double): LoudEvent? {
        val elapsed = lastMs?.let { nowMs - it } ?: 0
        if (elapsed < 0 || elapsed > GAP_MS) reset()
        lastMs = nowMs
        val power = dbToPower(levelDb)
        val first = background == null
        fast = if (first) power else smooth(fast, power, elapsed, FAST_MS)
        slow = if (first) power else smooth(slow, power, elapsed, SLOW_MS)
        val level = max(powerToDb(fast), SILENCE_DB)
        val before = background ?: level.also { background = it }

        recent.addLast(nowMs to level)
        while (recent.first().first < nowMs - RISE_WINDOW_MS) recent.removeFirst()

        val reference = max(before, 0.0)
        val hot = level > reference + JUMP_DB
        var finished: LoudEvent? = null
        val running = event
        if (running == null) {
            if (hot) {
                val low = recent.minBy { it.second }
                event = LoudEvent(nowMs, level - reference, level, nowMs - low.first, 0)
                belowSinceMs = null
            }
        } else {
            val updated = running.copy(jumpDb = max(running.jumpDb, level - reference), peakDb = max(running.peakDb, level))
            event = updated
            if (hot && nowMs - running.atMs < LONGEST_MS) {
                belowSinceMs = null
            } else {
                val since = belowSinceMs ?: nowMs.also { belowSinceMs = it }
                if (nowMs - since >= END_MS || nowMs - running.atMs >= LONGEST_MS) {
                    finished = updated.copy(durationMs = since - updated.atMs)
                    event = null
                    if (hot) background = level
                }
            }
        }
        // What counts as "before" follows slowly and stands still during silence.
        if (level > IGNORED_BELOW_DB) {
            val seconds = elapsed / 1000.0
            background = powerToDb(slow).coerceIn(before - DOWN_PER_SECOND * seconds, before + UP_PER_SECOND * seconds)
        }
        return finished
    }

    private fun smooth(old: Double, new: Double, elapsedMs: Long, timeMs: Double): Double {
        val keep = exp(-elapsedMs / timeMs)
        return keep * old + (1 - keep) * new
    }

    fun reset() {
        background = null
        lastMs = null
        recent.clear()
        event = null
        belowSinceMs = null
    }

    companion object {
        /** Syllables of normal speech stand up to about 8 dB above its average, so this leaves them out. */
        const val JUMP_DB = 10.0
        private const val FAST_MS = 35.0
        private const val SLOW_MS = 1_500.0
        private const val RISE_WINDOW_MS = 120L
        private const val END_MS = 300L
        private const val LONGEST_MS = 15_000L
        private const val GAP_MS = 1_000L
        private const val IGNORED_BELOW_DB = -28.0
        private const val UP_PER_SECOND = 5.0
        private const val DOWN_PER_SECOND = 1.0
    }
}
