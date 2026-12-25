package com.danielpetty.accessibilitv.core.guard

import kotlin.test.Test
import kotlin.test.assertEquals

class GuardLossTest {
    /** Looks once a minute as the app does, and returns the minutes in which it tried and those in which it told. */
    private fun day(minutes: IntRange, awake: (Int) -> Boolean): Pair<List<Int>, List<Int>> {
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

    @Test
    fun `whoever switches the TV on gets a try at once, and is told again, but not while the TV sleeps`() {
        val (tried, told) = day(0..1000) { it in 300..350 || it >= 960 }
        assertEquals(listOf(0, 2, 6, 14, 30, 60), tried.take(6), "in standby it does not matter much")
        assertEquals(listOf(300, 302, 306, 314, 330), tried.filter { it in 300..350 })
        assertEquals(listOf(960, 962, 966, 974, 990), tried.filter { it >= 960 })
        assertEquals(listOf(301, 311, 321, 961, 971, 981), told)
    }
}
