package com.danielpetty.accessibilitv.core.subtitle

/**
 * Brings subtitles back after the TV or the app has started afresh. Android forgets then that it has handed out the sound
 * of other apps.
 *
 * Asking for it again opens a page of Android, even when the answer is certain because a computer has allowed it for good.
 * Some players stop their film for that. So it only happens while the TV is silent and shows its home screen, or while
 * nothing has played yet since the TV was started. If something plays before that, a reminder has to do.
 */
class CaptionRevival {
    enum class Step { NONE, ASK, REMIND }

    private var isMissing = false
    private var calmSinceMs: Long? = null
    private var playingSinceMs: Long? = null
    private var asked = 0
    private var askedMs = 0L
    private var hasReminded = false
    private var hasPlayed = false

    /**
     * Call this now and then. [missing] says that somebody wants the sound of other apps and does not have it. When the TV
     * has [justStarted], it is not always known that the home screen is in front.
     */
    fun next(nowMs: Long, missing: Boolean, allowedForGood: Boolean, onHomeScreen: Boolean, justStarted: Boolean, playing: Boolean): Step {
        hasPlayed = hasPlayed || playing
        if (!missing || !isMissing) {
            isMissing = missing
            calmSinceMs = null
            playingSinceMs = null
            if (!missing) asked = 0
            return Step.NONE
        }
        val disturbsNobody = !playing && (onHomeScreen || justStarted && !hasPlayed)
        calmSinceMs = if (disturbsNobody) calmSinceMs ?: nowMs else null
        playingSinceMs = if (playing) playingSinceMs ?: nowMs else null
        val mayAsk = allowedForGood && asked < MOST_ATTEMPTS && (asked == 0 || nowMs - askedMs >= REST_MS)
        return when {
            mayAsk && calmSinceMs.isOver(nowMs) -> Step.ASK.also {
                asked++
                askedMs = nowMs
            }
            !hasReminded && playingSinceMs.isOver(nowMs) -> Step.REMIND.also { hasReminded = true }
            else -> Step.NONE
        }
    }

    private fun Long?.isOver(nowMs: Long) = this != null && nowMs - this >= CERTAIN_MS

    private companion object {
        const val CERTAIN_MS = 4_000L
        const val REST_MS = 60_000L
        const val MOST_ATTEMPTS = 3
    }
}
