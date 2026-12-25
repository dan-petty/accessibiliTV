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
 *
 * Somebody who turns the TV up because the gain is still low from something loud wants the gain back, and nothing else. So
 * they get it, and the volume has to make up for that, see [volumeChosen]. From then on, loud programmes no longer change what
 * comes after them in this app, and nothing there gets louder by itself.
 */
class Leveller {
    /** Gain for the programme as a whole, ahead of the compressor. */
    private var programme = 0.0

    /**
     * Extra, short-lived gain for a loud event, behind the limiter. Never above 0. The effect has held the event down by
     * then, so a few decibels are enough to bring the rest of it close to speech. Ahead of the compressor it would take as
     * many as the event is too loud, and the words after it would be lost until the gain is back.
     */
    var eventDb = 0.0
        private set

    /** The gain this app had when it last sounded normal. */
    var earned = 0.0
        private set

    /** The gain with which the output came into use. The app may have been another one then. */
    private var brought = 0.0

    /** With the [earned] gain, whatever needs no turning down is as loud as somebody has set it by ear. */
    var isByEar = false
        private set

    /** With the gain as it is, what plays is quieter than speech should be. */
    private var isQuiet = false

    private var hotFor = 0.0
    private var calmFor = 0.0
    private var overFor = 0.0
    private var backFor = 0.0
    private var speechFor = 0.0
    private var quietFor = 0.0

    private var maxGain = 0.0
    val gainDb: Double get() = programme.coerceIn(LOWEST_GAIN_DB, maxGain)

    /**
     * Another app or output is in use now. [known] is the gain that suited the app last time, or null, and [isByEar] says where
     * that came from. It never starts out louder.
     */
    fun startOver(known: Double?, isByEar: Boolean, isNewOutput: Boolean) {
        earned = (known ?: 0.0).coerceIn(LOWEST_GAIN_DB, 0.0)
        programme = min(programme, earned)
        if (isNewOutput) brought = programme
        this.isByEar = isByEar
        isQuiet = false
        clearTimers()
    }

    /**
     * Somebody has changed the volume by [byDb] while something played, and that was by ear. Returns by how much the gain goes up
     * because of that. Everything has to be turned down again by as much, but behind the limiter. Then the quiet part is as much
     * louder as they wanted, and what is loud stays as loud as it was.
     */
    fun volumeChosen(byDb: Double): Double {
        // For its lowest steps, Android may know no level.
        if (!byDb.isFinite() || !isQuiet || programme >= 0) return 0.0
        isByEar = true
        val backDb = byDb.coerceIn(0.0, -programme)
        programme += backDb
        earned = max(earned, programme)
        return backDb
    }

    /** One step while the protection is off. Nobody hears the gain then, so what they choose has nothing to do with it. */
    fun rest() {
        isQuiet = false
    }

    /**
     * All sound on this output was [byDb] quieter than it seemed, or louder when that is below 0. So it needs that much less
     * turning down. What the output before has shown about the app stays, and so does its [known] gain.
     */
    fun correct(byDb: Double, known: Double?) {
        val needless = max(0.0, byDb)
        earned = max(min(earned, 0.0), min(earned + needless, known ?: 0.0))
        programme = max(min(programme, 0.0), minOf(programme + needless, brought, known ?: 0.0))
        clearTimers()
    }

