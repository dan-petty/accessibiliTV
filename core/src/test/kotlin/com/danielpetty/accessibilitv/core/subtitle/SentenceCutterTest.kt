package com.danielpetty.accessibilitv.core.subtitle

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SentenceCutterTest {
    private class Notes : SpeechEvents {
        val finished = mutableListOf<String>()
        var open = ""
        override fun heard(phrase: String) {
            open = phrase
        }

        override fun finished(phrase: String) {
            finished += phrase
            open = ""
        }

        override fun stateChanged(state: SpeechState) = Unit
    }

    private val notes = Notes()
    private val cutter = SentenceCutter(notes)

    /** Reports the text word by word, as an engine does. */
    private fun speak(text: String) = wordsOf(text).let { words -> for (n in 1..words.size) cutter.heard(words.take(n).joinToString(" ")) }

    @Test
    fun `a sentence is finished as soon as the next one is under way`() {
        speak("Where were you? I looked everywhere")
        assertEquals(listOf("Where were you?"), notes.finished)
        assertEquals("I looked everywhere", notes.open)
        cutter.finished("Where were you? I looked everywhere for you.")
        assertEquals(listOf("Where were you?", "I looked everywhere for you."), notes.finished)
    }

    @Test
    fun `titles and initials end no sentence`() {
        speak("I asked Mr. Smith and J. Jones about it")
        assertEquals(emptyList(), notes.finished)
    }

    @Test
    fun `speech without any punctuation is cut before it gets too long`() {
        val words = List(50) { "word$it" }
        speak(words.joinToString(" "))
        assertTrue(notes.finished.all { wordsOf(it).size == 16 } && notes.finished.size == 3, "${notes.finished}")
        cutter.finished(words.joinToString(" "))
        assertEquals(words, notes.finished.flatMap(::wordsOf))
    }

    @Test
    fun `a long sentence is cut at a comma`() {
        speak("When the train finally pulled into the station that evening, nobody was left on the platform to see it arrive")
        assertEquals("When the train finally pulled into the station that evening,", notes.finished.first())
    }

    @Test
    fun `nothing is lost or repeated when the next phrase begins`() {
        speak("One two three. Four five")
        cutter.finished("One two three. Four five")
        speak("One two three. Four five")
        cutter.finished("One two three. Four five")
        assertEquals(listOf("One two three.", "Four five", "One two three.", "Four five"), notes.finished)
    }

    /** Engines change their minds about words they have reported. Whatever happens, the last version comes out almost word for word. */
    @Test
    fun `an engine that revises still ends up with every word`() {
        repeat(300) { seed ->
            val notes = Notes()
            val cutter = SentenceCutter(notes)
            val random = Random(seed)
            val said = List(random.nextInt(5, 60)) { "w$it" + if (random.nextInt(8) == 0) "." else "" }
            for (n in 1..said.size) {
                val unsure = said.take(n).mapIndexed { i, word -> if (i >= n - 2 && random.nextInt(3) == 0) "x$word" else word }
                cutter.heard(unsure.joinToString(" "))
            }
            cutter.finished(said.joinToString(" "))
            val shown = notes.finished.flatMap(::wordsOf)
            assertTrue(edits(shown, said, ::sameWord) <= 1 + said.size / 10, "seed $seed: $said became $shown")
        }
    }
}
