package com.danielpetty.accessibilitv.core.guard

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max

/** Where the TV applies its volume. Limits have to follow the volume when it comes before the effect. */
@Serializable
enum class VolumePlace {
    BEFORE_EFFECT,

    /** In the amplifier of the TV, or in headphones or a soundbar to which Android passes it on. */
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
 * Finds out how a sound output behaves, with a quiet steady tone that this app plays itself. The effect turns the tone down
 * for a moment, and the meter shows whether it hears that. How loud the tone arrives tells where the volume is applied. The
 * volume itself stays as it is, because some soundbars take every change of it for a key press.
 *
 * The menus of the TV click, and such a click is louder than the tone. But its peak lies far above its average, and that
 * of a steady tone does not. The rest only counts when there is enough of it, when it is steady, and when it is about as
 * loud as it can be.
 */
class OutputCheck(
    /** How loud the tone starts out, in dB relative to full scale. */
    private val toneDb: Double,
    /** How far the volume turns the tone down when it comes before the effect. */
    private val volumeDb: Double,
    /** The same when it comes after the effect, but Android helps the headphones at such a low step. See [Volume.dbAnyway]. */
    private val anywayDb: Double = 0.0,
    /** The limits let the tone through. Otherwise a meter behind them may not hear how loud it was. */
    private val isLetThrough: Boolean = false,
) {
    enum class Step(val trimDb: Double) { PLAIN(0.0), TRIMMED(TRIM_DB), PLAIN_AGAIN(0.0) }

    data class Shown(
        /** Null when the tone cannot tell. Close to full volume it is equally loud in both cases. */
        val volumePlace: VolumePlace?,
        /** Whether the meter hears what the effect does. */
        val meterAfterEffect: Boolean,
    )

    private val readings = Step.entries.associateWith { mutableListOf<Double?>() }

    fun step(elapsedMs: Long): Step? = Step.entries.getOrNull((elapsedMs / STEP_MS).toInt())

    /**
     * Adds what the meter shows. The start of each step is left out, because sound takes a moment to get through and the
     * meter averages over half a second.
     */
    fun add(elapsedMs: Long, rmsDb: Double, peakDb: Double) {
        if (elapsedMs % STEP_MS < SETTLE_MS) return
        step(elapsedMs)?.let { readings.getValue(it) += rmsDb.takeIf { peakDb - rmsDb <= MOST_PEAK_DB } }
    }

    /** What the readings say, or null when they do not fit together. */
    fun result(): Shown? {
        val (plain, trimmed, again) = Step.entries.map { level(it) ?: return null }
        if (abs(plain - again) > STEADY_DB) return null
        val meterAfterEffect = when {
            abs(plain - trimmed + TRIM_DB) <= STEADY_DB -> true
            abs(plain - trimmed) <= STEADY_DB -> false
            else -> return null
        }
        val apartDb = anywayDb - volumeDb
        if (apartDb < CLEAR_DB || meterAfterEffect && !isLetThrough) return Shown(null, meterAfterEffect)
        // Something else in the TV may change the tone a little. That does not matter while only one of both is near.
        val nearDb = max(STEADY_DB, apartDb / 4)
        val volumePlace = when (minOf(plain, again) - toneDb) {
            in volumeDb - nearDb..volumeDb + nearDb -> VolumePlace.BEFORE_EFFECT
            in anywayDb - nearDb..nearDb -> VolumePlace.AFTER_EFFECT
            else -> return null
        }
        return Shown(volumePlace, meterAfterEffect)
    }

    /** So little of the tone has arrived, if anything, that the meter may lose it when the effect turns it down as well. */
    val isFaint: Boolean get() = readings.values.flatten().let { all -> all.isNotEmpty() && all.all { it != null && it <= FAINT_DB } }

    /** Other sound can only add to the tone, so the lowest reading is the best one. */
    private fun level(step: Step): Double? {
        val all = readings.getValue(step)
        val clean = all.filterNotNull()
        if (clean.isEmpty() || clean.size * 2 < all.size) return null
        return clean.min().takeIf { it > PathWatch.NOTHING_DB && clean.max() - it <= STEADY_DB }
    }

    companion object {
        const val STEP_MS = 1_500L
        private const val SETTLE_MS = 1_000L
        private const val TRIM_DB = -12.0
        private const val STEADY_DB = 1.5
        private const val FAINT_DB = PathWatch.NOTHING_DB - TRIM_DB + STEADY_DB

        /** The peak of a pure tone lies 3 dB above its average, and that of a click almost 30. */
        private const val MOST_PEAK_DB = 6.0

        /** The volume has to take away this much. Otherwise nobody can tell whether it is applied before the effect or after it. */
        const val CLEAR_DB = 4.0

        /** How loud the tone is at full volume, in dB relative to full scale. Hardly anyone hears that in a room. */
        const val TONE_DB = -60.0
        val LENGTH_MS = STEP_MS * Step.entries.size
    }
}
