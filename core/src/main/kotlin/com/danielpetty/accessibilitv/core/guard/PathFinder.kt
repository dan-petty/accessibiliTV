package com.danielpetty.accessibilitv.core.guard

/**
 * Knows where the sound goes, by asking Android at the right moments: when something may have changed, and when the meter
 * shows something that does not fit the last answer.
 *
 * Every question keeps the sound system of the TV busy for a few milliseconds. So the same answer again and again makes
 * the next question wait longer.
 */
class PathFinder(
    private val report: PathReport,
    /** Called when an answer also says how far Android turns the sound down ahead of the effect, in dB, with the time of the question. */
    private val saysVolume: (Double, Long) -> Unit = { _, _ -> },
) {
    private var answer: SoundPath? = null

    /** What Android has said about surround sound the last time that something played. A break changes nothing about it. */
    var isHalved = false
        private set

    /** Android does that with some of the sound here. So another player may well mean another loudness. */
    private var wasHalved = false

    /** When the question was asked that [answer] belongs to. */
    private var answerMs = LONG_AGO
    private var askedMs = LONG_AGO
    private var isWaiting = false

    /** Questions since the answer was a different one. */
    private var questions = 0

    /** Since when the answer may be wrong. */
    private var doubtMs: Long? = null

    /** Since when the meter has not heard anything. */
    private var nothingMs: Long? = null

    /** Goes up when everything asked so far is about something else. */
    private var round = 0

    /** Something has started or stopped to play, so the last answer may be wrong. It holds until there is another one. */
    fun playersChanged(nowMs: Long) {
        doubt(nowMs)
        // A game can do this all the time. But a player that starts while nothing is heard is a good reason to hurry.
        if (nothingMs != null && answer == SoundPath.GUARDED) hurry()
    }

    /** Something else has changed that Android may know more about now. */
    fun askAgain(nowMs: Long) = doubt(nowMs)

    private fun doubt(nowMs: Long) {
        if (doubtMs == null) doubtMs = nowMs
    }

    private fun hurry() {
        questions = questions.coerceAtMost(1)
    }

    /** From now on it is about another app, another output or a new effect. */
    fun startOver() {
        round++
        answer = null
        isWaiting = false
        askedMs = LONG_AGO
        questions = 0
        doubtMs = null
        nothingMs = null
    }

    /**
     * Where the sound goes, or null when that is not certain. Call this again and again while something plays. [heard] says
     * whether the meter shows any sound, or null when it cannot tell.
     */
    fun find(nowMs: Long, heard: Boolean?): SoundPath? {
        if (heard != false) {
            nothingMs = null
        } else if (nothingMs == null) {
            nothingMs = nowMs
            hurry()
        }
        val fits = when (answer) {
            null -> false
            SoundPath.GUARDED -> heard != false
            SoundPath.OTHER_MIXER, SoundPath.PAST -> heard != true
        }
        if (nowMs - askedMs >= PATIENCE_MS) isWaiting = false
        if (!fits && !isWaiting) doubt(nowMs)
        val since = doubtMs
        if (since != null && nowMs - since >= SETTLE_MS && nowMs - askedMs >= gapMs()) ask(nowMs)
        // Android can move sound to another output without a word. So silence casts doubt on what was said before it.
        return answer.takeUnless { it == SoundPath.GUARDED && answerMs < (nothingMs ?: LONG_AGO) }
    }

    private fun gapMs() = GAPS_MS[questions.coerceAtMost(if (wasHalved) LONGEST_GAP_WHEN_HALVED else GAPS_MS.lastIndex)]

    private fun ask(nowMs: Long) {
        doubtMs = null
        askedMs = nowMs
        isWaiting = true
        questions++
        val asked = round
        report.ask { said ->
            if (asked == round) {
                if (said?.path != answer) questions = 1
                answer = said?.path
                answerMs = nowMs
                isWaiting = false
                if (said?.path != null) isHalved = said.isHalved
                if (isHalved) wasHalved = true
                said?.volumeDb?.let { saysVolume(it, nowMs) }
            }
        }
    }

    companion object {
        /** A player needs a moment until it really plays. */
        const val SETTLE_MS = 700L
        val GAPS_MS = longArrayOf(0, 1_000, 5_000, 10_000, 20_000, 30_000, 60_000)
        private const val LONGEST_GAP_WHEN_HALVED = 3

        /** An answer that takes longer than this does not come any more. */
        const val PATIENCE_MS = 3_000L
        private const val LONG_AGO = Long.MIN_VALUE / 2
    }
}
