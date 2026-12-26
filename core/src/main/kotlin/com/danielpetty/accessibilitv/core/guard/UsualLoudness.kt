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
 * come back up once people have talked for a minute or two. So it soon shows how loud the TV is now. Otherwise it would seem
 * right at first, and then get louder by itself for half an hour. Whoever soon goes back to the film finds it as it was.
 */
class UsualLoudness(db: Double = 0.0) {
    /** Relative to normal speech, from [LOWEST_DB] to 0. */
    var db = db
        private set

    /** The last ten seconds or so in which there was something to hear, and whether that says how loud this programme is. */
    private var recentDb: Double? = null
    private var isKnown = false

    /** By how much somebody has turned the TV up before that was known, but while something played. */
    private var earlyDb = 0.0
    private var lastMs: Long? = null

    /** Since when there is something to hear. */
    private var soundMs: Long? = null

    private var app: String? = null
    private var heardIn: String? = null

    /**
     * What was known about each app when it was left, and how many seconds of sound had been heard by then. The time without any
     * sound does not count, because somebody may go on with a film on the next evening, and the TV is still turned up for it.
     */
    private val left = mutableMapOf<String, Pair<Double, Double>>()
    private var heardS = 0.0

    /** For this many seconds of sound, [db] comes back up faster. */
    private var hurryS = 0.0

    /** The same for the last ten seconds, but never below [db]. When normal voices are back, this knows it minutes earlier. */
    val latelyDb: Double get() = max(db, min(0.0, recentDb ?: db))

    /** Takes in how loud the last three seconds of a programme were, relative to normal speech. Call it again and again. */
    fun hear(nowMs: Long, loudnessDb: Double) {
        val elapsedMs = nowMs - (lastMs ?: nowMs)
        val seconds = (elapsedMs / 1000.0).coerceIn(0.0, LONGEST_TICK_S)
        val isNew = lastMs == null || elapsedMs > GAP_MS
        lastMs = nowMs
        if (isNew) {
            // What was heard or pressed before that says little about what plays now. A silent scene is no such pause.
            isKnown = false
            earlyDb = 0.0
        }
        val isSilent = loudnessDb <= -Leveller.SILENCE_BELOW_TARGET_DB
        if (isNew || isSilent) soundMs = null
        if (isSilent) return
        val sinceMs = soundMs ?: nowMs
        soundMs = sinceMs
        app?.let(::hearIn)
        heardS += seconds
        // Before that, part of those three seconds is the silence from before the sound. In the middle of a film, a soft scene is like that.
        if (isKnown || nowMs - sinceMs >= WINDOW_MS) hearVoices(loudnessDb, seconds)
        val upPerSecond = if (hurryS > 0) HURRY_PER_SECOND else UP_PER_SECOND
        // Many films open with a minute or two of soft sound, and that says little about their voices.
        hurryS -= if (loudnessDb > SOFT_DB) seconds else seconds / 3
        db = if (loudnessDb > db) {
            minOf(loudnessDb, 0.0, db + upPerSecond * seconds)
        } else {
            maxOf(loudnessDb, LOWEST_DB, db - DOWN_PER_SECOND * seconds)
        }
    }

    private fun hearIn(app: String) {
        val before = heardIn
        heardIn = app
        if (before == null || before == app) return
        // Until then, it was still on its way back from the app before.
        if (hurryS <= 0) left[before] = db to heardS
        // Whoever is back that soon only had a look at something else. In any other app, voices are normal until they are known.
        val voicesDb = left.remove(app)?.takeIf { (_, atS) -> heardS - atS < LONGEST_HURRY_S }?.first ?: 0.0
        recentDb = voicesDb
        hurryS = if (db < voicesDb + NOTICEABLE_DB) LONGEST_HURRY_S else 0.0
        db = min(db, voicesDb)
    }

    private fun hearVoices(loudnessDb: Double, seconds: Double) {
        // What is much louder than speech is no voice.
        val now = min(loudnessDb, LOUDEST_VOICES_DB)
        val recent = recentDb?.takeIf { isKnown } ?: now
        recentDb = recent + (now - recent) * seconds / RECENT_S
        isKnown = true
        if (earlyDb > 0) turnedUp(earlyDb)
        earlyDb = 0.0
    }

    /**
     * Somebody has turned the TV up by [byDb]. If that was for something quiet, it says at once what takes minutes to find
     * out otherwise. Loud sounds then stay as loud as they were.
     */
    fun turnedUp(byDb: Double) {
        if (byDb.isNaN()) return
        val recent = recentDb.takeIf { isKnown }
        if (recent == null) {
            earlyDb += byDb
            return
        }
        // Whoever turns the TV up for quiet voices is not waiting for normal ones.
        if (recent < db + NEAR_DB) hurryS = 0.0
        db = min(db, max(db - byDb, max(recent, LOWEST_DB)))
    }

    /** What played was not that quiet, but turned down by [byDb], and no longer is. */
    fun wasHeldDown(byDb: Double) {
        db = min(0.0, db + byDb)
        recentDb = recentDb?.let { min(it + byDb, LOUDEST_VOICES_DB) }
    }

    /** Now it is turned down by [byDb] again, and before that it was [beforeDb]. */
    fun isHeldDown(byDb: Double, beforeDb: Double) {
        db = min(db, max(db - byDb, beforeDb))
        recentDb = recentDb?.minus(byDb)
    }

    /** This [app] is in use now, or another output. The TV is still turned up, but whoever turns it further up does not mean what was heard before. */
    fun newProgramme(app: String?) {
        this.app = app
        forgetVoices()
    }

    /** What was heard so far has another loudness than it seemed. */
    fun startOver() {
        db = 0.0
        hurryS = 0.0
        left.clear()
        forgetVoices()
    }

    private fun forgetVoices() {
        recentDb = null
        isKnown = false
        earlyDb = 0.0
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
        private const val WINDOW_MS = 3_000L
        private const val GAP_MS = 1_000L

        /** Relative to normal speech. Voices are rarely as quiet as that. */
        private const val SOFT_DB = -11.0
        private const val LOUDEST_VOICES_DB = 3.0
        private const val LONGEST_TICK_S = 0.25
    }
}
