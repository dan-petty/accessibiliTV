package com.danielpetty.accessibilitv.core.learn

import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable

/** One thing that was heard, by its name in Google's AudioSet list, with a score from 0 to 1. */
data class HeardSound(val label: String, val score: Double)

/** What a computer in the home heard in a short recording. [words] is blank when nobody spoke. */
data class SoundReport(val sounds: List<HeardSound>, val words: String)

/** Listens to a short recording and says what is in it. */
interface SoundAnalyst {
    /** [samples] hold 16 000 samples a second, one channel. Throws [AssistantUnavailable] when nobody can listen. */
    suspend fun listen(samples: ShortArray): SoundReport
}
