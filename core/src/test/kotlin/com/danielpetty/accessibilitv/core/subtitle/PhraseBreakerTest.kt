package com.danielpetty.accessibilitv.core.subtitle

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PhraseBreakerTest {
    private val breaker = PhraseBreaker(maxChars = 37, maxLines = 2)

    @Test
    fun `short text stays on one line`() {
        assertEquals(listOf(listOf("Who's there?")), breaker.blocks("Who's  there?"))
        assertEquals(emptyList(), breaker.blocks("   "))
    }

    @Test
    fun `lines break where a reader would pause`() {
        assertEquals(listOf(listOf("I told him to wait by the car,", "but he had already gone.")), breaker.blocks("I told him to wait by the car, but he had already gone."))
        assertEquals(listOf(listOf("She went back to the house", "because the lights were still on.")), breaker.blocks("She went back to the house because the lights were still on."))
    }

    @Test
    fun `no words are lost and no line is too long`() {
        val words = "a an the of to in door window, morning. suddenly extraordinarily and but because I".split(" ")
        repeat(500) { seed ->
            val random = Random(seed)
            val text = List(random.nextInt(1, 60)) { words.random(random) }.joinToString(" ")
            val blocks = breaker.blocks(text)
            assertEquals(text, blocks.flatten().joinToString(" "))
            assertTrue(blocks.all { it.size <= 2 && it.all { line -> line.length in 1..37 } }, "$blocks")
        }
    }

    @Test
    fun `a word longer than a line is cut and not dropped`() {
        val long = "x".repeat(90)
        assertEquals(long, breaker.blocks(long).flatten().joinToString(""))
    }
}
