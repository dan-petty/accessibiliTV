package com.danielpetty.accessibilitv.core.subtitle

import kotlin.test.Test
import kotlin.test.assertEquals

class WordsTest {
    @Test
    fun `what a recogniser writes small gets its capital letters`() {
        assertEquals("And so I said I'm in", inSentenceCase("and so i said i'm in"))
        assertEquals("It is", inSentenceCase(" it  is "))
        assertEquals("", inSentenceCase(""))
    }
}
