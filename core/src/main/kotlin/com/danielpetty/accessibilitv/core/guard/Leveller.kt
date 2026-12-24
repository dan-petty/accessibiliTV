package com.danielpetty.accessibilitv.core.guard

import kotlin.math.max
import kotlin.math.min

/**
 * The slow half of the guard. It turns loud programmes and advertisements down to the loudness of normal speech, so
 * that the compressor and limiter only have to deal with what is sudden.
 *
 * Turning down needs no reason. Turning up does, because a quiet scene and a quiet programme look the same to a meter:
 * the gain only rises while someone is speaking, or when it brings the sound back close to the loudness of speech at a
 * gain that this app has already earned. After a long quiet stretch it drifts back slowly, and never above 0.
 */
class Leveller {
    /** Gain for the programme as a whole. */
    private var programme = 0.0

    /** Extra, short-lived gain for a loud event. Never above 0. */
    private var event = 0.0

    /** The gain this app had when it last sounded normal. */
    var earned = 0.0
        private set

    private var ducking = false
    private var hotFor = 0.0
    private var calmFor = 0.0
    private var overFor = 0.0
    private var backFor = 0.0
    private var speechFor = 0.0
    private var quietFor = 0.0

    private var maxGain = 0.0
    val gainDb: Double get() = (programme + event).coerceIn(LOWEST_GAIN_DB, maxGain)

    /** Another app plays now. [known] is the gain that suited it last time, or null. It never starts out louder. */
    fun switchApp(known: Double?) {
        earned = (known ?: 0.0).coerceIn(LOWEST_GAIN_DB, 0.0)
        programme = min(programme, earned)
        clearTimers()
    }

    /**
     * One step. [target] is the loudness speech should have, in LUFS, and [liftDb] how far quiet speech may be raised.
     * [speech] says that someone has spoken in the last few seconds. During an advertisement ([isAd]) the earned gain is
     * kept, so that the programme comes back at the right level.
     */
    fun tick(seconds: Double, target: Double, loudness: Loudness, profile: SoundProfile, liftDb: Double, speech: Boolean, isAd: Boolean): Double {
        maxGain = liftDb
        programme = min(programme, liftDb)
        earned = min(earned, liftDb)
        if (loudness.now <= target - SILENCE_BELOW_TARGET_DB) {
            // Silence says nothing about the programme, but the loud event is over.
            ducking = false
            calmFor += seconds
            if (calmFor >= CALM_S - TINY) event = min(0.0, event + RELEASE_PER_SECOND * seconds)
            hotFor = 0.0
            overFor = 0.0
            backFor = 0.0
            // The pause between two sentences does not count as an end of speech.
            if (!speech) speechFor = 0.0
            return gainDb
        }

        // A loud event is turned down fast and released soon.
        val level = loudness.now + programme
        val wanted = if (level > target + profile.jumpDb - 1) min(0.0, target + profile.landDb - level) else 0.0
        hotFor = if (level + event > target + profile.jumpDb) hotFor + seconds else 0.0
        val unmistakable = level + event > target + profile.jumpDb + UNMISTAKABLE_DB
        if (unmistakable || hotFor >= 0.2 - TINY) ducking = true
        if (wanted >= event - TINY) ducking = false
        if (ducking) {
            event = max(wanted, event - (if (unmistakable) DUCK_AT_ONCE_PER_SECOND else DUCK_PER_SECOND) * seconds)
            calmFor = 0.0
        } else if (wanted > event + TINY) {
            calmFor += seconds
            // What stays loud between its peaks is let go only as far as it fits. Otherwise the sound would pump.
            val fits = max(event, target + TOLERANCE_DB - loudness.lastSecond - programme)
            if (calmFor >= CALM_S - TINY) event = min(min(wanted, fits), event + RELEASE_PER_SECOND * seconds)
        } else {
            calmFor = 0.0
        }

        // The programme as a whole follows more slowly. While a loud event is being turned down there is no hurry, and once
        // it is over it no longer counts.
        val average = loudness.lastThreeSeconds + programme
        val over = min(average, loudness.lastSecond + programme) > target + TOLERANCE_DB
        overFor = if (over) overFor + seconds else 0.0
        val distance = loudness.lastSecond + earned - target
        if (overFor >= (if (event < -EVENT_AT_WORK_DB) 2 else 1) - TINY) {
            val step = min(LEVEL_DOWN_PER_SECOND * seconds, max(0.0, average - target))
            programme -= step
            event = min(0.0, event + step)
            backFor = 0.0
            speechFor = 0.0
        } else if (programme < earned && distance <= TOLERANCE_DB && event > -0.1) {
            speechFor = 0.0
            // Without knowing that someone speaks, only sound that ends up close to the target counts as dialogue.
            if (speech || distance >= -DIALOGUE_DB) {
                backFor += seconds
                if (backFor >= 0.4 - TINY) programme = min(earned, programme + BACK_PER_SECOND * seconds)
            }
        } else if (speech && average < target - TOLERANCE_DB) {
            speechFor += seconds
            backFor = 0.0
            if (speechFor >= 5 - TINY) programme = min(min(liftDb, target - loudness.lastThreeSeconds), programme + profile.liftPerSecond * seconds)
        } else {
            backFor = 0.0
            speechFor = 0.0
        }
        quietFor = if (average < target - TOLERANCE_DB) quietFor + seconds else 0.0
        if (quietFor >= LONG_QUIET_S && programme < 0) programme = min(0.0, programme + DRIFT_PER_SECOND * seconds)
        if (loudness.lastThreeSeconds + earned > target + TOLERANCE_DB && !isAd) earned = max(programme, earned - FORGET_PER_SECOND * seconds)
        earned = max(earned, programme)
        programme = programme.coerceIn(LOWEST_GAIN_DB, liftDb)
        return gainDb
    }

    private fun clearTimers() {
        hotFor = 0.0
        calmFor = 0.0
        overFor = 0.0
        backFor = 0.0
        speechFor = 0.0
        quietFor = 0.0
    }

    companion object {
        const val LOWEST_GAIN_DB = -24.0

        /** Anything quieter than this counts as silence and leaves the gain alone. */
        const val SILENCE_BELOW_TARGET_DB = 28.0

        /** Listeners accept about this much deviation from the level they like. */
        private const val TOLERANCE_DB = 2.0

        private const val DIALOGUE_DB = 6.0
        private const val EVENT_AT_WORK_DB = 3.0

        /** This far above the trigger there is no need to wait and see. */
        private const val UNMISTAKABLE_DB = 2.0
        private const val DUCK_PER_SECOND = 40.0
        private const val DUCK_AT_ONCE_PER_SECOND = 200.0
        private const val CALM_S = 0.4
        private const val RELEASE_PER_SECOND = 12.0
        private const val LEVEL_DOWN_PER_SECOND = 3.0
        private const val BACK_PER_SECOND = 8.0
        private const val FORGET_PER_SECOND = 1.0 / 20
        private const val LONG_QUIET_S = 30.0
        private const val DRIFT_PER_SECOND = 0.1
        private const val TINY = 1e-6
    }
}
