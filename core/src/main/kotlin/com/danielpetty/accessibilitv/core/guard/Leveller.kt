package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.guard.Level.Companion.LONG_QUIET_S
import com.danielpetty.accessibilitv.core.guard.Level.Companion.NO_LIMIT
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The slow half of the guard. It turns loud programmes and advertisements down to the loudness of normal speech, so
 * that the compressor and limiter only have to deal with what is sudden. How it does that is in [Level]. Here is what the
 * volume keys have to do with it.
 *
 * Somebody who turns the TV up because the gain is still low from something loud wants the gain back, and nothing else. So
 * they get it, and the volume has to make up for that, see [volumeChosen]. From then on, loud programmes no longer change what
 * comes after them in this app, and nothing there gets louder by itself.
 */
class Leveller {
    /** The gain with the number that the volume has now. */
    private var level = Level()

    /** The numbers that somebody has kept the volume at for a while in this app, and what it would be like there by now. */
    private val knownNumbers = mutableListOf<VolumeNumber>()

    /** For how long they have heard the volume where it is. It was there already when this app came into use. */
    private var keptS = SINCE_EVER

    /** How far it has moved in the last row of presses, up or down. */
    private var rowDb = 0.0

    /** What it was like before somebody has pressed the volume keys. Several presses in a row count as one. */
    private var before: VolumeNumber? = null
    val isBeingSet get() = before != null

    /** How much of the gain the keys have brought back so far. Only the difference between two numbers means anything. */
    private var broughtBackDb = 0.0

    val gainDb get() = level.gainDb

    /** See [Level.eventDb]. */
    val eventDb get() = level.eventDb

    /** See [Level.earned]. */
    val earned get() = level.earned

    /** See [Level.isByEar]. */
    val isByEar get() = level.isByEar

    /** See [Level.missingDb]. */
    val missingDb get() = level.missingDb

    /**
     * Another app or output is in use now. [known] is the gain that suited the app last time, or null, and [isByEar] says where
     * that came from. The volume makes up for [madeUpDb], see [volumeMakesUpFor]. It never starts out louder.
     */
    fun startOver(known: Double?, isByEar: Boolean, isNewOutput: Boolean, madeUpDb: Double = 0.0) {
        level.earned = (known ?: 0.0).coerceIn(LOWEST_GAIN_DB, 0.0)
        level.isByEar = isByEar
        rest()
        volumeMakesUpFor(madeUpDb)
        level.programme = min(level.programme, level.earned)
        if (isNewOutput) level.brought = level.programme
        level.clearTimers()
    }

