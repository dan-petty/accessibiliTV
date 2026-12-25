package com.danielpetty.accessibilitv.core.guard

import kotlinx.serialization.Serializable
import kotlin.math.abs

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
 *
 * The menus of the TV click, and such a click is louder than the tone. But its peak lies far above its average, and that
 * of a steady tone does not. The rest only counts when there is enough of it, when it is steady, and when it has dropped
 * by just as much as it should, or not at all.
 */
class OutputCheck(
    private val volumeAccepted: Boolean,
    /** How far the lower volume turns the tone down when it comes before the effect. */
    private val volumeDropDb: Double,
    /** The same when it comes after the effect, but Android helps the headphones at such a low step. See [Volume.dbAnyway]. */
    private val dropAnywayDb: Double = 0.0,
    /** When both would drop alike, the tone tells by its level: below this the volume comes before the effect. */
    private val middleDb: Double = 0.0,
) {
    enum class Step(val trimDb: Double, val volumeLowered: Boolean) {
        PLAIN(0.0, false),
        TRIMMED(TRIM_DB, false),
        PLAIN_AGAIN(0.0, false),
        VOLUME_LOWERED(0.0, true),
    }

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

    /**
     * All that is known without clear readings. The volume is taken to be ahead of the effect, which errs on the side of
     * lower limits.
     */
    val guess = OutputTraits(volumePlace = if (volumeAccepted) VolumePlace.BEFORE_EFFECT else VolumePlace.ELSEWHERE)

    /** Whether the meter hears what the effect does, or null when that is not clear. */
    val meterAfterEffect: Boolean?
        get() {
            val dropDb = (level(Step.PLAIN) ?: return null) - (level(Step.TRIMMED) ?: return null)
            return if (isAbout(dropDb, -TRIM_DB)) true else false.takeIf { isAbout(dropDb, 0.0) }
        }

    /** What the readings say, or null when they do not fit together. */
    fun result(): OutputTraits? {
        val (plain, _, again, lowered) = Step.entries.map { level(it) ?: return null }
        if (abs(plain - again) > STEADY_DB) return null
        val dropDb = again - lowered
        val isBefore = isAbout(dropDb, volumeDropDb)
        val isAfter = isAbout(dropDb, dropAnywayDb) || isAbout(dropDb, 0.0)
        val place = when {
            !volumeAccepted -> VolumePlace.ELSEWHERE
            isBefore && isAfter -> if (plain < middleDb) VolumePlace.BEFORE_EFFECT else VolumePlace.AFTER_EFFECT
            isBefore -> VolumePlace.BEFORE_EFFECT
            isAfter -> VolumePlace.AFTER_EFFECT
            else -> return null
        }
        return OutputTraits(place, meterAfterEffect ?: return null, heard = true)
    }

    /** Other sound can only add to the tone, so the lowest reading is the best one. */
    private fun level(step: Step): Double? {
        val all = readings.getValue(step)
        val clean = all.filterNotNull()
        if (clean.isEmpty() || clean.size * 2 < all.size) return null
        return clean.min().takeIf { it > PathWatch.NOTHING_DB && clean.max() - it <= STEADY_DB }
    }

    private fun isAbout(byDb: Double, expectedDb: Double) = abs(byDb - expectedDb) <= STEADY_DB

    companion object {
        const val STEP_MS = 1_500L
        private const val SETTLE_MS = 1_000L
        private const val TRIM_DB = -12.0
        private const val STEADY_DB = 1.5

        /** The peak of a pure tone lies 3 dB above its average, and that of a click almost 30. */
        private const val MOST_PEAK_DB = 6.0

        /** The volume has to drop by at least this much, so that it can be told apart from no drop at all. */
        const val CLEAR_DROP_DB = 4.0

        /** How loud the tone is at full volume, in dB relative to full scale. Hardly anyone hears that in a room. */
        const val TONE_DB = -60.0
        val LENGTH_MS = STEP_MS * Step.entries.size
    }
}
