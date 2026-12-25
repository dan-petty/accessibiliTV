package com.danielpetty.accessibilitv.core.guard

import kotlinx.serialization.Serializable

/**
 * What the rest of the app has done about a guard that is gone and does not come back by itself. When the TV wakes up, this
 * starts over: somebody is about to need the guard, and what the TV refused in standby may work now. All times are in
 * milliseconds since the TV was started.
 */
@Serializable
data class GuardLoss(
    /** How often the app has tried to bring the guard back. */
    val tries: Int = 0,
    val triedAtMs: Long = 0,
    /** The TV slept during the last try. */
    val triedAsleep: Boolean = false,
    /** How often the screen has said that the protection has stopped. */
    val timesTold: Int = 0,
    val toldAtMs: Long = 0,
) {
    /** On a TV where nothing helps, the tries would go on for ever, so they get rarer. */
    fun isTimeToTry(nowMs: Long, awake: Boolean): Boolean {
        val pauseMs = (FIRST_PAUSE_MS shl (tries - 1).coerceIn(0, 8)).coerceAtMost(LONGEST_PAUSE_MS)
        return isFirstTry(awake) || nowMs - triedAtMs >= pauseMs
    }

    fun tried(nowMs: Long, awake: Boolean): GuardLoss {
        val before = if (isFirstTry(awake)) GuardLoss() else this
        return before.copy(tries = before.tries + 1, triedAtMs = nowMs, triedAsleep = !awake)
    }

    /**
     * Ask this before the next try. Nothing is said before the last one had time to work. It says so more than once, because
     * nobody may be looking, and then once in a while, because it may be another evening.
     */
    fun isTimeToTell(nowMs: Long, awake: Boolean): Boolean {
        if (!awake || isFirstTry(awake) || nowMs - triedAtMs < WORKING_MS) return false
        return timesTold == 0 || nowMs - toldAtMs >= if (timesTold < OFTEN_ENOUGH) TELL_AGAIN_MS else NEXT_EVENING_MS
    }

    fun told(nowMs: Long) = copy(timesTold = timesTold + 1, toldAtMs = nowMs)

    private fun isFirstTry(awake: Boolean) = tries == 0 || awake && triedAsleep
}

private const val FIRST_PAUSE_MS = 2 * 60_000L
private const val LONGEST_PAUSE_MS = 30 * 60_000L
private const val WORKING_MS = 30_000L
private const val OFTEN_ENOUGH = 3
private const val TELL_AGAIN_MS = 10 * 60_000L
private const val NEXT_EVENING_MS = 6 * 3_600_000L
