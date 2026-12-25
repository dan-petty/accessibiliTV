package com.danielpetty.accessibilitv.core.guard

import kotlin.test.Test
import kotlin.test.assertEquals

class GuardLossTest {
    /** Looks once a minute as the app does, and returns the minutes in which it tried and those in which it told. */
    private fun day(minutes: Iterable<Int>, awake: (Int) -> Boolean): Pair<List<Int>, List<Int>> {
        var loss = GuardLoss()
        val tried = mutableListOf<Int>()
        val told = mutableListOf<Int>()
        for (minute in minutes) {
            val nowMs = minute * 60_000L
            if (loss.isTimeToTell(nowMs, awake(minute))) {
                told += minute
                loss = loss.told(nowMs)
            }
            if (loss.isTimeToTry(nowMs, awake(minute))) {
                tried += minute
                loss = loss.tried(nowMs, awake(minute))
            }
        }
        return tried to told
    }

    @Test
    fun `the tries get rarer, and three messages have to do`() {
        val (tried, told) = day(0..150) { true }
        assertEquals(listOf(0, 2, 6, 14, 30, 60, 90, 120, 150), tried)
        assertEquals(listOf(1, 11, 21), told, "the first one comes when the first try had a minute to work")
    }

    /** Two looks can follow each other closely, and a slow TV needs half a minute to start the guard. */
    @Test
    fun `nobody is told while a try may still work`() {
        val loss = GuardLoss().tried(100_000, awake = true)
        assertEquals(listOf(false, false, true), listOf(100_000L, 125_000L, 160_000L).map { loss.isTimeToTell(it, awake = true) })
    }

    /** Such a TV makes no try while it sleeps, so nothing starts over when it wakes up. */
    @Test
    fun `on a TV whose clockwork stops in standby, somebody is told on the next evening too`() {
        val evening = 3 * 60
        val (_, told) = day((0..evening) + (1440..1440 + evening)) { true }
        assertEquals(listOf(1, 11, 21, 1440), told)
    }

    @Test
    fun `whoever switches the TV on gets a try at once, and is told again, but not while the TV sleeps`() {
        val (tried, told) = day(0..1000) { it in 300..350 || it >= 960 }
        assertEquals(listOf(0, 2, 6, 14, 30, 60), tried.take(6), "in standby it does not matter much")
        assertEquals(listOf(300, 302, 306, 314, 330), tried.filter { it in 300..350 })
        assertEquals(listOf(960, 962, 966, 974, 990), tried.filter { it >= 960 })
        assertEquals(listOf(301, 311, 321, 961, 971, 981), told)
    }
}
