package com.danielpetty.accessibilitv.core.subtitle

import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Notices when a phrase is over. An engine keeps its last words back until it hears more, so somebody has to tell it that
 * nothing more will come.
 *
 * Silence shows that soonest, once the words have come that were still on their way. Under music or noise there is no
 * silence, and then it shows because no new words arrive.
 */
class PauseFinder {
    /** Loudness of the sound a moment ago, as the root mean square of its samples. */
    private var usual = 0.0
    private var quietSinceMs: Long? = null
    private var wordsMs: Long? = null
    private var isOpen = false

    /** Takes the next piece of sound. True when the phrase should be finished now. */
    fun sound(samples: ShortArray, nowMs: Long): Boolean {
        val level = rms(samples)
        val isQuiet = level < max(SILENT, usual * MUCH_QUIETER)
        usual = max(level, usual * FADE_PER_SAMPLE.pow(samples.size))
        val quietSince = if (isQuiet) quietSinceMs ?: nowMs else null
        quietSinceMs = quietSince
        if (!isQuiet) isOpen = true

        val withoutWords = wordsMs?.let { nowMs - it }
        val isSilent = quietSince != null && nowMs - quietSince >= SILENCE_MS && (withoutWords == null || withoutWords >= LATE_WORDS_MS)
        val isOver = isOpen && (isSilent || withoutWords != null && withoutWords >= NO_WORDS_MS)
        if (isOver) phraseEnded()
        return isOver
    }

    /** The phrase has grown. */
    fun words(nowMs: Long) {
        wordsMs = nowMs
        isOpen = true
    }

    fun phraseEnded() {
        wordsMs = null
        isOpen = false
    }

    companion object {
        /** Too quiet to hear, on the scale of 16 bit samples. */
        const val SILENT = 30.0

        /** About 26 dB. */
        private const val MUCH_QUIETER = 0.05

        /** Forgets 26 dB in about seven seconds. */
        private const val FADE_PER_SAMPLE = 0.9999733
        private const val SILENCE_MS = 600L

        /** Words come up to a second and a half after they were spoken, but then not far apart from each other. */
        private const val LATE_WORDS_MS = 800L
        private const val NO_WORDS_MS = 2_000L

        fun rms(samples: ShortArray): Double = if (samples.isEmpty()) 0.0 else sqrt(samples.sumOf { it.toDouble() * it } / samples.size)
    }
}
