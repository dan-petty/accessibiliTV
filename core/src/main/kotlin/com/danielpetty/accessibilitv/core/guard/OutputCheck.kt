package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.audio.dbToPower
import com.danielpetty.accessibilitv.core.audio.powerToDb
import kotlin.math.abs
import kotlinx.serialization.Serializable

/** Where the TV applies its volume. Limits have to follow the volume when it comes before the effect. */
@Serializable
enum class VolumePlace {
    BEFORE_EFFECT,

    /** In the amplifier of the TV. */
    AFTER_EFFECT,

    /** In the TV, soundbar or receiver at the other end of the cable. Android cannot set it. */
    ELSEWHERE,
}

/** How one sound output of this TV behaves. */
@Serializable
data class OutputTraits(
    val volumePlace: VolumePlace = VolumePlace.BEFORE_EFFECT,
    val meterAfterEffect: Boolean = false,
    /** The test tone reached the meter, so the rest was measured and not guessed. */
    val heard: Boolean = false,
)

/**
 * Finds out how a sound output behaves, with a quiet steady tone that this app plays itself. It first turns the tone
 * down with the effect and then with the volume, and looks at what the meter shows. It never makes anything louder.
 */
class OutputCheck(private val volumeAccepted: Boolean, private val volumeDropDb: Double) {
    enum class Step(val trimDb: Double, val volumeLowered: Boolean) {
        PLAIN(0.0, false),
        TRIMMED(TRIM_DB, false),
        PLAIN_AGAIN(0.0, false),
        VOLUME_LOWERED(0.0, true),
    }

    private val readings = Step.entries.associateWith { mutableListOf<Double>() }

    fun step(elapsedMs: Long): Step? = Step.entries.getOrNull((elapsedMs / STEP_MS).toInt())

    /**
     * Adds what the meter shows. The start of each step is left out, because sound takes a moment to get through and the
     * meter averages over half a second.
     */
    fun add(elapsedMs: Long, rmsDb: Double) {
        if (elapsedMs % STEP_MS >= SETTLE_MS) step(elapsedMs)?.let { readings.getValue(it) += rmsDb }
    }

    /**
     * What the readings say. When the tone was not heard, or not the same the second time, only the place of the volume
     * is known, and only roughly: it is taken to be ahead of the effect, which errs on the side of lower limits.
     */
    fun result(): OutputTraits {
        val plain = level(Step.PLAIN)
        val trimmed = level(Step.TRIMMED)
        val again = level(Step.PLAIN_AGAIN)
        val lowered = level(Step.VOLUME_LOWERED)
        val clear = plain != null && trimmed != null && again != null && lowered != null &&
            minOf(plain, trimmed, again, lowered) > PathWatch.NOTHING_DB && abs(plain - again) <= STEADY_DB
        if (!clear) return OutputTraits(volumePlace = if (volumeAccepted) VolumePlace.BEFORE_EFFECT else VolumePlace.ELSEWHERE)
        return OutputTraits(
            volumePlace = when {
                !volumeAccepted -> VolumePlace.ELSEWHERE
                again - lowered < volumeDropDb / 2 -> VolumePlace.AFTER_EFFECT
                else -> VolumePlace.BEFORE_EFFECT
            },
            meterAfterEffect = plain - trimmed > -TRIM_DB / 2,
            heard = true,
        )
    }

    private fun level(step: Step): Double? = readings.getValue(step).ifEmpty { null }?.let { powerToDb(it.map(::dbToPower).average()) }

    companion object {
        const val STEP_MS = 1_500L
        private const val SETTLE_MS = 1_000L
        private const val TRIM_DB = -12.0
        private const val STEADY_DB = 1.5

        /** How loud the tone is at full volume, in dB relative to full scale. Hardly anyone hears that in a room. */
        const val TONE_DB = -60.0
        val LENGTH_MS = STEP_MS * Step.entries.size
    }
}
