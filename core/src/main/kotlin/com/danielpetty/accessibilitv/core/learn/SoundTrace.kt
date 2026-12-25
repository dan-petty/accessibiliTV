package com.danielpetty.accessibilitv.core.learn

import kotlin.math.roundToInt

/** What stays loud, or is loud again and again with less than this in between, is one loud moment. */
internal const val CALM_MS = 2_000L

/** What was heard within the last minute or so, step by step. It only ever exists in memory. */
internal class SoundTrace {
    val signs = Signs(LongArray(CAPACITY / BLOCK), LongArray(CAPACITY / BLOCK))

    /** [BANDS] levels for each step, in halves of a dB around their average. */
    val levels = ByteArray(CAPACITY * BANDS)

    /** The loudness of the last half second for each step, in dB relative to normal speech. */
    val loudness = ByteArray(CAPACITY)
    var steps = 0
        private set
    private var startMs = 0L

    // The latest snapshot and the latest two steps.
    private var snapshotMs = 0L
    private var snapshot = DoubleArray(BANDS)
    private var before = DoubleArray(BANDS)
    private var twoBefore = DoubleArray(BANDS)

    fun timeOf(step: Int) = startMs + step * STEP_MS

    fun stepAt(ms: Long) = ((ms - startMs) / STEP_MS).toInt()

    /**
     * Adds a snapshot that ended at [atMs]. Snapshots do not come at regular times, so the steps are put on straight lines
     * between them. Calls [onStep] after each step.
     */
    fun add(atMs: Long, bands: DoubleArray, loudDb: Double, onStep: () -> Unit) {
        if (steps == 0) startMs = atMs
        while (timeOf(steps) <= atMs) {
            if (steps == CAPACITY) forgetOlderHalf()
            loudness[steps] = loudDb.roundToInt().coerceIn(-100, 100).toByte()
            val share = if (steps == 0) 1.0 else (timeOf(steps) - snapshotMs).toDouble() / (atMs - snapshotMs)
            addStep(DoubleArray(BANDS) { snapshot[it] + (bands[it] - snapshot[it]) * share })
            onStep()
        }
        snapshotMs = atMs
        snapshot = bands
    }

    private fun addStep(bands: DoubleArray) {
        val average = bands.average()
        for (band in 0 until BANDS) levels[steps * BANDS + band] = ((bands[band] - average) * 2).roundToInt().toByte()
        if (steps >= 2) {
            for (pair in 0 until Signs.PAIRS) {
                val change = bands[pair] - bands[pair + 1] - (twoBefore[pair] - twoBefore[pair + 1])
                val sign = 1L shl (steps % BLOCK * Signs.PAIRS + pair)
                if (change >= CLEAR_DB) signs.grown[steps / BLOCK] = signs.grown[steps / BLOCK] or sign
                if (change <= -CLEAR_DB) signs.shrunk[steps / BLOCK] = signs.shrunk[steps / BLOCK] or sign
            }
        }
        twoBefore = before
        before = bands
        steps++
    }

    private fun forgetOlderHalf() {
        val half = CAPACITY / 2
        levels.copyInto(levels, 0, half * BANDS)
        loudness.copyInto(loudness, 0, half)
        for (all in listOf(signs.grown, signs.shrunk)) {
            all.copyInto(all, 0, half / BLOCK)
            all.fill(0, half / BLOCK)
        }
        steps -= half
        startMs += half * STEP_MS
    }

    fun clear() {
        signs.grown.fill(0)
        signs.shrunk.fill(0)
        steps = 0
    }

    private companion object {
        /** Half of this must be longer than what [Surprises] looks back on. */
        const val CAPACITY = 100 * 40

        /** A smaller change says nothing, because codecs and other sound move the levels as much. */
        const val CLEAR_DB = 0.7
    }
}
