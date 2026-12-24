package com.danielpetty.accessibilitv.core.subtitle

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class LanguagesTest {
    @Test
    fun `the list is in order, and every tag means what its name says`() {
        assertEquals(LANGUAGES.map { it.name }.sorted(), LANGUAGES.map { it.name })
        assertEquals(LANGUAGES.size, LANGUAGES.map { it.tag }.toSet().size)
        for (language in LANGUAGES) {
            val known = Locale.forLanguageTag(language.tag).getDisplayLanguage(Locale.ENGLISH)
            assertEquals(language.name.substringBefore(" ("), known.removeSuffix(" Bokmål"))
        }
    }

    @Test
    fun `a language that is not on the list has a name too`() {
        assertEquals("German", languageName("de-de"))
        assertEquals("Greek", languageName("el"))
        assertEquals("???", languageName("???"))
    }
}
