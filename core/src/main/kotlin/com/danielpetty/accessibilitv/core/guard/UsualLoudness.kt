package com.danielpetty.accessibilitv.core.guard

import kotlin.math.max
import kotlin.math.min

/**
 * About how loud speech is in what plays, as far as it is quieter than normal speech.
 *
 * People turn the TV up for a film with quiet voices, and the loud sounds in it come up as well. So the limits have to
 * follow such a film down. But to a meter, a quiet scene looks the same as quiet voices. That is why this moves slowly, and
 * only within a few decibels. It never goes above normal speech, so all it can do is make the protection stronger.
 *
 * It goes on when another app plays, because by then the TV is still turned up. But if that one has normal voices, the limits
 * come back up within a minute or two. So it soon shows how loud the TV is now. Otherwise it would seem right at first, and
 * then get louder by itself for half an hour.
 */
class UsualLoudness(db: Double = 0.0) {
    /** Relative to normal speech, from [LOWEST_DB] to 0. */
    var db = db
        private set

    /** The last ten seconds or so in which there was something to hear. */
    private var recentDb: Double? = null
    private var lastMs: Long? = null

    private var app: String? = null
    private var heardIn: String? = null

    /** For this many seconds of sound, [db] comes back up faster. */
    private var hurryS = 0.0

    /** The same for the last ten seconds, but never below [db]. When normal voices are back, this knows it minutes earlier. */
    val latelyDb: Double get() = max(db, min(0.0, recentDb ?: db))

    /** Takes in how loud the last seconds of a programme were, relative to normal speech. Call it again and again. */
    fun hear(nowMs: Long, loudnessDb: Double) {
        val seconds = ((nowMs - (lastMs ?: nowMs)) / 1000.0).coerceIn(0.0, LONGEST_TICK_S)
        lastMs = nowMs
        if (loudnessDb <= -Leveller.SILENCE_BELOW_TARGET_DB) return
        if (heardIn != null && app != heardIn) hurryS = if (db < NOTICEABLE_DB) LONGEST_HURRY_S else 0.0
        heardIn = app
        val recent = recentDb ?: loudnessDb
        recentDb = recent + (loudnessDb - recent) * seconds / RECENT_S
        val upPerSecond = if (hurryS > 0) HURRY_PER_SECOND else UP_PER_SECOND
        hurryS -= seconds
        db = if (loudnessDb > db) {
            minOf(loudnessDb, 0.0, db + upPerSecond * seconds)
        } else {
            maxOf(loudnessDb, LOWEST_DB, db - DOWN_PER_SECOND * seconds)
        }
    }

    /**
     * Somebody has turned the TV up by [byDb]. If that was for something quiet, it says at once what takes minutes to find
     * out otherwise. Loud sounds then stay as loud as they were.
     */
    fun turnedUp(byDb: Double) {
        val recent = recentDb?.takeUnless { byDb.isNaN() } ?: return
        val lower = max(db - byDb, max(recent, LOWEST_DB))
        if (lower >= db) return
        db = lower
        hurryS = 0.0
    }

    /** This [app] is in use now, or another output. The TV is still turned up, but whoever turns it further up does not mean what was heard before. */
    fun newProgramme(app: String?) {
        this.app = app
        recentDb = null
    }

    /** What was heard so far has another loudness than it seemed. */
    fun startOver() {
        db = 0.0
        recentDb = null
        hurryS = 0.0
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
        private const val LONGEST_HURRY_S = 120.0
        private const val NOTICEABLE_DB = -1.0
        private const val RECENT_S = 10.0
        private const val LONGEST_TICK_S = 0.25
    }
}
