package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.settings.Strength
import kotlin.math.exp
import kotlin.math.expm1
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.max

/** One frequency band of the compressor. */
data class Band(
    /** The band reaches from the one before it up to this frequency. */
    val upToHz: Double,
    val thresholdDb: Double,
    val ratio: Double,
    val kneeDb: Double,
    val attackMs: Double,
    val releaseMs: Double,
)

/**
 * How firmly sound is held down for one [Strength]. Every level is relative to the loudness of normal speech, or of the
 * voices in a programme where those are quieter ([UsualLoudness]).
 *
 * The values come from simulations of Android's sound effect with speech, noise, tones, sirens, explosions, screams and
 * loud advertisements, which GuardLoopTest repeats, and with recordings of everyday sounds. Speech has more than four fifths
 * of its power below 800 Hz. Crying babies, cats, birds, alarms and breaking glass have most of theirs above, where hearing
 * is also more sensitive. So everything from there on is held down much harder.
 */
data class SoundProfile(
    /**
     * Every strength has the same borders between its bands. Android fixes the number of bands when the effect is built, and
     * it forgets what it is holding down when a border moves.
     */
    val bands: List<Band>,
    val limiterDb: Double,
    /** Sound this far above speech is an event that the leveller turns down at once. */
    val jumpDb: Double,
    /** Where the leveller brings what the limiter has left of such an event. */
    val landDb: Double,
    /** How fast the leveller may lift quiet speech, in dB a second. */
    val liftPerSecond: Double,
) {
    companion object {
        const val LIMITER_RATIO = 20.0
        const val LIMITER_ATTACK_MS = 1.0

        /** Shorter releases distort bass. */
        const val LIMITER_RELEASE_MS = 150.0

        fun of(strength: Strength): SoundProfile = when (strength) {
            Strength.GENTLE -> SoundProfile(
                bands = listOf(
                    Band(250.0, 6.0, 2.0, 8.0, 20.0, 300.0),
                    Band(800.0, 5.0, 3.0, 8.0, 10.0, 300.0),
                    Band(2_000.0, 0.0, 12.0, 6.0, 6.0, 250.0),
                    Band(6_000.0, -4.0, 12.0, 6.0, 5.0, 200.0),
                    Band(20_000.0, -6.0, 12.0, 6.0, 5.0, 200.0),
                ),
                limiterDb = 6.0, jumpDb = 8.0, landDb = 3.0, liftPerSecond = 1.0,
            )
            Strength.STANDARD -> SoundProfile(
                bands = listOf(
                    Band(250.0, 3.0, 3.0, 6.0, 15.0, 300.0),
                    Band(800.0, 2.0, 4.0, 6.0, 8.0, 300.0),
                    Band(2_000.0, -3.0, 12.0, 6.0, 4.0, 200.0),
                    Band(6_000.0, -7.0, 12.0, 6.0, 2.0, 150.0),
                    Band(20_000.0, -9.0, 12.0, 6.0, 2.0, 150.0),
                ),
                limiterDb = 3.0, jumpDb = 6.0, landDb = 0.0, liftPerSecond = 1.0,
            )
            Strength.STRONG -> SoundProfile(
                bands = listOf(
                    Band(250.0, 0.0, 4.0, 6.0, 10.0, 300.0),
                    Band(800.0, -1.5, 5.0, 6.0, 5.0, 300.0),
                    Band(2_000.0, -6.0, 12.0, 6.0, 3.0, 200.0),
                    Band(6_000.0, -10.0, 12.0, 6.0, 1.0, 150.0),
                    Band(20_000.0, -12.0, 12.0, 6.0, 1.0, 150.0),
                ),
                limiterDb = 1.0, jumpDb = 5.0, landDb = -1.0, liftPerSecond = 0.5,
            )
        }
    }
}

/** Everything the TV's sound effect has to be told. Levels are absolute, in dB relative to full scale. */
data class EffectSetting(
    val bands: List<Band>,
    val limiterThresholdDb: Double,
    /** Gain ahead of the compressor. The leveller moves it. */
    val inputGainDb: Double,
    /** Gain behind the limiter, never above 0. Whatever it takes away is exactly how much quieter the result is. */
    val trimDb: Double,
) {
    /**
     * Estimates the level ahead of the effect from the level behind it, both as root mean square over all channels.
     *
     * The curve was fitted to simulations of the effect with speech and noise from 6 dB below to 18 dB above normal
     * speech. One curve fits all strengths because their thresholds keep the same distance to each other. The harder the
     * limiter works, the less the level behind it says, so the estimate ends 9 dB above the limiter.
     */
    fun levelAhead(levelBehind: Double): Double {
        val room = max(limiterThresholdDb - (levelBehind - trimDb) - 0.7, 0.2)
        return limiterThresholdDb - 0.75 - 3.5 * ln(expm1(room / 3.5)) - inputGainDb
    }

    /** The other way round: about what the limiter leaves of a level ahead of the effect. The trim comes after that. */
    fun levelBehindLimiter(levelAhead: Double): Double {
        val room = 3.5 * ln1p(exp((limiterThresholdDb - 0.75 - inputGainDb - levelAhead) / 3.5))
        return limiterThresholdDb - 0.7 - room
    }

    /** The same, but a steady tone of [toneDb] comes out as it is, except for the [trimDb]. The limits go up no further than that takes. */
    fun lettingThrough(toneDb: Double, trimDb: Double): EffectSetting {
        val lowestDb = toneDb + CLEAR_OF_LIMITS_DB
        return EffectSetting(
            bands = bands.map { it.copy(thresholdDb = max(it.thresholdDb, lowestDb)) },
            limiterThresholdDb = max(limiterThresholdDb, lowestDb),
            inputGainDb = 0.0,
            trimDb = trimDb,
        )
    }

    private companion object {
        /** The compressor and the limiter leave alone what stays this far below them. */
        const val CLEAR_OF_LIMITS_DB = 10.0
    }
}
