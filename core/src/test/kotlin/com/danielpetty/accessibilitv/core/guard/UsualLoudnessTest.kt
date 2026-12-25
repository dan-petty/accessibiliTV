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

    /** The TV may still be turned up. Whoever starts something else has to notice that soon. */
    @Test
    fun `in another app, normal voices are back within a minute`() {
        usual.newProgramme("film")
        play(420) { -6.0 }
        usual.newProgramme("news")
        play(20) { 0.0 }
        assertEquals(-3.0, usual.db, 0.1)
        play(25) { 0.0 }
        assertEquals(0.0, usual.db, 0.01)
    }

    @Test
    fun `a look at the home screen or other headphones do not change what is known about the film`() {
        usual.newProgramme("film")
        play(420) { -6.0 }
        usual.newProgramme("home")
        play(10) { -60.0 }
        usual.newProgramme("film")
        usual.newProgramme("film")
        play(20) { 0.0 }
        assertEquals(-5.4, usual.db, 0.1)
    }

    @Test
    fun `whoever turns the TV up for the next film with quiet voices is not in a hurry`() {
        usual.newProgramme("film")
        play(420) { -6.0 }
        usual.newProgramme("other film")
        play(10) { 0.0 }
        play(20) { -6.0 }
        usual.turnedUp(4.0)
        assertTrue(usual.db < -5, "${usual.db}")
        val before = usual.db
        play(10) { 0.0 }
        assertEquals(before + 0.3, usual.db, 0.1)
    }

    @Test
    fun `after two minutes, another app is like any other programme`() {
        usual.newProgramme("film")
        play(420) { -6.0 }
        usual.newProgramme("other film")
        play(120) { -6.0 }
        play(20) { 0.0 }
        assertEquals(-5.4, usual.db, 0.1)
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
        usual.newProgramme("other")
        usual.turnedUp(4.0)
        assertEquals(-0.4, usual.db, 0.1, "what was quiet is over")
    }

    @Test
    fun `it knows within seconds when normal voices are back, although it follows slowly`() {
        play(420) { -9.0 }
        assertEquals(UsualLoudness.LOWEST_DB, usual.latelyDb)
        play(30) { 0.0 }
        assertEquals(0.0, usual.latelyDb, 0.5)
        assertEquals(-5.1, usual.db, 0.1)
        play(60) { -15.0 }
        assertEquals(usual.db, usual.latelyDb, "a quiet scene")
        play(30) { 10.0 }
        assertEquals(0.0, usual.latelyDb, "loud sounds are no voices")
    }

    @Test
    fun `nothing happens when Android does not know how much louder the TV is now`() {
        play(20) { -4.0 }
        usual.turnedUp(Double.NaN)
        assertEquals(-0.4, usual.db, 0.01)
    }

    @Test
    fun `it never leaves its few decibels, whatever comes`() {
        val random = Random(1)
        repeat(100_000) {
            nowMs += random.nextLong(-1_000, 5_000)
            when (random.nextInt(20)) {
                0 -> usual.turnedUp(listOf(random.nextDouble(0.0, 60.0), Double.NaN, Double.POSITIVE_INFINITY).random(random))
                1 -> usual.newProgramme(listOf(null, "film", "news").random(random))
                else -> usual.hear(nowMs, listOf(Double.NEGATIVE_INFINITY, -200.0, -27.9, -10.0, 0.0, 30.0).random(random))
            }
            assertTrue(usual.db in UsualLoudness.LOWEST_DB..0.0, "${usual.db}")
            assertTrue(usual.latelyDb in usual.db..0.0, "${usual.latelyDb}")
        }
    }
}
