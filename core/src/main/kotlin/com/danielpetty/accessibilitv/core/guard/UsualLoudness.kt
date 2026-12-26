package com.danielpetty.accessibilitv.core.guard

import kotlinx.serialization.Serializable
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * What a guard has to know that starts in the middle of a programme in [app]: about how loud its voices were lately, relative to
 * normal speech, and what that was before the guard has turned them down. Both are rounded down to half decibels, and never
 * above 0. See [UsualLoudness].
 */
@Serializable
data class QuietVoices(val app: String? = null, val db: Double = 0.0, val ownDb: Double = db)

/**
 * About how loud speech is in what plays, as far as it is quieter than normal speech.
 *
 * People turn the TV up for a film with quiet voices, and the loud sounds in it come up as well. So the limits have to
 * follow such a film down. But to a meter, a quiet scene looks the same as quiet voices. That is why this moves slowly, and
 * only within a few decibels. It never goes above normal speech, so all it can do is make the protection stronger.
 *
 * It goes on when another app plays, because by then the TV is still turned up. But if that one has normal voices, the limits
 * come back up once people have talked for a minute or two. So it soon shows how loud the TV is now. Otherwise it would seem
 * right at first, and then get louder by itself for half an hour. Whoever soon goes back to the film finds it as it was.
 *
 * What the guard turns down ahead of the limits sounds quiet as well, so they follow that too. But as soon as that is over, they
 * come back up to where they would be without it. Where the volume has to make up for that, all that is loud gets louder by as
 * much, so there they go down at once.
 */
class UsualLoudness(known: QuietVoices = QuietVoices()) {
    /** Relative to normal speech, from [LOWEST_DB] to 0. */
    var db = known.db.coerceIn(LOWEST_DB, 0.0)
        private set

    /** What [db] would be if nothing had been turned down in this programme. Never below it. */
    private var ownDb = known.ownDb.coerceIn(db, 0.0)

    /** How far the sound was turned down when it was heard last, which is never above 0, and how far the volume made up for that. */
    private var gainDb = 0.0
    private var madeUpDb = 0.0

    val quietVoices get() = QuietVoices(heardIn, floor(db * 2) / 2, floor(ownDb * 2) / 2)

    /**
     * The last ten seconds or so in which there was something to hear, as loud as that was before anything was turned down, and
     * whether that says how loud this programme is.
     */
    private var recentDb: Double? = null
    private var isKnown = false

    /** About how loud the voices in it are right now, and how many seconds of sound ago the last loud scene was. */
    private var voicesDb = 0.0
    private var calmS = LONG_CALM_S

    /** By how much somebody has turned the TV up before that was known, but while something played. */
    private var earlyDb = 0.0

    /** How far down [db] and [ownDb] may go because somebody has just turned the TV up, and for how many more seconds of sound. */
    private var wantedDb = 0.0
    private var wantedOwnDb = 0.0
    private var wantedS = 0.0
    private var lastMs: Long? = null

    /** Since when there is something to hear. */
    private var soundMs: Long? = null

    private var app: String? = null
    private var heardIn = known.app

    /**
     * What was known about each app when it was left, and how many seconds of sound had been heard by then. The time without any
     * sound does not count, because somebody may go on with a film on the next evening, and the TV is still turned up for it.
     */
    private class Left(val db: Double, val ownDb: Double, val heardS: Double)

    private val left = mutableMapOf<String, Left>()
    private var heardS = 0.0

    /** For this many seconds of sound, [db] comes back up faster. */
    private var hurryS = 0.0

    /** The same for the last ten seconds, but never below [db]. When normal voices are back, this knows it minutes earlier. */
    val latelyDb: Double get() = max(db, min(0.0, recentDb?.plus(gainDb) ?: db))

