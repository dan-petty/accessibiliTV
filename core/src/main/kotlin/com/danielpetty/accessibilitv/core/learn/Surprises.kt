package com.danielpetty.accessibilitv.core.learn

import com.danielpetty.accessibilitv.core.guard.SpikeDetector
import kotlin.math.max
import kotlin.math.min

/**
 * Learns from loud moments that nobody expected. It keeps what was heard around each of them, in memory only, and looks
 * for the same sound around later ones. What two of them have in common is a sound that comes again.
 */
internal class Surprises(private val trace: SoundTrace, private val sounds: KnownSounds, private val today: () -> Long) {
    /** What was heard around a loud moment, which began at step [loudAt]. */
    private class Surroundings(val startMs: Long, val loudAt: Int, val signs: Signs, val loudness: ByteArray) {
        val endMs get() = startMs + signs.steps * STEP_MS
    }

    /** The levels are only needed until it is known whether this is a sound that comes again. */
    private class Fresh(val around: Surroundings, val levels: ByteArray)

    /** When it was loud last. */
    private var loudMs = Long.MIN_VALUE / 2

    /** When the loud moments began after which more is still to be heard. */
    private val unfinished = ArrayDeque<Long>()
    private val fresh = ArrayDeque<Fresh>()
    private val earlier = ArrayDeque<Surroundings>()

    /** Takes in how loud it is right now, relative to normal speech, and whether that was to be expected. */
    fun hear(nowMs: Long, loudDb: Double, expected: Boolean) {
        if (loudDb >= SpikeDetector.JUMP_DB) {
            if (!expected && nowMs - loudMs >= CALM_MS) unfinished += nowMs
            loudMs = nowMs
        }
        while (unfinished.isNotEmpty() && nowMs >= unfinished.first() + AFTER * STEP_MS) collect(unfinished.removeFirst())
    }

    /** Some of the sound was not heard. What came before that is still good to learn from. */
    fun startOver() {
        unfinished.forEach(::collect)
        unfinished.clear()
    }

    private fun collect(beganMs: Long) {
        // A long battle has more loud moments than a slow TV can compare.
        if (fresh.size == MOST_FRESH) return
        val loudAt = trace.stepAt(beganMs)
        val from = max(0, loudAt - BEFORE)
        val steps = (min(trace.steps, loudAt + AFTER) - from) / BLOCK * BLOCK
        fresh += Fresh(
            Surroundings(trace.timeOf(from), loudAt - from, trace.signs.cut(from, steps), trace.loudness.copyOfRange(from, from + steps)),
            trace.levels.copyOfRange(from * BANDS, (from + steps) * BANDS),
        )
    }

    /** Does a small part of the comparing. Call it again and again. */
    fun compare() = repeat(AT_ONCE) { comparing.next() }

    private val comparing = iterator {
        while (true) {
            fresh.removeFirstOrNull()?.let { compare(it) }
            yield(Unit)
        }
    }

    private suspend fun SequenceScope<Unit>.compare(new: Fresh) {
        for (sound in sounds.all.toList()) {
            val common = new.commonWith(sound.signs)
            val heard = common?.let { learn(new, it, sound.signs, sound.loudness) }
            if (heard != null) {
                // Only a later broadcast can say more than the one that it was learned from.
                if (new.around.startMs >= sound.learnedUntilMs) improve(sound, common, heard)
                return
            }
            yield(Unit)
        }
        for (other in earlier.toList().asReversed()) {
            val common = if (other.endMs <= new.around.startMs) new.commonWith(other.signs) else null
            val learned = common?.let { learn(new, it, other.signs, other.loudness) }
            if (learned != null) return sounds.keep(learned)
            yield(Unit)
        }
        if (earlier.size == MOST_EARLIER) earlier.removeFirst()
        earlier += new.around
    }

    /** A known [sound] was on, and there was something loud in it that was not expected. [heard] is how it was this time. */
    private fun improve(sound: KnownSound, common: CommonStretch, heard: KnownSound) {
        val hasBeginning = common.from + common.shift < A_SECOND
        val hasEnd = common.to + common.shift >= sound.signs.steps - A_SECOND
        if (hasBeginning && hasEnd) {
            // It was not recognised, or it was not loud here the last time.
            sounds.forget(sound)
            sounds.keep(heard)
        } else if (!hasBeginning && common.from >= A_SECOND) {
            // Something else came before it. So this part of it also comes alone.
            sounds.keep(heard)
        }
        // Otherwise somebody changed channels in the middle of it, or its beginning is too long ago to be looked at here.
    }

    private fun Fresh.commonWith(other: Signs) = commonStretch(around.signs, around.loudAt, other)

    /** What [new] has in [common] with an [other] sound, if that is worth knowing. */
    private fun learn(new: Fresh, common: CommonStretch, other: Signs, otherLoudness: ByteArray): KnownSound? {
        val mine = new.around.signs
        // How far the common part reaches is not certain to the step. With something else in it, an opening would hardly be
        // recognised, and something loud at the end may belong to whatever came next. So a little is left out on both
        // sides, but not where one of the two sounds begins or ends anyway.
        val before = min(common.from, common.from + common.shift)
        val after = min(mine.steps - common.to, other.steps - common.to - common.shift)
        val from = common.from + if (before < START_MARGIN) 0 else START_MARGIN
        val to = common.to - if (after < END_MARGIN) 0 else END_MARGIN
        val steps = (to - from) / BLOCK * BLOCK
        // The same music may be in front the one time and behind a voice the other. It has to be about as loud both times.
        val loudness = ByteArray(steps) {
            min(new.around.loudness[from + it].toInt(), otherLoudness[from + common.shift + it] + KnownSound.ABOUT_DB).toByte()
        }
        val opening = new.levels.copyOfRange(from * BANDS, (from + KnownSound.OPENING) * BANDS)
        val sound = KnownSound(opening, mine.cut(from, steps), loudness, today(), learnedUntilMs = new.around.endMs)
        // Without the loud moment that this is about, there is nothing new in it.
        val loudAt = new.around.loudAt - from
        return sound.takeIf { it.isWorthKnowing && (loudAt until min(steps, loudAt + CALM)).any(it::isLoudAt) }
    }

    private companion object {
        // In steps: 15 and 30 seconds, 0.3 seconds, one second, and one second.
        const val BEFORE = 600
        const val AFTER = 1_200
        const val START_MARGIN = 12
        const val END_MARGIN = 40
        const val A_SECOND = 40
        const val CALM = (CALM_MS / STEP_MS).toInt()

        /** This many reach back over an evening with a few films. They take about five megabytes. */
        const val MOST_EARLIER = 600
        const val MOST_FRESH = 10
        const val AT_ONCE = 5
    }
}
