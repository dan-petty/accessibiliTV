package com.danielpetty.accessibilitv.core.learn

import com.danielpetty.accessibilitv.core.guard.Learned
import com.danielpetty.accessibilitv.core.guard.Meter
import java.io.File

/**
 * Knows sounds that come again, such as advertisements, jingles and theme tunes, by their first seconds, and says when they
 * are about to be loud.
 *
 * [hear], [expectedDb] and [status] are for the thread of the guard. They only hand over and look up, so the guard never
 * waits. Everything else happens in [work], which another thread calls again and again. If anything goes wrong there,
 * learning ends and the guard goes on as if there were none.
 */
class LearnedResponse(
    private val folder: File,
    /** Sounds that were not heard for this many days are forgotten. */
    private val keepDays: Int,
    /** Today, counted in days from 1970. */
    private val today: () -> Long = { System.currentTimeMillis() / 86_400_000 },
    /** Called on the thread that works, with a line for the log. */
    private val trouble: (String, Throwable) -> Unit,
) {
    private class Snapshot {
        val samples = ByteArray(Meter.SNAPSHOT)
        var sampleRate = 0.0
        var atMs = 0L
        var loudDb = 0.0
    }

    // Handed over from one thread to the other. The guard counts up what it has heard, and the other thread what is done.
    private val snapshots = Array(MOST_WAITING) { Snapshot() }

    @Volatile
    private var heard = 0L

    @Volatile
    private var done = 0L

    @Volatile
    private var airings = emptyList<Airing>()

    @Volatile
    private var over = false

    /** Null once something has gone wrong. */
    @Volatile
    var status: Learned? = Learned()
        private set

    // Only for the thread that works.
    private var listener: Listener? = null

    /** Takes in what the meter shows right now. [loudDb] is the last half second ahead of the guard, relative to normal speech. */
    fun hear(nowMs: Long, loudDb: Double, meter: Meter) {
        if (over || heard - done == MOST_WAITING.toLong()) return
        val next = snapshots[(heard % MOST_WAITING).toInt()]
        next.sampleRate = meter.snapshot(next.samples) ?: return
        next.atMs = nowMs
        next.loudDb = loudDb
        heard++
    }

    /** How loud it is about to be, relative to normal speech. Null when nothing is known about that, or not enough yet. */
    fun expectedDb(nowMs: Long): Double? =
        if (heard - done > LATE) null else airings.mapNotNull { it.expectedDb(nowMs) }.maxOrNull()

    /** Does whatever there is to do. */
    fun work() {
        if (over) return
        try {
            val listener = listener ?: Listener(KnownSounds(folder, keepDays, today, trouble)).also { listener = it }
            while (done < heard) {
                if (heard - done > LATE) {
                    listener.startOver()
                    done = heard
                } else {
                    listener.listen(snapshots[(done % MOST_WAITING).toInt()])
                    done++
                }
            }
            listener.surprises.compare()
            val sum = listener.sounds.sumUp()
            status = sum
            airings = if (sum.acts) listener.airings.now else emptyList()
        } catch (e: Throwable) {
            // Not even a lack of memory in here may take the guard down.
            over = true
            airings = emptyList()
            status = null
            listener = null
            trouble("Learning ends until the guard starts again", e)
        }
    }

    private inner class Listener(val sounds: KnownSounds) {
        private val trace = SoundTrace()
        val airings = Airings(trace, sounds)
        val surprises = Surprises(trace, sounds, today)
        private var bands = BandLevels(48_000.0)
        private var lastMs = 0L

        fun listen(new: Snapshot) {
            if (new.sampleRate != bands.sampleRate) bands = BandLevels(new.sampleRate)
            if (new.atMs - lastMs > LONGEST_GAP_MS) startOver()
            lastMs = new.atMs
            trace.add(new.atMs, bands.of(new.samples), new.loudDb, onStep = airings::recognise)
            airings.follow(new.atMs, new.loudDb)
            surprises.hear(new.atMs, new.loudDb, expected = airings.now.any { it.expectedDb(new.atMs) != null })
        }

        fun startOver() {
            surprises.startOver()
            airings.clear()
            trace.clear()
        }
    }

    private companion object {
        /** In ticks of the guard: a little more than one and a half seconds, and one second. */
        const val MOST_WAITING = 32
        const val LATE = 20
        const val LONGEST_GAP_MS = 250L
    }
}
