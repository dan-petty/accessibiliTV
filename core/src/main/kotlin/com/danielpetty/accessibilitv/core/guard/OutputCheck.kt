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
 * for a moment, and the meter shows whether it hears that. How loud the tone arrives tells where the volume is applied.
 *
 * Some TVs change the level of everything themselves, which can look the same. So at the end the volume goes down a little
 * as well, except where that would do harm: some soundbars take every change of it for a key press.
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
    /** How much further down the volume goes at the end. Null when it stays as it is. */
    private val dropDb: Double? = null,
) {
    enum class Step(val trimDb: Double) { PLAIN(0.0), TRIMMED(TRIM_DB), PLAIN_AGAIN(0.0), VOLUME_LOWERED(0.0) }

    data class Shown(
        /** Null when the tone cannot tell. Close to full volume it is equally loud in both cases. */
        val volumePlace: VolumePlace?,
        /** Whether the meter hears what the effect does. */
        val meterAfterEffect: Boolean,
    )

    private val readings = Step.entries.associateWith { mutableListOf<Double?>() }

    /** What the check does now, or null when it is over. */
    fun step(elapsedMs: Long): Step? = Step.entries.getOrNull((elapsedMs / STEP_MS).toInt()).takeIf { it != Step.VOLUME_LOWERED || canTellMore() }

    /** Whether a lower volume can still show something. Not when the readings make no sense so far, or when the limits hide the tone. */
    private fun canTellMore() = dropDb != null && meterAfterEffect().let { it == false || it == true && isLetThrough }

    /**
     * Adds what the meter shows. The start of each step is left out, because sound takes a moment to get through and the
     * meter averages over half a second.
     */
    fun add(elapsedMs: Long, rmsDb: Double, peakDb: Double) {
        if (elapsedMs % STEP_MS < SETTLE_MS) return
        // The meter knows the average of far fainter sound than its peak.
        val isTone = peakDb == PathWatch.ZERO_DB || peakDb - rmsDb <= MOST_PEAK_DB
        step(elapsedMs)?.let { readings.getValue(it) += rmsDb.takeIf { isTone } }
    }

    /** What the readings say so far, or null when they do not fit together. */
    fun result(): Shown? {
        val after = meterAfterEffect() ?: return null
        val volumePlace = when {
            after && !isLetThrough -> null
            dropDb != null && readings.getValue(Step.VOLUME_LOWERED).isNotEmpty() -> placeByDrop(dropDb) ?: return null
            anywayDb - volumeDb < CLEAR_DB -> null
            else -> placeByLevel() ?: return null
        }
        return Shown(volumePlace, after)
    }

    private fun meterAfterEffect(): Boolean? {
        val isSteady = quieterBy(Step.PLAIN, Step.PLAIN_AGAIN, 0.0) == true
        return if (isSteady) quieterBy(Step.PLAIN, Step.TRIMMED, -TRIM_DB) else null
    }

    private fun placeByDrop(dropDb: Double) = when (quieterBy(Step.PLAIN_AGAIN, Step.VOLUME_LOWERED, dropDb)) {
        true -> VolumePlace.BEFORE_EFFECT
        false -> VolumePlace.AFTER_EFFECT
        null -> null
    }

    private fun placeByLevel(): VolumePlace? {
        val quieterDb = minOf(level(Step.PLAIN) ?: return null, level(Step.PLAIN_AGAIN) ?: return null) - toneDb
        // Something else in the TV may change the tone a little. That does not matter while only one of both is near.
        val nearDb = max(STEADY_DB, (anywayDb - volumeDb) / 4)
        return when (quieterDb) {
            in volumeDb - nearDb..volumeDb + nearDb -> VolumePlace.BEFORE_EFFECT
            in anywayDb - nearDb..nearDb -> VolumePlace.AFTER_EFFECT
            else -> null
        }
    }

    /** Whether the tone was quieter in [second] than in [first] by this much. Null when it was neither that nor as loud as before. */
    private fun quieterBy(first: Step, second: Step, expectedDb: Double): Boolean? {
        val byDb = (level(first) ?: return null) - (level(second) ?: return null)
        return when {
            abs(byDb - expectedDb) <= STEADY_DB -> true
            abs(byDb) <= STEADY_DB -> false
            else -> null
        }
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

        /** The quietest tone, in dB relative to full scale. It is far below any speech. */
        const val TONE_DB = -60.0

        /** What the meter needs to hear, with something to spare for the moments when effect or volume turn the tone down. */
        private const val HEARD_DB = -78.0
        private const val LOUDER_DB = 20.0
        private const val LOUDEST_TONE_DB = -12.0

        /**
         * How loud the tone has to start out when Android may turn it down by [volumeDb] before it reaches the meter. Some TVs
         * take away even more on the way. Then the next one has to be [louder].
         */
        fun toneFor(volumeDb: Double, louder: Boolean = false): Double {
            val moreDb = if (louder) LOUDER_DB else 0.0
            return (HEARD_DB + moreDb - volumeDb).coerceIn(TONE_DB + moreDb, LOUDEST_TONE_DB)
        }
    }
}
