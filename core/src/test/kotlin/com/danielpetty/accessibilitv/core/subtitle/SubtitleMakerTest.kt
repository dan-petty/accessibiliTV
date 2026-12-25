package com.danielpetty.accessibilitv.core.subtitle

import com.danielpetty.accessibilitv.core.assistant.AssistantModel
import com.danielpetty.accessibilitv.core.assistant.ToolSpec
import com.danielpetty.accessibilitv.core.settings.CaptionPace
import com.danielpetty.accessibilitv.core.settings.Subtitles
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SubtitleMakerTest {
    private class FakeEngine : SpeechEngine {
        override val revises = false
        lateinit var ears: SpeechEvents
        private var said = ""
        var answers = true
        var pauses = 0
        var isClosed = false

        override fun open(events: SpeechEvents): SpeechSession {
            ears = events
            return object : SpeechSession {
                override fun hear(samples: ShortArray) = Unit
                override fun pause() {
                    pauses++
                    if (!answers) return
                    ears.finished(said)
                    said = ""
                }

                override fun close() {
                    isClosed = true
                }
            }
        }

        fun speak(text: String) {
            said = text
            wordsOf(text).let { words -> for (n in 1..words.size) ears.heard(words.take(n).joinToString(" ")) }
        }
    }

    private class Translator(private val takesMs: Long) : AssistantModel {
        override fun startConversation(instructions: String, tools: List<ToolSpec>) = error("nobody talks to it")
        override suspend fun answerAsJson(instructions: String, question: String, schema: JsonObject): JsonObject {
            delay(takesMs)
            return buildJsonObject { put("text", "Hola a todos.") }
        }
    }

    private val engine = FakeEngine()

    private fun TestScope.maker(style: Subtitles, care: PhraseCare? = null) = SubtitleMaker(engine, style, care, backgroundScope, { currentTime })
    private fun SubtitleMaker.shown() = frame().lines.map { (it.text + " " + it.tentative).trim() }

    @Test
    fun `live words are on the screen at once`() = runTest {
        val maker = maker(Subtitles(pace = CaptionPace.LIVE))
        engine.speak("Hello there")
        assertEquals(listOf("Hello there"), maker.shown())
    }

    @Test
    fun `calm subtitles show a sentence while the speaker goes on`() = runTest {
        val maker = maker(Subtitles(pace = CaptionPace.CALM))
        engine.speak("The storm is over. Now we")
        assertEquals(listOf("The storm is over."), maker.shown())
    }

    @Test
    fun `a translation waits for the whole sentence even when live words were asked for`() = runTest {
        val care = PhraseCare(Translator(takesMs = 1_000), Translator(takesMs = 0), "es")
        backgroundScope.launch { care.stayReady() }
        testScheduler.runCurrent()
        val maker = maker(Subtitles(pace = CaptionPace.LIVE), care)
        engine.speak("Hello everybody")
        assertTrue(maker.shown().isEmpty())
        engine.ears.finished("Hello everybody.")
        testScheduler.runCurrent()
        assertTrue(maker.shown().isEmpty(), "the other language is not shown first")
        advanceTimeBy(1_001)
        assertEquals(listOf("Hola a todos."), maker.shown())
    }

    @Test
    fun `without the translator the spoken words are better than nothing`() = runTest {
        val care = PhraseCare(Translator(takesMs = 60_000), Translator(takesMs = 0), "es")
        backgroundScope.launch { care.stayReady() }
        testScheduler.runCurrent()
        val maker = maker(Subtitles(), care)
        engine.ears.finished("Hello everybody.")
        advanceTimeBy(care.deadlineMs + 1)
        assertEquals(listOf("Hello everybody."), maker.shown())
    }

    @Test
    fun `silence tells the engine that the phrase is over`() = runTest {
        val maker = maker(Subtitles())
        fun play(level: Int, ms: Long) = repeat((ms / 20).toInt()) {
            maker.hear(ShortArray(320) { i -> (if (i % 2 == 0) level else -level).toShort() })
            advanceTimeBy(20)
        }
        play(level = 3_000, ms = 1_000)
        engine.speak("Hello there")
        play(level = 0, ms = 3_000)
        assertEquals(1, engine.pauses)
    }

    @Test
    fun `half a sentence from before standby does not come on the screen hours later`() = runTest {
        for (pace in CaptionPace.entries) for (sleepsDeeply in listOf(false, true)) {
            val maker = maker(Subtitles(pace = pace))
            maker.frame()
            engine.speak("Ask not what your country can")
            maker.pause()
            // In deep sleep this app does not run at all.
            if (sleepsDeeply) advanceTimeBy(8.hours) else repeat(600) {
                maker.frame()
                advanceTimeBy(100)
            }
            repeat(200) {
                maker.hear(ShortArray(320))
                assertTrue(maker.shown().isEmpty(), "$pace: ${maker.shown()}")
                advanceTimeBy(20)
            }
        }
    }

    @Test
    fun `what a computer only answers after standby is about the evening before`() = runTest {
        for (pace in CaptionPace.entries) {
            val maker = maker(Subtitles(pace = pace))
            maker.frame()
            engine.answers = false
            engine.speak("Ask not what your country")
            maker.pause()
            advanceTimeBy(8.hours)
            assertTrue(maker.shown().isEmpty(), "$pace")
            engine.ears.heard("Ask not what your country can do for you. Ask what")
            assertTrue(maker.shown().isEmpty(), "$pace: ${maker.shown()}")
            engine.ears.finished("Ask not what your country can do for you. Ask what you can do.")
            assertTrue(maker.shown().isEmpty(), "$pace: ${maker.shown()}")
            engine.speak("Good morning.")
            engine.ears.finished("Good morning.")
            assertEquals(listOf("Good morning."), maker.shown(), "$pace")
        }
    }

    @Test
    fun `when nobody says that the old phrase is over, new words are only missing for a moment`() = runTest {
        val maker = maker(Subtitles())
        maker.frame()
        engine.answers = false
        engine.speak("Ask not what your country")
        advanceTimeBy(8.hours)
        repeat(8) {
            engine.speak("Good")
            assertTrue(maker.shown().isEmpty(), "after $it s: ${maker.shown()}")
            advanceTimeBy(1.seconds)
        }
        engine.speak("Good morning.")
        assertEquals(listOf("Good morning."), maker.shown())
    }

    @Test
    fun `sounds are only described when the person wants that`() = runTest {
        maker(Subtitles(describeSounds = false)).let { it.describe("siren"); assertTrue(it.shown().isEmpty()) }
        maker(Subtitles(describeSounds = true)).let { it.describe("siren"); assertEquals(listOf("[siren]"), it.shown()) }
    }

    @Test
    fun `the name of a sound can wait for a pause`() = runTest {
        val maker = maker(Subtitles(describeSounds = true))
        engine.speak("Somebody has to go out there and look after the others.")
        maker.describe("siren", canWaitMs = 2_000)
        assertTrue("[siren]" !in maker.shown(), "${maker.shown()}")
        advanceTimeBy(1_600)
        assertEquals("[siren]", maker.shown().last())
    }

    @Test
    fun `large text and wide writing make shorter lines`() = runTest {
        assertEquals(listOf(37, 37, 32, 28), listOf(1.0, 1.5, 1.75, 2.0).map { Subtitles(textScale = it).charsPerLine() })
        assertEquals(18, Subtitles(translateTo = "zh-Hans").charsPerLine())
        assertEquals(37, Subtitles(speechLanguage = "ja", translateTo = "de").charsPerLine())
        val maker = maker(Subtitles(textScale = 2.0))
        engine.speak("Somebody has to go out there and look")
        assertEquals(listOf("Somebody has to go out there", "and look"), maker.shown())
    }
}
