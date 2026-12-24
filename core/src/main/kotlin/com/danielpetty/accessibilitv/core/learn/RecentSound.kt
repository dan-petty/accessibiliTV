package com.danielpetty.accessibilitv.core.learn

/**
 * The sound of the last few seconds, one channel with 16 000 samples a second, for a closer look at a loud moment. It only
 * ever exists in memory.
 */
class RecentSound(seconds: Int = 12) {
    private val ring = ShortArray(seconds * RATE)
    private var written = 0L
    private var writtenMs = 0L

    @Synchronized
    fun add(samples: ShortArray, nowMs: Long) {
        for (sample in samples) ring[(written++ % ring.size).toInt()] = sample
        writtenMs = nowMs
    }

    /** What is still there of the time between these two moments. */
    @Synchronized
    fun between(fromMs: Long, toMs: Long): ShortArray {
        val oldest = maxOf(0, written - ring.size)
        fun position(ms: Long) = (written - (writtenMs - ms) * RATE / 1000).coerceIn(oldest, written)
        val from = position(fromMs)
        return ShortArray((position(toMs) - from).toInt().coerceAtLeast(0)) { ring[((from + it) % ring.size).toInt()] }
    }

    private companion object {
        const val RATE = 16_000
    }
}
