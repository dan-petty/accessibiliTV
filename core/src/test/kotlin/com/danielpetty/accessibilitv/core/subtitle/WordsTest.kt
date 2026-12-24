package com.danielpetty.accessibilitv.core.subtitle

import kotlin.test.Test
import kotlin.test.assertEquals

class WordsTest {
    @Test
    fun `what a recogniser writes small gets a capital I, and nothing that looks like the start of a sentence`() {
        assertEquals("and so I said I'm in", withCapitalI("and so i said i'm in"))
        assertEquals("it is", withCapitalI(" it  is "))
        assertEquals("", withCapitalI(""))
    }
}
