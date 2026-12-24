package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.audio.dbToPower
import com.danielpetty.accessibilitv.core.audio.powerToDb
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
    /** Sound from this app reached the meter during the check. */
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

    /** Adds what the meter shows. The start of each step is left out, because the meter averages over half a second. */
    fun add(elapsedMs: Long, rmsDb: Double) {
        if (elapsedMs % STEP_MS >= SETTLE_MS) step(elapsedMs)?.let { readings.getValue(it) += rmsDb }
    }

    fun result(): OutputTraits {
        val plain = level(Step.PLAIN)
        if (plain == null || plain <= PathWatch.NOTHING_DB) return OutputTraits(volumePlace = if (volumeAccepted) VolumePlace.BEFORE_EFFECT else VolumePlace.ELSEWHERE)
        val trimmedBy = plain - (level(Step.TRIMMED) ?: plain)
        val loweredBy = (level(Step.PLAIN_AGAIN) ?: plain) - (level(Step.VOLUME_LOWERED) ?: plain)
        return OutputTraits(
            volumePlace = when {
                !volumeAccepted -> VolumePlace.ELSEWHERE
                loweredBy < volumeDropDb / 2 -> VolumePlace.AFTER_EFFECT
                else -> VolumePlace.BEFORE_EFFECT
            },
            meterAfterEffect = trimmedBy > -TRIM_DB / 2,
            heard = true,
        )
    }

    private fun level(step: Step): Double? = readings.getValue(step).ifEmpty { null }?.let { powerToDb(it.map(::dbToPower).average()) }

    companion object {
        const val STEP_MS = 1_200L
        private const val SETTLE_MS = 700L
        private const val TRIM_DB = -12.0

        /** The tone is this loud, in dB relative to full scale: well below speech. */
        const val TONE_DB = -42.0
        val LENGTH_MS = STEP_MS * Step.entries.size
    }
}
