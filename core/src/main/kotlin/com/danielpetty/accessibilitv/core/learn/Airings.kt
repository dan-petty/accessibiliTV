package com.danielpetty.accessibilitv.core.learn

import kotlin.math.max

/** A known sound that is on right now. It began at [startMs] on the clock of the guard. */
internal class Airing(val sound: KnownSound, private val startMs: Long, var checkMs: Long) {
    /** How often in a row it did not go on as expected. */
    var misses = 0

    // The loudest so far of the loud moment that is on right now, as it was expected and as it is. Both 0 when none is on.
    var loudestExpectedDb = 0.0
    var loudestHeardDb = 0.0

    /** Since when that moment was expected to be loud, and when it was last. */
    var loudSinceMs = 0L
    var loudMs = 0L

    /** What was expected to be loud is about as loud as that. */
    val hasCome get() = loudestHeardDb >= loudestExpectedDb - KnownSound.ABOUT_DB

    /** It is on at a much lower level than the last times, for example on another station. */
    @Volatile
    var isQuieter = false

    fun stepAt(ms: Long) = ((ms - startMs) / STEP_MS).toInt()

    /** How loud it was about to be the last times, relative to normal speech. Null when it was not loud from here on. */
    fun knownDb(nowMs: Long) = sound.expectedDb(stepAt(nowMs))

    /** How loud it is about to be. Null when nothing has to be turned down for it. */
    fun expectedDb(nowMs: Long) = if (isQuieter) null else knownDb(nowMs)
}

/**
 * Recognises known sounds by their opening, follows them for as long as they go on as known, and notes whether they are
 * loud when that is expected.
 */
internal class Airings(private val trace: SoundTrace, private val sounds: KnownSounds) {
    private class Opening(val steps: Int, val likeness: Double)

    /** What is on right now. */
    var now = emptyList<Airing>()
        private set

    /** Looks whether the opening of a known sound has just been heard. To be called after every step of the trace. */
    fun recognise() {
        val latest = trace.signs.cut(trace.steps - KnownSound.OPENING, KnownSound.OPENING)
        for (sound in sounds.all) {
            if (now.any { it.sound === sound }) continue
            val heard = OPENINGS.find { it.steps <= trace.steps && likeness(sound, latest, it.steps) >= it.likeness } ?: continue
            now += Airing(sound, trace.timeOf(trace.steps - heard.steps), checkMs = trace.timeOf(trace.steps) + CHECK_MS)
        }
    }

    private fun likeness(sound: KnownSound, latest: Signs, steps: Int): Double {
        val signs = sound.signs.likeness(0, latest, (KnownSound.OPENING - steps) / BLOCK, steps / BLOCK)
        // Comparing the levels says more, but takes much longer.
        return if (signs < WORTH_A_LOOK) 0.0 else (signs + sound.movesLike(trace, trace.steps - steps, steps)) / 2
    }

    /** Follows what has been recognised. [loudDb] is how loud it is right now, relative to normal speech. */
    fun follow(nowMs: Long, loudDb: Double) {
        for (airing in now) {
            if (nowMs >= airing.checkMs) {
                airing.checkMs += CHECK_MS
                airing.misses = if (goesOn(airing)) 0 else airing.misses + 1
            }
            val step = airing.stepAt(nowMs)
            val over = airing.misses == MOST_MISSES || step >= airing.sound.signs.steps
            if (!over && airing.sound.isLoudAt(step)) {
                if (airing.loudestExpectedDb == 0.0) airing.loudSinceMs = nowMs
                airing.loudMs = nowMs
                airing.loudestExpectedDb = max(airing.loudestExpectedDb, airing.sound.loudness[step].toDouble())
                airing.loudestHeardDb = max(airing.loudestHeardDb, loudDb)
                airing.isQuieter = !airing.hasCome && (airing.isQuieter || nowMs - airing.loudSinceMs >= PATIENCE_MS)
            } else if (airing.loudestExpectedDb > 0 && (over || nowMs - airing.loudMs >= CALM_MS)) {
                sounds.judge(airing.sound, came = airing.hasCome)
                airing.loudestExpectedDb = 0.0
                airing.loudestHeardDb = 0.0
            }
            if (over) {
                now -= airing
                sounds.heard(airing.sound)
            }
        }
    }

    /** Compares the latest seconds with what should have been there. */
    private fun goesOn(airing: Airing): Boolean {
        val latest = trace.signs.cut(trace.steps - CHECK, CHECK)
        val from = airing.stepAt(trace.timeOf(trace.steps)) - CHECK
        return (-1..1).any { latest.likeness(0, airing.sound.signs.cut(from + it, CHECK), 0, CHECK / BLOCK) >= STILL_LIKE }
    }

    /** Forgets what is on, because some of the sound was not heard. */
    fun clear() {
        now = emptyList()
    }

    private companion object {
        /**
         * The first one and a half, two and three seconds, and how much the latest sound has to be like them. Set with 200
         * advertisements made of real recordings and ten hours of programmes, and tried with as many others.
         */
        val OPENINGS = arrayOf(Opening(60, 0.55), Opening(80, 0.46), Opening(KnownSound.OPENING, 0.40))
        const val WORTH_A_LOOK = 0.15
        const val CHECK_MS = 250L

        /** Three seconds. */
        const val CHECK = 120
        const val STILL_LIKE = 0.08
        const val MOST_MISSES = 2

        /** The meter shows late that something is loud, and this may come a little later than it did. */
        const val PATIENCE_MS = 1_000L
    }
}
