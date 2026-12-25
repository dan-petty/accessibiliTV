package com.danielpetty.accessibilitv.core.guard

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UsualLoudnessTest {
    private val usual = UsualLoudness()
    private var nowMs = 0L

    /** Plays something for that long. Its loudness, relative to normal speech, may change with the seconds. */
    private fun play(seconds: Int, db: (Int) -> Double) = repeat(seconds * 20) {
        nowMs += 50
        usual.hear(nowMs, db(it / 20))
    }

    @Test
    fun `a film with quiet voices is followed down within minutes, and a normal one after it back up`() {
        play(60) { -4.0 }
        assertEquals(-1.2, usual.db, 0.1)
        play(240) { -4.0 }
        assertEquals(-4.0, usual.db, 0.01)
        play(60) { 0.0 }
        assertEquals(-2.2, usual.db, 0.1)
        play(120) { 0.0 }
        assertEquals(0.0, usual.db, 0.01)
    }

    @Test
    fun `quiet scenes in a film with normal voices hardly matter`() {
        play(3_600) { if (it / 30 % 2 == 0) 0.0 else -15.0 }
        assertTrue(usual.db > -1, "${usual.db}")
    }

    @Test
    fun `silence says nothing`() {
        play(300) { -4.0 }
        play(3_600) { -40.0 }
        assertEquals(-4.0, usual.db, 0.01)
    }

    @Test
    fun `turning the TV up for quiet voices counts at once, as far as they are quiet`() {
        play(20) { -4.0 }
        usual.turnedUp(2.0)
        assertEquals(-2.4, usual.db, 0.1)
        usual.turnedUp(2.0)
        usual.turnedUp(2.0)
        assertEquals(-4.0, usual.db, 0.1)
    }

    @Test
    fun `turning the TV up for something else changes nothing`() {
        usual.turnedUp(4.0)
        assertEquals(0.0, usual.db, "nothing was heard yet")
        play(20) { 2.0 }
        usual.turnedUp(4.0)
        assertEquals(0.0, usual.db, "it is no quieter than usual")
        play(20) { -4.0 }
        usual.newProgramme()
        usual.turnedUp(4.0)
        assertEquals(-0.4, usual.db, 0.1, "what was quiet is over")
    }

    @Test
    fun `it never leaves its few decibels, whatever comes`() {
        val random = Random(1)
        repeat(100_000) {
            nowMs += random.nextLong(-1_000, 5_000)
            when (random.nextInt(20)) {
                0 -> usual.turnedUp(random.nextDouble(0.0, 60.0))
                1 -> usual.newProgramme()
                else -> usual.hear(nowMs, listOf(Double.NEGATIVE_INFINITY, -200.0, -27.9, -10.0, 0.0, 30.0).random(random))
            }
            assertTrue(usual.db in UsualLoudness.LOWEST_DB..0.0, "${usual.db}")
        }
    }
}
