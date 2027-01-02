package com.danielpetty.accessibilitv.core.subtitle

import kotlinx.serialization.Serializable

/**
 * Brings subtitles back after the TV or the app has started afresh. Android forgets then that it has handed out the sound
 * of other apps.
 *
 * Asking for it again opens a page of Android, even when the answer is certain because a computer has allowed it for good.
 * Some players stop their film for that. So it only happens while the TV is silent and shows its home screen, or while
 * nothing has played yet since the TV was started. If something plays before that, a reminder has to do.
 *
 * On some TVs the sound may go away again soon after each time, or the whole app may end because the speech model takes too
 * much memory. So it only asks a few times, and then rests for hours.
 */
class CaptionRevival(asked: Asked = Asked()) {
    enum class Step { NONE, ASK, REMIND }

    /** How often it has asked lately, and when it did so last. */
    @Serializable
    data class Asked(val times: Int = 0, val lastMs: Long = 0)

    /** Keep this for the next time the app starts. */
    var asked = asked
        private set

    private var isMissing = false
    private var calmSinceMs: Long? = null
    private var playingSinceMs: Long? = null
    private var thereSinceMs: Long? = null
    private var hasReminded = false
    private var hasPlayed = false

    /**
     * Call this now and then. [nowMs] counts from the start of the TV. [missing] says that somebody wants the sound of other apps and does not have it. When the TV
     * has [justStarted], it is not always known that the home screen is in front. The sound of an [input] of the TV itself can never
     * be had, so there is no point in a reminder then.
     */
    fun next(nowMs: Long, missing: Boolean, allowedForGood: Boolean, onHomeScreen: Boolean, justStarted: Boolean, playing: Boolean, input: Boolean): Step {
        hasPlayed = hasPlayed || playing
        thereSinceMs = if (missing) null else thereSinceMs ?: nowMs
        val hasLasted = thereSinceMs.isOver(nowMs, LASTED_MS)
        if (hasLasted) hasReminded = false
        // A time that is still to come is from before the TV was started.
        if (hasLasted || nowMs - asked.lastMs !in 0 until LONG_REST_MS) asked = Asked()
        if (!missing || !isMissing) {
            isMissing = missing
            calmSinceMs = null
            playingSinceMs = null
            return Step.NONE
        }
        val disturbsNobody = !playing && !input && (onHomeScreen || justStarted && !hasPlayed)
        calmSinceMs = if (disturbsNobody) calmSinceMs ?: nowMs else null
        playingSinceMs = if (playing && !input) playingSinceMs ?: nowMs else null
        val mayAsk = allowedForGood && asked.times < MOST_ATTEMPTS && (asked.times == 0 || nowMs - asked.lastMs >= REST_MS)
        return when {
            mayAsk && calmSinceMs.isOver(nowMs, CERTAIN_MS) -> Step.ASK.also { asked = Asked(asked.times + 1, nowMs) }
            !hasReminded && playingSinceMs.isOver(nowMs, CERTAIN_MS) -> Step.REMIND.also { hasReminded = true }
            else -> Step.NONE
        }
    }

    private fun Long?.isOver(nowMs: Long, lengthMs: Long) = this != null && nowMs - this >= lengthMs

    private companion object {
        const val CERTAIN_MS = 4_000L

        /** When an app ends twice within two minutes, some versions of Android do not start it again for half an hour. */
        const val REST_MS = 150_000L
        const val LONG_REST_MS = 6 * 3_600_000L
        const val LASTED_MS = 10 * 60_000L
        const val MOST_ATTEMPTS = 3
    }
}
