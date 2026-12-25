package com.danielpetty.accessibilitv.core.learn

import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable

/** One thing that was heard, by its name in Google's AudioSet list, with a score from 0 to 1. */
data class HeardSound(val label: String, val score: Double)

/** Listens to a short recording and says what is in it. */
interface SoundAnalyst {
    /** [samples] hold 16 000 samples a second, one channel. Throws [AssistantUnavailable] when nobody can listen. */
    suspend fun listen(samples: ShortArray): List<HeardSound>
}

/** The word for a sound when it was somebody who spoke. Subtitles say that better. */
const val VOICE = "voice"

/** What was heard, in a word or two, such as "siren". Null when nothing was clear enough. */
fun List<HeardSound>.inAWord(): String? {
    val clear = filter { heard -> SAYS_NOTHING.none { heard.label.startsWith(it) } && heard.score >= if (heard.isCommon) COMMON_SCORE else SPECIAL_SCORE }
    // The wide word often has the better score: what is certainly an animal is probably a dog.
    val best = clear.sortedByDescending { it.score }.minByOrNull { if (it.isCommon) 2 else if (it.word in WIDE) 1 else 0 }
    return best?.word?.ifEmpty { null }
}

private const val SPECIAL_SCORE = 0.2
private const val COMMON_SCORE = 0.4

private val HeardSound.isSpoken get() = SPOKEN.any { it in label.substringBefore(',').lowercase() }

/** Somebody speaks or music plays almost all the time, so anything else says more. */
private val HeardSound.isCommon get() = isSpoken || MUSICAL.any { it in label.lowercase() }

/** "Gunshot, gunfire" says the same thing twice, "Bang (sound)" explains itself, and a police car is only heard by its siren. */
private val HeardSound.word
    get() = when {
        isSpoken -> VOICE
        "(siren)" in label -> "siren"
        else -> label.substringBefore(',').substringBefore('(').trim().lowercase()
    }

private val SPOKEN = listOf("speech", "conversation", "narration")
private val MUSICAL = listOf("music", "singing", "song", "instrument")

/** Each of these stands above many others in the list. */
private val WIDE = setOf(
    "animal", "domestic animals", "livestock", "wild animals", "fowl", "bird", "insect", "vehicle", "motor vehicle", "emergency vehicle",
    "rail transport", "engine", "mechanisms", "tools", "alarm", "bell", "change ringing", "water", "liquid", "wood", "glass",
)

/** These describe the recording and not the sound. */
private val SAYS_NOTHING = listOf("Silence", "Inside", "Outside", "Television", "Radio", "Sound effect", "Field recording", "Noise", "Environmental noise", "Echo", "Reverberation")