    /**
     * With the number that the volume has now, it makes up for [db] of the gain, see [missingDb]. So the gain has to be at least
     * that low, whatever it was at another number or on another output.
     */
    fun volumeMakesUpFor(db: Double) {
        if (db == level.missingDb) return
        level.missingDb = db
        if (db <= 0) return
        level.isSet = true
        level.earned = min(level.earned, -db)
        level.programme = min(level.programme, level.earned)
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
     * But after a loud scene or a phone call, many people just go back to the number they know. Then everything has to sound as
     * if they had stayed there.
     */
    fun volumeChosen(byDb: Double, isPlaying: Boolean, mostDb: Double): Double {
        // For its lowest steps, Android may know no level.
        if (!byDb.isFinite()) return 0.0
        numberMoved(byDb)
        if (isPlaying) {
            // The volume makes up for the gain, but what plays now has not lacked any. So it is too loud, and that is what they mean.
            if (missingDb > 0 && !level.isQuiet) turnedDownLoud(-byDb)
            // Otherwise nobody hears any voices right now.
            if (before == null && level.isQuiet && level.programme < 0) before = numberNow().also { it.byDb = byDb }
            before?.seconds = 0.0
        }
        val broughtBackBefore = broughtBackDb
        // Whoever comes down from a higher number has just found that too loud.
        val known = knownNumbers.find { it.isHere }?.takeIf { rowDb > -TINY }
        if (known != null) {
            level = known.level.copy()
            broughtBackDb = known.broughtBackDb
        } else if (isPlaying) {
            before?.let { chosenByEar(byDb, it, mostDb) }
        }
        return broughtBackDb - broughtBackBefore
    }

    private fun numberNow() = VolumeNumber(level.copy(), broughtBackDb)

    private fun numberMoved(byDb: Double) {
        // A number that they have only tried for a moment is not one that they know.
        if (keptS > SECOND_THOUGHTS_S) {
            knownNumbers.removeAll { it.isHere }
            knownNumbers += numberNow()
            rowDb = 0.0
        }
        keptS = 0.0
        rowDb += byDb
        for (number in knownNumbers) number.byDb += byDb
        before?.let { it.byDb += byDb }
    }

    private fun chosenByEar(byDb: Double, before: VolumeNumber, mostDb: Double) {
        val broughtDb = level.programme - before.level.programme
        // Never more than what plays now lacks. The rest would have to be turned down again at once.
        val lackingDb = broughtDb - level.averageDb
        // And no key takes back more than it says, because something loud would get louder by the difference.
        val leastDb = max(0.0, broughtDb + min(byDb, 0.0))
        val wantedDb = max(leastDb, minOf(before.byDb, -before.level.programme, lackingDb))
        val backDb = min(wantedDb, broughtDb + mostDb)
        level.programme = before.level.programme + backDb
        broughtBackDb += backDb - broughtDb
        // What comes back by itself later is as loud as it would have been without the keys.
        level.earned = max(level.programme, before.level.earned - (wantedDb - backDb))
        // Never for more than what the gain still lacks, however often they turn something loud down and the voices after it back up.
        level.missingDb = min(before.level.missingDb + wantedDb - backDb, -level.programme)
        level.isByEar = before.level.isByEar || backDb > TINY
        // Whoever turns down something quiet means what was loud before. But when it has been coming back for a while, they say
        // that this is enough.
        val isChosen = before.byDb > TINY || before.byDb < -TINY && level.quietFor >= LONG_QUIET_S
        level.isSet = before.level.isSet || isChosen
        level.enough = level.programme
    }

    private fun turnedDownLoud(byDb: Double) {
        keysAreDone()
        val learntDb = min(byDb, missingDb)
        if (learntDb <= 0) return
        // This is no way back to a number, whatever they have done just before.
        rowDb = min(rowDb, -byDb)
        // There, the voices were too quiet. From now on they are not.
        knownNumbers.removeAll { it.level.missingDb < missingDb }
        level.missingDb -= learntDb
        level.earned += learntDb
        level.enough += learntDb
        level.isByEar = true
        level.isTooLoud = true
    }

    /** From now on, a press of a volume key has nothing to do with the ones before. */
    fun keysAreDone() {
        before = null
    }

    /** The guard has changed the volume, so the numbers from before mean something else now. */
    fun volumeReturned() {
        knownNumbers.clear()
        keptS = SINCE_EVER
        keysAreDone()
    }

    /** One step while the protection is off. Nobody hears the gain then, so what they choose has nothing to do with it. */
    fun rest() {
        level.averageDb = 0.0
        level.isSet = false
        forgetKeys()
    }

    private fun forgetKeys() {
        level.enough = NO_LIMIT
        level.missingDb = 0.0
        volumeReturned()
    }

    /**
     * All sound on this output was [byDb] quieter than it seemed, or louder when that is below 0. So it needs that much less
     * turning down. What the output before has shown about the app stays, and so does its [known] gain.
     */
    fun correct(byDb: Double, known: Double?) {
        val needless = max(0.0, byDb)
        level.earned = max(min(level.earned, 0.0), min(level.earned + needless, known ?: 0.0))
        level.programme = max(min(level.programme, 0.0), minOf(level.programme + needless, level.brought, known ?: 0.0))
        forgetKeys()
        level.clearTimers()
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
        val programmeBefore = level.programme
        atEachNumber { it.tick(seconds, target, speechDb, loudness, leftDb, profile, liftDb, speech, isAd, isCertain) }
        // In silence, nobody hears how loud the TV is.
        if (loudness.now <= target - SILENCE_BELOW_TARGET_DB) return gainDb
        waitForKeys(seconds)
        // Whoever turns the TV down after something loud means that.
        if (eventDb < 0 || level.programme != programmeBefore) keysAreDone()
        return gainDb
    }

    /** One step without a reading. The programme keeps its gain. A loud event counts as over, because nobody hears it go on. */
    fun tickBlind(seconds: Double): Double {
        atEachNumber { it.letEventGo(seconds) }
        return gainDb
    }

    /** With the numbers they know, everything goes on as if they had stayed there. */
    private inline fun atEachNumber(step: (Level) -> Unit) {
        step(level)
        for (number in knownNumbers) step(number.level)
    }

    private fun waitForKeys(seconds: Double) {
        keptS += seconds
        for (number in knownNumbers) number.seconds += seconds
        knownNumbers.removeAll { it.seconds > GET_USED_S }
        val before = before ?: return
        before.seconds += seconds
        if (before.seconds > SECOND_THOUGHTS_S) keysAreDone()
    }

    /** What it is like with one number of the volume. */
    private class VolumeNumber(val level: Level, val broughtBackDb: Double) {
        /** By how much the volume has changed since it was there, and how long ago the last press was that counts. */
        var byDb = 0.0
        var seconds = 0.0

        /** The volume is there now. */
        val isHere get() = abs(byDb) < TINY
    }

    companion object {
        const val LOWEST_GAIN_DB = -24.0

        /** Anything quieter than this counts as silence and leaves the gain alone. */
        const val SILENCE_BELOW_TARGET_DB = 28.0

        /** Whoever goes back within this time did not want it that way after all. */
        private const val SECOND_THOUGHTS_S = 10.0

        /** Most loud scenes and phone calls are over by then. Whoever has not turned the TV back up is used to it. */
        private const val GET_USED_S = 900.0
        private const val SINCE_EVER = Double.POSITIVE_INFINITY
        internal const val TINY = 1e-6
    }
}