    /**
     * One step. [target] is the loudness speech should have, in LUFS, and [liftDb] how far quiet speech may be raised.
     * Speech in this programme comes out [speechDb] above [target], which is never more than 0, and a loud event stands out
     * from there. [leftDb] is about what compressor and limiter leave of the last half second, relative to the same. [speech]
     * says that someone has spoken in the last few seconds. During an advertisement ([isAd]) the earned gain is kept, so that
     * the programme comes back at the right level.
     *
     * If it is not certain how loud all this is ([isCertain]), the gain stays as it is. It could be far too low then, and come
     * back all at once when somebody has just turned the TV up to make up for it. The limits do well enough without it.
     */
    fun tick(
        seconds: Double,
        target: Double,
        speechDb: Double,
        loudness: Loudness,
        leftDb: Double,
        profile: SoundProfile,
        liftDb: Double,
        speech: Boolean,
        isAd: Boolean,
        isCertain: Boolean = true,
    ): Double {
        maxGain = liftDb
        programme = min(programme, liftDb)
        earned = min(earned, liftDb)
        if (loudness.now <= target - SILENCE_BELOW_TARGET_DB) {
            // Silence says nothing about the programme, but the loud event is over.
            letEventGo(seconds)
            hotFor = 0.0
            overFor = 0.0
            backFor = 0.0
            // The pause between two sentences does not count as an end of speech.
            if (!speech) speechFor = 0.0
            return gainDb
        }

        // A loud event is turned down fast and released soon. How fast the gain itself moves is up to the controller.
        val aboveDb = loudness.now + programme - target - speechDb
        val wanted = if (aboveDb > profile.jumpDb - 1) min(0.0, profile.landDb - leftDb) else 0.0
        hotFor = if (aboveDb > profile.jumpDb) hotFor + seconds else 0.0
        val certain = hotFor >= 0.2 - TINY || aboveDb > profile.jumpDb + UNMISTAKABLE_DB
        calmFor = if (wanted > eventDb) calmFor + seconds else 0.0
        if (wanted < eventDb && certain || calmFor >= CALM_S - TINY) eventDb = wanted
        val average = loudness.lastThreeSeconds + programme
        isQuiet = average < target - TOLERANCE_DB
        if (!isCertain) return gainDb

        // The programme as a whole follows more slowly. While a loud event is being turned down there is no hurry, and once
        // it is over it no longer counts.
        val over = min(average, loudness.lastSecond + programme) > target + TOLERANCE_DB
        overFor = if (over) overFor + seconds else 0.0
        // Half a second is enough to hear that the loud part is over. The words after it should not be lost.
        val distance = loudness.now + earned - target
        // Lifting quiet speech has nothing to do with what was turned down before.
        val highest = if (isByEar && earned < 0) earned else liftDb
        if (overFor >= (if (eventDb < 0) 3 else 1) - TINY) {
            programme -= min(LEVEL_DOWN_PER_SECOND * seconds, max(0.0, average - target))
            backFor = 0.0
            speechFor = 0.0
        } else if (programme < earned && distance <= TOLERANCE_DB && eventDb == 0.0) {
            speechFor = 0.0
            // Without knowing that someone speaks, only sound that ends up close to the target counts as dialogue.
            if (speech || distance >= -DIALOGUE_DB) {
                backFor += seconds
                if (backFor >= 0.4 - TINY) programme = min(earned, programme + BACK_PER_SECOND * seconds)
            }
        } else if (speech && isQuiet) {
            speechFor += seconds
            backFor = 0.0
            if (speechFor >= 5 - TINY) programme = minOf(highest, target - loudness.lastThreeSeconds, programme + profile.liftPerSecond * seconds)
        } else {
            backFor = 0.0
            speechFor = 0.0
        }
        quietFor = if (isQuiet) quietFor + seconds else 0.0
        if (quietFor >= LONG_QUIET_S && programme < 0) programme = minOf(0.0, highest, programme + DRIFT_PER_SECOND * seconds)
        val lowest = if (isByEar) min(earned, 0.0) else LOWEST_GAIN_DB
        if (loudness.lastThreeSeconds + earned > target + TOLERANCE_DB && !isAd) earned = maxOf(programme, lowest, earned - FORGET_PER_SECOND * seconds)
        earned = max(earned, programme)
        programme = programme.coerceIn(LOWEST_GAIN_DB, liftDb)
        return gainDb
    }

    /** One step without a reading. The programme keeps its gain. A loud event counts as over, because nobody hears it go on. */
    fun tickBlind(seconds: Double): Double {
        letEventGo(seconds)
        return gainDb
    }

    private fun letEventGo(seconds: Double) {
        calmFor += seconds
        if (calmFor >= CALM_S - TINY) eventDb = 0.0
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

        /** This far above the trigger there is no need to wait and see. */
        private const val UNMISTAKABLE_DB = 2.0
        private const val CALM_S = 0.4
        private const val LEVEL_DOWN_PER_SECOND = 3.0
        private const val BACK_PER_SECOND = 12.0
        private const val FORGET_PER_SECOND = 1.0 / 20
        private const val LONG_QUIET_S = 30.0
        private const val DRIFT_PER_SECOND = 0.1
        private const val TINY = 1e-6
    }
}
