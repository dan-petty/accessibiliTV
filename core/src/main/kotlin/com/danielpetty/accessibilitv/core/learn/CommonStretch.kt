package com.danielpetty.accessibilitv.core.learn

/** The steps [from] to [to] of one sound are the same as those in another one that come [shift] steps later. */
internal class CommonStretch(val from: Int, val to: Int, val shift: Int)

/**
 * Looks in [other] for the seconds right before step [until] of [mine], and then for how far the two sounds are the same
 * in both directions. Null when they have less than a few seconds in common.
 */
internal fun commonStretch(mine: Signs, until: Int, other: Signs): CommonStretch? {
    val from = until - ANCHOR
    if (from < 0) return null
    var best = 0.0
    var shift = 0
    // Only whole blocks can be compared fast. So the seconds to look for are cut in as many ways as a block has steps.
    for (early in 0 until BLOCK) {
        val anchor = mine.cut(from - early, ANCHOR)
        for (block in 0..other.grown.size - anchor.grown.size) {
            val likeness = anchor.likeness(0, other, block, anchor.grown.size)
            if (likeness > best) {
                best = likeness
                shift = block * BLOCK - (from - early)
            }
        }
    }
    if (best < ANCHOR_LIKENESS) return null
    val middle = from + ANCHOR / 2
    return CommonStretch(sameUntil(mine, other, shift, middle downTo 0), sameUntil(mine, other, shift, middle until mine.steps), shift)
        .takeIf { it.to - it.from >= SHORTEST }
}

/** The last of these [steps] up to which the two sounds are the same. */
private fun sameUntil(mine: Signs, other: Signs, shift: Int, steps: IntProgression): Int {
    var sum = 0.0
    var highest = 0.0
    var last = steps.first
    for (step in steps) {
        if (step + shift !in 0 until other.steps) break
        val g = mine.grown.at(step)
        val s = mine.shrunk.at(step)
        val og = other.grown.at(step + shift)
        val os = other.shrunk.at(step + shift)
        val same = ((g and og) or (s and os)).countOneBits()
        val opposite = ((g and os) or (s and og)).countOneBits()
        // In sounds that have nothing to do with each other as many signs are the same as opposite. The cost lets the sum
        // fall there, so that its highest point is where the common part ends.
        sum += same - opposite - COST * (same + opposite)
        if (sum > highest) {
            highest = sum
            last = step
        }
        if (sum < highest - GIVE_UP) break
    }
    return last
}

private fun LongArray.at(step: Int) = (this[step / BLOCK] ushr (step % BLOCK * Signs.PAIRS)) and 0xFFFF

/** Two and a half seconds. */
private const val ANCHOR = 100

/** Seconds that have nothing to do with each other hardly ever get above 0.15, at any place of 45 seconds. */
private const val ANCHOR_LIKENESS = 0.18
private const val COST = 0.15
private const val GIVE_UP = 150.0

/** Six seconds. Two advertisements for the same shop can have a shorter jingle in common. */
private const val SHORTEST = 240
