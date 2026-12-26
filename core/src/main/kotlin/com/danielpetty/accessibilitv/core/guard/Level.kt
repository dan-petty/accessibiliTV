package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.guard.Leveller.Companion.LOWEST_GAIN_DB
import com.danielpetty.accessibilitv.core.guard.Leveller.Companion.SILENCE_BELOW_TARGET_DB
import com.danielpetty.accessibilitv.core.guard.Leveller.Companion.TINY
import kotlin.math.max
import kotlin.math.min

/**
 * The gain with one number of the volume, and all that it goes by. It turns loud programmes and advertisements down to the
 * loudness of normal speech.
 *
 * Turning down needs no reason. Turning up does, because a quiet scene and a quiet programme look the same to a meter:
 * the gain only rises while someone is speaking, or when it brings the sound back close to the loudness of speech at a
 * gain that this app has already earned. After a long quiet stretch it drifts back slowly, and never above 0.
 */
internal data class Level(
    /** Gain for the programme as a whole, ahead of the compressor. */
    var programme: Double = 0.0,

    /**
     * Extra, short-lived gain for a loud event, behind the limiter. Never above 0. The effect has held the event down by
     * then, so a few decibels are enough to bring the rest of it close to speech. Ahead of the compressor it would take as
     * many as the event is too loud, and the words after it would be lost until the gain is back.
     */
    var eventDb: Double = 0.0,

    /** The gain this app had when it last sounded normal. */
    var earned: Double = 0.0,

    /** The gain with which the output came into use. The app may have been another one then. */
    var brought: Double = 0.0,

    /** With the [earned] gain, whatever needs no turning down is as loud as somebody has set it by ear. */
    var isByEar: Boolean = false,

    /** They have done that on an output where only the volume can make up for the gain. So it says nothing about others. */
    var isOnlyHere: Boolean = false,

    /** The same, but only for as long as this app is in use. */
    var isSet: Boolean = false,

    /** The gain that was right for something quiet when somebody has pressed the volume keys. After a loud scene, the quiet parts come back to that. */
    var enough: Double = NO_LIMIT,

    /** How far the volume makes up for the gain because that could not be given back, see [Leveller.volumeChosen]. */
    var missingDb: Double = 0.0,

    /** What was said last about that with this number, see [Leveller.volumeMakesUpFor]. */
    var madeUp: MadeUp? = null,

    /** Somebody has turned down what plays now. So the gain does not come back before something quieter follows. */
    var isTooLoud: Boolean = false,

    /** How loud the last seconds were with the gain as it is, relative to what speech should have. */
    var averageDb: Double = 0.0,

    /** For how long it has been quiet. */
    var quietFor: Double = 0.0,

    /** The gain is what something needed that has played hours ago. */
    var isOld: Boolean = false,

    private var hotFor: Double = 0.0,
    private var calmFor: Double = 0.0,
    private var overFor: Double = 0.0,
    private var backFor: Double = 0.0,
    private var speechFor: Double = 0.0,
    private var maxGain: Double = 0.0,
) {
    val gainDb: Double get() = programme.coerceIn(LOWEST_GAIN_DB, maxGain)

    val isQuiet get() = averageDb < -TOLERANCE_DB

    /** Loud programmes no longer change what comes after them. */
    private val isKept get() = isByEar || isSet

    /** One step, see [Leveller.tick]. */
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
        isCertain: Boolean,
    ) {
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
            return
        }

        // While the gain waits, it must not stay as low as the last thing on another evening needed it.
        if (isOld && !isCertain) programme = earned
        isOld = false

        // A loud event is turned down fast and released soon. How fast the gain itself moves is up to the controller.
        val aboveDb = loudness.now + programme - target - speechDb
        val wanted = if (aboveDb > profile.jumpDb - 1) min(0.0, profile.landDb - leftDb) else 0.0
        hotFor = if (aboveDb > profile.jumpDb) hotFor + seconds else 0.0
        val certain = hotFor >= 0.2 - TINY || aboveDb > profile.jumpDb + UNMISTAKABLE_DB
        calmFor = if (wanted > eventDb) calmFor + seconds else 0.0
        if (wanted < eventDb && certain || calmFor >= CALM_S - TINY) eventDb = wanted
        averageDb = loudness.lastThreeSeconds + programme - target
        if (isQuiet) isTooLoud = false
        if (!isCertain) return

        // The programme as a whole follows more slowly. While a loud event is being turned down there is no hurry, and once
        // it is over it no longer counts.
        val over = min(averageDb, loudness.lastSecond + programme - target) > TOLERANCE_DB
        overFor = if (over) overFor + seconds else 0.0
        // Half a second is enough to hear that the loud part is over. The words after it should not be lost.
        val distance = loudness.now + earned - target
        // Without knowing that someone speaks, only sound that ends up close to the target counts as dialogue.
        val isDialogue = speech || distance + missingDb >= -DIALOGUE_DB
        // Whatever is quieter comes back as far as somebody has set it by ear. If they had to do that again after each loud
        // scene, the volume would climb.
        val quietBack = min(earned, enough)
        val back = if (isDialogue) earned else quietBack
        val highest = if (isKept && back < 0) back else liftDb
        // Lifting quiet speech has nothing to do with what was turned down before. But the volume may make up for that already.
        val lifted = if (liftDb > 0) max(highest, liftDb - missingDb) else highest
        if (overFor >= (if (eventDb < 0) 3 else 1) - TINY) {
            programme -= min(LEVEL_DOWN_PER_SECOND * seconds, max(0.0, averageDb))
            backFor = 0.0
            speechFor = 0.0
        } else if (programme < back && distance <= TOLERANCE_DB && eventDb == 0.0 && !isTooLoud) {
            speechFor = 0.0
            if (isDialogue || isKept) {
                backFor += seconds
                if (backFor >= 0.4 - TINY) programme = min(back, programme + BACK_PER_SECOND * seconds)
            }
        } else if (speech && averageDb + missingDb < -TOLERANCE_DB) {
            speechFor += seconds
            backFor = 0.0
            if (speechFor >= 5 - TINY) programme = min(lifted, programme + profile.liftPerSecond * seconds)
        } else {
            backFor = 0.0
            speechFor = 0.0
        }
        quietFor = if (isQuiet) quietFor + seconds else 0.0
        // The first second of the next loud scene still counts as quiet, and may look like dialogue. And so do normal voices that
        // are just coming back.
        if (quietFor >= LONG_QUIET_S && programme < 0) programme = max(programme, min(if (isKept) quietBack else 0.0, programme + DRIFT_PER_SECOND * seconds))
        val lowest = if (isKept) min(earned, 0.0) else LOWEST_GAIN_DB
        if (loudness.lastThreeSeconds + earned > target + TOLERANCE_DB && !isAd) earned = maxOf(programme, lowest, earned - FORGET_PER_SECOND * seconds)
        earned = max(earned, programme)
        enough = max(enough, programme)
        programme = programme.coerceIn(LOWEST_GAIN_DB, liftDb)
    }

    /** Somebody has set the app by ear. This [gain] was right with that, and the volume makes up for [db] of it. */
    fun setByEar(gain: Double?, db: Double) {
        enough += missingDb - db
        missingDb = db
        isSet = true
        earned = min(gain ?: earned, -db)
        programme = min(programme, earned)
    }

    /** Nobody hears a loud event go on, so it is over soon. */
    fun letEventGo(seconds: Double) {
        calmFor += seconds
        if (calmFor >= CALM_S - TINY) eventDb = 0.0
    }

    fun clearTimers() {
        hotFor = 0.0
        calmFor = 0.0
        overFor = 0.0
        backFor = 0.0
        speechFor = 0.0
        quietFor = 0.0
    }

    companion object {
        const val NO_LIMIT = Double.POSITIVE_INFINITY

        /** After this long without anything loud, something quiet is what somebody listens to. */
        const val LONG_QUIET_S = 30.0

        /** Listeners accept about this much deviation from the level they like. */
        private const val TOLERANCE_DB = 2.0

        private const val DIALOGUE_DB = 6.0

        /** This far above the trigger there is no need to wait and see. */
        private const val UNMISTAKABLE_DB = 2.0
        private const val CALM_S = 0.4
        private const val LEVEL_DOWN_PER_SECOND = 3.0
        private const val BACK_PER_SECOND = 12.0
        private const val FORGET_PER_SECOND = 1.0 / 20
        private const val DRIFT_PER_SECOND = 0.1
    }
}
