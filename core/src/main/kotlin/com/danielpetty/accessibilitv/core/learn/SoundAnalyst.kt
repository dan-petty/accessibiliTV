package com.danielpetty.accessibilitv.core.learn

import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable

/** One thing that was heard, by its name in Google's AudioSet list, with a score from 0 to 1. */
data class HeardSound(val label: String, val score: Double)

/** What a computer in the home heard in a short recording. [words] is blank when nobody spoke. */
data class SoundReport(val sounds: List<HeardSound>, val words: String) {
    /** The sound in a word or two, such as "siren". Null when nothing was clear enough. */
    fun inAWord(): String? {
        val known = sounds.filter { heard -> SAYS_NOTHING.none { heard.label.startsWith(it) } }.sortedByDescending { it.score }
        val (common, special) = known.partition { heard -> COMMON.any { it in heard.label.lowercase() } }
        val best = special.firstOrNull { it.score >= SPECIAL_SCORE } ?: common.firstOrNull { it.score >= COMMON_SCORE }
        // "Gunshot, gunfire" says the same thing twice, and "Bang (sound)" explains itself.
        return best?.label?.substringBefore(',')?.substringBefore('(')?.trim()?.lowercase()?.ifEmpty { null }
    }

    private companion object {
        const val SPECIAL_SCORE = 0.2
        const val COMMON_SCORE = 0.4

        /** Somebody speaks or music plays almost all the time, so anything else says more. */
        val COMMON = listOf("speech", "speaking", "conversation", "music", "singing", "song", "instrument")

        /** These describe the recording and not the sound. */
        val SAYS_NOTHING = listOf("Silence", "Inside", "Outside", "Television", "Radio", "Sound effect", "Field recording", "Noise", "Environmental noise", "Echo", "Reverberation")
    }
}

/** Listens to a short recording and says what is in it. */
interface SoundAnalyst {
    /** [samples] hold 16 000 samples a second, one channel. Throws [AssistantUnavailable] when nobody can listen. */
    suspend fun listen(samples: ShortArray): SoundReport
}