    /**
     * Takes in how loud the last three seconds of a programme were, relative to normal speech, before all that was turned down to
     * the present [gainDb], which is never above 0. The volume makes up for [madeUpDb] of that. Call it again and again.
     */
    fun hear(nowMs: Long, loudnessDb: Double, gainDb: Double = 0.0, madeUpDb: Double = 0.0) {
        val elapsedMs = nowMs - (lastMs ?: nowMs)
        val seconds = (elapsedMs / 1000.0).coerceIn(0.0, LONGEST_TICK_S)
        val isNew = lastMs == null || elapsedMs > GAP_MS
        lastMs = nowMs
        if (isNew) {
            // What was heard or pressed before that says little about what plays now. A silent scene is no such pause.
            isKnown = false
            earlyDb = 0.0
            wantedS = 0.0
        }
        val heardDb = loudnessDb + gainDb
        val isSilent = heardDb <= -Leveller.SILENCE_BELOW_TARGET_DB
        if (isNew || isSilent) soundMs = null
        if (isSilent) return
        val sinceMs = soundMs ?: nowMs
        soundMs = sinceMs
        app?.let(::hearIn)
        gainChanged(gainDb)
        if (madeUpDb > this.madeUpDb) db = min(db, max(ownDb - madeUpDb, LOWEST_DB))
        this.madeUpDb = madeUpDb
        heardS += seconds
        // Before that, part of those three seconds is the silence from before the sound. In the middle of a film, a soft scene is like that.
        val isWhole = nowMs - sinceMs >= WINDOW_MS
        if (isKnown || isWhole) hearVoices(loudnessDb, isWhole, seconds)
        val upPerSecond = if (hurryS > 0) HURRY_PER_SECOND else UP_PER_SECOND
        // Many films open with a minute or two of soft sound, and that says little about their voices.
        hurryS -= if (heardDb > SOFT_DB) seconds else seconds / 3
        fun follow(fromDb: Double, toDb: Double) =
            if (toDb > fromDb) minOf(toDb, 0.0, fromDb + upPerSecond * seconds) else maxOf(toDb, LOWEST_DB, fromDb - DOWN_PER_SECOND * seconds)
        ownDb = follow(ownDb, loudnessDb)
        db = min(ownDb, follow(db, heardDb))
    }

    private fun hearIn(app: String) {
        val before = heardIn
        heardIn = app
        if (before == null || before == app) return
        // Until then, it was still on its way back from the app before.
        if (hurryS <= 0) left[before] = Left(db, ownDb, heardS)
        // Whoever is back that soon only had a look at something else. In any other app, voices are normal until they are known.
        val known = left.remove(app)?.takeIf { heardS - it.heardS < LONGEST_HURRY_S } ?: Left(0.0, 0.0, heardS)
        recentDb = known.ownDb
        hurryS = if (db < known.db + NOTICEABLE_DB) LONGEST_HURRY_S else 0.0
        db = min(db, known.db)
        // The TV is still turned up for the app before, also when nothing is turned down any more.
        ownDb = db + known.ownDb - known.db
    }

    private fun gainChanged(gainDb: Double) {
        val backDb = gainDb - this.gainDb
        this.gainDb = gainDb
        if (backDb <= 0) return
        db = min(ownDb, db + backDb)
        wantedDb += backDb
    }

    private fun hearVoices(loudnessDb: Double, isWhole: Boolean, seconds: Double) {
        // What is much louder than speech is no voice.
        val loudestDb = LOUDEST_VOICES_DB - gainDb
        val now = min(loudnessDb, loudestDb)
        val before = recentDb?.takeIf { isKnown }?.coerceAtMost(loudestDb) ?: now
        val recent = before + (now - before) * seconds / RECENT_S
        recentDb = recent
        calmS = if (loudnessDb > ownDb + LOUD_DB) 0.0 else calmS + seconds
        // Right after a loud scene, only the last three seconds show how quiet the voices are. At any other time, these seem
        // quieter than they are whenever there is a pause.
        voicesDb = if (calmS < LONG_CALM_S && isWhole && now > SOFT_DB) min(now, recent) else recent
        isKnown = true
        if (earlyDb > 0) turnedUp(earlyDb)
        earlyDb = 0.0
        if (wantedS > 0) {
            wantedS -= seconds
            followKeys()
        }
    }

