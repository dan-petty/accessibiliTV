package com.danielpetty.accessibilitv.core.learn

import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable
import com.danielpetty.accessibilitv.core.assistant.Trouble
import com.danielpetty.accessibilitv.core.guard.LoudMoment
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class SoundNamerTest {
    private val recent = RecentSound()
    private val named = mutableListOf<Pair<Long, String>>()

    /** Names each sound by its level, and remembers how long the recordings were. */
    private class Ears(val takesMs: Long = 0, val fails: (Int) -> Boolean = { false }) : SoundAnalyst {
        val lengths = mutableListOf<Int>()
        override suspend fun listen(samples: ShortArray): SoundReport {
            lengths += samples.size
            delay(takesMs)
            if (fails(lengths.size)) throw AssistantUnavailable(Trouble.NOT_REACHABLE, "gone")
            return SoundReport(listOf(HeardSound("Sound ${samples.max()}", 0.9)), "")
        }
    }

    private fun moment(at: Long, durationMs: Long = 1_000) = LoudMoment(at, "films", loudDb = 15.0, leftDb = 3.0, durationMs = durationMs)

    /** Plays sound that has the level [level] gives for each moment. */
    private fun TestScope.play(level: (Long) -> Int) = backgroundScope.launch {
        while (true) {
            recent.add(ShortArray(320) { level(currentTime).toShort() }, currentTime + 20)
            delay(20)
        }
    }

    private fun TestScope.nameWith(ears: SoundAnalyst) = MutableSharedFlow<LoudMoment>(extraBufferCapacity = 8).also { moments ->
        backgroundScope.launch { SoundNamer(ears, recent) { moment, what -> named += moment.at to what }.name(moments) }
        runCurrent()
    }

    @Test
    fun `it listens to the moment and a little around it`() = runTest {
        val ears = Ears()
        play { if (it in 5_000 until 6_000) 9_000 else 200 }
        val moments = nameWith(ears)
        delay(6_100)
        moments.emit(moment(5_000))
        delay(1_000)
        assertEquals(listOf(5_000L to "sound 9000"), named)
        assertEquals(listOf(2 * 16_000), ears.lengths)
    }

    @Test
    fun `long moments are cut and silence is not sent at all`() = runTest {
        val ears = Ears()
        play { if (it < 20_000) 9_000 else 0 }
        val moments = nameWith(ears)
        delay(12_000)
        moments.emit(moment(500, durationMs = 11_500))
        delay(20_000)
        moments.emit(moment(30_000))
        delay(5_000)
        assertEquals(listOf(500L), named.map { it.first })
        assertEquals(listOf(10 * 16_000), ears.lengths)
    }

    @Test
    fun `an analyst that is too slow leaves out the oldest, and one accident is not the end`() = runTest {
        val ears = Ears(takesMs = 60_000, fails = { it == 1 })
        play { 9_000 }
        val moments = nameWith(ears)
        delay(2_000)
        repeat(8) {
            moments.emit(moment(currentTime - 1_000))
            delay(2_000)
        }
        delay(600_000)
        assertEquals(listOf(9_000L, 11_000L, 13_000L, 15_000L), named.map { it.first })
    }
}
