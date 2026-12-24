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
 * How firmly sound is held down for one [Strength]. Every level is relative to the loudness of normal speech.
 *
 * The values come from simulations of Android's sound effect with speech, noise, tones, sirens, explosions, screams and
 * loud advertisements. GuardLoopTest repeats them. Frequencies from 2 to 6 kHz, where hearing is most sensitive and screams
 * and alarms sit, are held down harder than the rest.
 */
data class SoundProfile(
    val bands: List<Band>,
    val limiterDb: Double,
    /** Sound this far above speech is an event that the leveller turns down at once. */
    val jumpDb: Double,
    /** Where the leveller brings such an event. */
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
                    Band(2_000.0, 5.0, 3.0, 8.0, 10.0, 300.0),
                    Band(6_000.0, -2.0, 3.0, 6.0, 5.0, 200.0),
                    Band(20_000.0, -4.0, 3.0, 6.0, 5.0, 200.0),
                ),
                limiterDb = 6.0, jumpDb = 8.0, landDb = 5.0, liftPerSecond = 1.0,
            )
            Strength.STANDARD -> SoundProfile(
                bands = listOf(
                    Band(250.0, 3.0, 3.0, 6.0, 15.0, 300.0),
                    Band(2_000.0, 2.0, 4.0, 6.0, 8.0, 300.0),
                    Band(6_000.0, -6.0, 5.0, 6.0, 2.0, 150.0),
                    Band(20_000.0, -8.0, 5.0, 6.0, 2.0, 150.0),
                ),
                limiterDb = 3.0, jumpDb = 6.0, landDb = 2.0, liftPerSecond = 1.0,
            )
            Strength.STRONG -> SoundProfile(
                bands = listOf(
                    Band(250.0, 0.0, 4.0, 6.0, 10.0, 300.0),
                    Band(2_000.0, -1.0, 5.0, 6.0, 5.0, 300.0),
                    Band(6_000.0, -9.0, 8.0, 6.0, 1.0, 150.0),
                    Band(20_000.0, -11.0, 8.0, 6.0, 1.0, 150.0),
                ),
                limiterDb = 1.0, jumpDb = 5.0, landDb = 1.0, liftPerSecond = 0.5,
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

    /** The other way round: about what is left behind the effect of a level ahead of it. */
    fun levelBehind(levelAhead: Double): Double {
        val room = 3.5 * ln1p(exp((limiterThresholdDb - 0.75 - inputGainDb - levelAhead) / 3.5))
        return limiterThresholdDb - 0.7 - room + trimDb
    }
}