    /**
     * Somebody has turned the TV up by [byDb]. If that was for something quiet, it says at once what takes minutes to find
     * out otherwise. Loud sounds then stay as loud as they were.
     */
    fun turnedUp(byDb: Double) {
        if (byDb.isNaN()) return
        if (!isKnown) {
            earlyDb += byDb
            return
        }
        val isRow = wantedS > 0
        wantedDb = (if (isRow) min(wantedDb, db) else db) - byDb
        wantedOwnDb = (if (isRow) min(wantedOwnDb, ownDb) else ownDb) - byDb
        // Part of the last three seconds may still have been a loud scene.
        wantedS = if (calmS < LONG_CALM_S) SECOND_LOOK_S else 0.0
        followKeys()
    }

    private fun followKeys() {
        // Whoever turns the TV up for quiet voices is not waiting for normal ones.
        if (voicesDb + gainDb < db + NEAR_DB) hurryS = 0.0
        ownDb = min(ownDb, maxOf(wantedOwnDb, voicesDb, LOWEST_DB))
        db = minOf(db, ownDb, maxOf(wantedDb, voicesDb + gainDb, LOWEST_DB))
    }

    /** The volume keys have turned everything down by [byDb] again. Before they had brought that back, [db] was [beforeDb]. */
    fun takenBack(byDb: Double, beforeDb: Double) {
        db = min(db, max(db - byDb, beforeDb))
        wantedS = 0.0
    }

    /** This [app] is in use now, or another output. The TV is still turned up, but whoever turns it further up does not mean what was heard before. */
    fun newProgramme(app: String?) {
        this.app = app
        madeUpDb = 0.0
        forgetVoices()
    }

    /** From now on, nothing here tells that [app] was in use. The TV may still be turned up, so the limits stay where they are. */
    fun forget(app: String) {
        left -= app
        if (heardIn == app) heardIn = null
    }

    /** What was heard so far has another loudness than it seemed. */
    fun startOver() {
        db = 0.0
        ownDb = 0.0
        madeUpDb = 0.0
        hurryS = 0.0
        left.clear()
        forgetVoices()
    }

    private fun forgetVoices() {
        recentDb = null
        isKnown = false
        earlyDb = 0.0
        wantedS = 0.0
        calmS = LONG_CALM_S
        soundMs = null
    }

    companion object {
        /** As quiet as voices get when Android mixes surround sound down and halves it on the way. */
        const val LOWEST_DB = -6.0

        /**
         * With these two, it settles where the programme is louder for two fifths of the time. That is about where speech is, as
         * long as people talk for that much of the time.
         */
        private const val UP_PER_SECOND = 0.03
        private const val DOWN_PER_SECOND = 0.02
        private const val HURRY_PER_SECOND = 0.15

        /** Seconds of sound in another app. Whoever is back before that still watches the same film. */
        private const val LONGEST_HURRY_S = 120.0
        private const val NOTICEABLE_DB = -1.0
        private const val NEAR_DB = 2.0
        private const val RECENT_S = 10.0

        /** What is that much louder than the voices is a loud scene. After this many seconds, hardly anything of it is left in the last ten. */
        private const val LOUD_DB = 6.0
        private const val LONG_CALM_S = 30.0

        /** What is heard this soon after somebody has turned the TV up may still be what they did it for. */
        private const val SECOND_LOOK_S = 5.0
        private const val WINDOW_MS = 3_000L
        private const val GAP_MS = 1_000L

        /** Relative to normal speech. Voices are rarely as quiet as that. */
        private const val SOFT_DB = -11.0
        private const val LOUDEST_VOICES_DB = 3.0
        private const val LONGEST_TICK_S = 0.25
    }
}
