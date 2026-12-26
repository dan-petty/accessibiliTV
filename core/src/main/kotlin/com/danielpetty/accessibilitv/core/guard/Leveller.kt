package com.danielpetty.accessibilitv.core.guard

import kotlin.math.abs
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

    /** The same, but only for as long as this app is in use. */
    private var isSet = false

    /** Loud programmes no longer change what comes after them. */
    private val isKept get() = isByEar || isSet

    /** The gain that was right for something quiet when somebody has pressed the volume keys. After a loud scene, the quiet parts come back to that. */
    private var enough = NO_LIMIT

    /** How loud the last seconds were with the gain as it is, relative to what speech should have. */
    private var averageDb = 0.0
    private val isQuiet get() = averageDb < -TOLERANCE_DB

    /** How far the volume makes up for the gain because that could not be given back, see [volumeChosen]. */
    var missingDb = 0.0
        private set

    /**
     * How much louder the TV was in this app at the highest number that somebody has kept for a while, or below 0 when it is
     * louder now. And how long ago the last press of a key was.
     */
    private var latelyDb = 0.0
    private var latelyS = 0.0

    /** Somebody has turned down what plays now. So the gain does not come back before something quieter follows. */
    private var isTooLoud = false

    /** What it was like before somebody has pressed the volume keys. Several presses in a row count as one. */
    private var before: BeforeKeys? = null
    val isBeingSet get() = before != null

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
     * that came from. The volume still makes up for [madeUpDb] of it, see [missingDb]. It never starts out louder.
     */
    fun startOver(known: Double?, isByEar: Boolean, isNewOutput: Boolean, madeUpDb: Double = 0.0) {
        earned = (known ?: 0.0).coerceIn(LOWEST_GAIN_DB, 0.0)
        programme = min(programme, earned)
        if (isNewOutput) brought = programme
        this.isByEar = isByEar
        rest()
        missingDb = madeUpDb
        isSet = madeUpDb > 0
        clearTimers()
    }

    /**
     * Somebody has changed the volume by [byDb]. If something played, that was by ear. Returns by how much the gain goes up
     * because of that. Everything has to be turned down again by as much, but behind the limiter. Then the quiet part is as much
     * louder as they wanted, and what is loud stays as loud as it was. Whoever goes straight back down finds all as it was
     * before, so then the gain goes back down as well.
     *
     * No more than [mostDb] can be given back that way. Beyond that, the volume makes up for the gain, and what is loud gets
     * louder too. When somebody turns that down again, only that gets quieter, and the gain makes up for it from then on.
     *
     * But after a loud scene or a phone call, many people just go back to the number they know. Then it has to sound as it
     * always does there, and the gain comes back by itself as if nothing had happened.
     */
    fun volumeChosen(byDb: Double, isPlaying: Boolean, mostDb: Double): Double {
        // For its lowest steps, Android may know no level.
        if (!byDb.isFinite()) return 0.0
        // A number that they have only tried for a moment is not one that they know.
        val latelyDb = if (latelyS > SECOND_THOUGHTS_S) max(0.0, latelyDb) else latelyDb
        this.latelyDb = latelyDb - byDb
        latelyS = 0.0
        if (!isPlaying) {
            // Nobody hears any voices right now. But the next press may still belong to the same row.
            before?.let { it.byDb += byDb }
            return 0.0
        }
        if (missingDb > 0 && !isQuiet) {
            // The volume makes up for the gain, but this has not lacked any. So it is too loud, and that is what they mean.
            keysAreDone()
            turnedDownLoud(-byDb)
            return 0.0
        }
        val before = before ?: BeforeKeys(programme, earned, isByEar, isSet, missingDb, latelyDb).takeIf { isQuiet && programme < 0 } ?: return 0.0
        this.before = before
        before.byDb += byDb
        before.seconds = 0.0
        val chosenDb = if (abs(before.byDb - before.latelyDb) < TINY) 0.0 else before.byDb
        val programmeBefore = programme
        // Never more than what plays now lacks. The rest would have to be turned down again at once. And no key takes back more than
        // it says, because something loud would get louder by the difference.
        val lackingDb = programme - before.programme + max(-averageDb, min(byDb, 0.0))
        val wantedDb = max(0.0, minOf(chosenDb, -before.programme, lackingDb))
        val backDb = min(wantedDb, programme - before.programme + mostDb)
        programme = before.programme + backDb
        // What comes back by itself later is as loud as it would have been without the keys.
        earned = max(programme, before.earned - (wantedDb - backDb))
        missingDb = before.missingDb + wantedDb - backDb
        isByEar = before.isByEar || backDb > TINY
        isSet = before.isSet || abs(chosenDb) > TINY
        enough = programme
        return programme - programmeBefore
    }

    private fun turnedDownLoud(byDb: Double) {
        val learntDb = min(byDb, missingDb)
        if (learntDb <= 0) return
        missingDb -= learntDb
        earned = min(0.0, earned + learntDb)
        enough += learntDb
        isByEar = true
        isTooLoud = true
    }

    /** From now on, a press of a volume key has nothing to do with the ones before. */
    fun keysAreDone() {
        before = null
    }

    /** The guard has changed the volume, so the number from before means something else now. */
    fun volumeReturned() {
        latelyDb = 0.0
        keysAreDone()
    }

    /** One step while the protection is off. Nobody hears the gain then, so what they choose has nothing to do with it. */
    fun rest() {
        averageDb = 0.0
        isSet = false
        forgetKeys()
    }

    private fun forgetKeys() {
        enough = NO_LIMIT
        missingDb = 0.0
        latelyDb = 0.0
        keysAreDone()
    }

    /**
     * All sound on this output was [byDb] quieter than it seemed, or louder when that is below 0. So it needs that much less
     * turning down. What the output before has shown about the app stays, and so does its [known] gain.
     */
    fun correct(byDb: Double, known: Double?) {
        val needless = max(0.0, byDb)
        earned = max(min(earned, 0.0), min(earned + needless, known ?: 0.0))
        programme = max(min(programme, 0.0), minOf(programme + needless, brought, known ?: 0.0))
        forgetKeys()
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
        waitForKeys(seconds)
        val programmeBefore = programme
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
        // Whoever turns the TV down after something loud means that.
        if (eventDb < 0) keysAreDone()
        averageDb = loudness.lastThreeSeconds + programme - target
        if (isQuiet) isTooLoud = false
        if (!isCertain) return gainDb

        // The programme as a whole follows more slowly. While a loud event is being turned down there is no hurry, and once
        // it is over it no longer counts.
        val over = min(averageDb, loudness.lastSecond + programme - target) > TOLERANCE_DB
        overFor = if (over) overFor + seconds else 0.0
        // Half a second is enough to hear that the loud part is over. The words after it should not be lost.
        val distance = loudness.now + earned - target
        // Without knowing that someone speaks, only sound that ends up close to the target counts as dialogue.
        val isDialogue = speech || distance >= -DIALOGUE_DB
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
        // The first second of the next loud scene still counts as quiet, and may look like dialogue.
        if (quietFor >= LONG_QUIET_S && programme < 0) programme = min(if (isKept) quietBack else 0.0, programme + DRIFT_PER_SECOND * seconds)
        val lowest = if (isKept) min(earned, 0.0) else LOWEST_GAIN_DB
        if (loudness.lastThreeSeconds + earned > target + TOLERANCE_DB && !isAd) earned = maxOf(programme, lowest, earned - FORGET_PER_SECOND * seconds)
        earned = max(earned, programme)
        enough = max(enough, programme)
        programme = programme.coerceIn(LOWEST_GAIN_DB, liftDb)
        if (programme != programmeBefore) keysAreDone()
        return gainDb
    }

    /** One step without a reading. The programme keeps its gain. A loud event counts as over, because nobody hears it go on. */
    fun tickBlind(seconds: Double): Double {
        letEventGo(seconds)
        return gainDb
    }

    private fun waitForKeys(seconds: Double) {
        latelyS += seconds
        if (latelyS > GET_USED_S) latelyDb = 0.0
        val before = before ?: return
        before.seconds += seconds
        if (before.seconds > SECOND_THOUGHTS_S) keysAreDone()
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

    private class BeforeKeys(
        val programme: Double,
        val earned: Double,
        val isByEar: Boolean,
        val isSet: Boolean,
        val missingDb: Double,
        val latelyDb: Double,
    ) {
        /** By how much the volume has changed since then, and how long ago the last press was. */
        var byDb = 0.0
        var seconds = 0.0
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

        /** Whoever goes back within this time did not want it that way after all. */
        private const val SECOND_THOUGHTS_S = 10.0

        /** Most loud scenes and phone calls are over by then. Whoever has not turned the TV back up is used to it. */
        private const val GET_USED_S = 900.0
        private const val NO_LIMIT = Double.POSITIVE_INFINITY
        private const val TINY = 1e-6
    }
}
