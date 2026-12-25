package com.danielpetty.accessibilitv.core.learn

import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.sqrt

/** Sound is described once every this many milliseconds. */
internal const val STEP_MS = 25L

/** This many steps share one number in [Signs]. */
internal const val BLOCK = 4

/**
 * What is kept of a sound for knowing it again: for every step and every pair of neighbouring bands, whether the
 * difference between the two has grown or shrunk within the last two steps. That is far less than the levels themselves
 * would give away, and it can be compared very fast.
 */
@Serializable
internal class Signs(val grown: LongArray, val shrunk: LongArray) {
    val steps get() = grown.size * BLOCK

    /** A copy of [count] steps. It has no signs where it reaches beyond the beginning or the end. */
    fun cut(from: Int, count: Int) = Signs(cut(grown, from, count), cut(shrunk, from, count))

    private fun cut(all: LongArray, from: Int, count: Int) = LongArray(count / BLOCK) {
        val block = from.floorDiv(BLOCK) + it
        val shift = from.mod(BLOCK) * PAIRS
        val first = all.getOrElse(block) { 0 } ushr shift
        if (shift == 0) first else first or (all.getOrElse(block + 1) { 0 } shl (Long.SIZE_BITS - shift))
    }

    /**
     * Compares some blocks of this sound, from block [from] on, with those of another one: 1 when they are the same, and
     * close to 0 when they have nothing to do with each other.
     */
    fun likeness(from: Int, other: Signs, otherFrom: Int, blocks: Int): Double {
        var same = 0
        var opposite = 0
        var mine = 0
        var theirs = 0
        for (i in 0 until blocks) {
            val g = grown[from + i]
            val s = shrunk[from + i]
            val og = other.grown[otherFrom + i]
            val os = other.shrunk[otherFrom + i]
            same += ((g and og) or (s and os)).countOneBits()
            opposite += ((g and os) or (s and og)).countOneBits()
            mine += (g or s).countOneBits()
            theirs += (og or os).countOneBits()
        }
        // Silence and steady sound have hardly any signs, and a few that agree by chance must not count for much.
        val least = blocks * BLOCK * PAIRS / 4.0
        return (same - opposite) / sqrt(max(mine.toDouble(), least) * max(theirs.toDouble(), least))
    }

    companion object {
        const val PAIRS = BANDS - 1
    }
}
