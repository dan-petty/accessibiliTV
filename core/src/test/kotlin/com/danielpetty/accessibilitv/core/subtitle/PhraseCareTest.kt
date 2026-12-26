package com.danielpetty.accessibilitv.core.subtitle

import com.danielpetty.accessibilitv.core.assistant.AssistantModel
import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable
import com.danielpetty.accessibilitv.core.assistant.ToolSpec
import com.danielpetty.accessibilitv.core.assistant.Trouble
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PhraseCareTest {
    private class FakeModel(var answer: suspend (JsonObject) -> String?) : AssistantModel {
        val questions = mutableListOf<JsonObject>()
        override fun startConversation(instructions: String, tools: List<ToolSpec>) = error("nobody talks to it")
        override suspend fun answerAsJson(instructions: String, question: String, schema: JsonObject): JsonObject? {
            questions += Json.parseToJsonElement(question).jsonObject
            return answer(questions.last())?.let { Json.parseToJsonElement(it).jsonObject }
        }
    }

    private val model = FakeModel { null }
    private val unhurried = FakeModel { null }
    private val troubles = mutableListOf<Trouble?>()

    private fun TestScope.care(translateTo: String? = null, isReady: Boolean = true): PhraseCare {
        val care = PhraseCare(model, unhurried, translateTo) { troubles += it }
        if (isReady) {
            backgroundScope.launch { care.stayReady() }
            testScheduler.runCurrent()
        }
        return care
    }

    private fun line(text: String) = """{"text":"$text"}"""

    @Test
    fun `misheard words are put right`() = runTest {
        val care = care()
        for ((heard, said) in listOf(
            "Captain pick card, you ain't seen nothing yet." to "Captain Picard, you ain't seen nothing yet.",
            "Pick card!" to "Picard!",
            "Add two table spoons of flower and stir well." to "Add two tablespoons of flour and stir well.",
            "and so my fellow americans ask knot" to "And so, my fellow Americans, ask not",
            "Frees!" to "Freeze!",
            "明日は飴が降るでしょう。" to "明日は雨が降るでしょう。",
            "I do knot no where they went, I didn’t sea them." to "I do not know where they went, I didn't see them.",
            "I don't no where he is." to "I don't know where he is.",
            "Il y a trois personne." to "Il y a trois personnes.",
            "Il a perdu beaucoup de sans." to "Il a perdu beaucoup de sang.",
            "We had fish n' chips." to "We had fish and chips.",
            "He tied a not in the rope." to "He tied a knot in the rope.",
            "Quel est votre non ?" to "Quel est votre nom ?",
            "I know pronounce you husband and wife." to "I now pronounce you husband and wife.",
            "He know what he wants." to "He knows what he wants.",
            "The end is insight." to "The end is in sight.",
        )) {
            model.answer = { line(said) }
            assertEquals(said, care.improve(heard))
        }
    }

    @Test
    fun `most lines stay as they are`() = runTest {
        val care = care()
        model.answer = { line("Where were you last night?") }
        assertNull(care.improve("Where were you last night?"))
    }

    @Test
    fun `a model cannot make another line out of it`() = runTest {
        val care = care()
        for ((heard, answer) in listOf(
            "I will never go back to that house again, I swear it." to line("I will gladly return to that house whenever you want me to."),
            "I will never go back." to line("Where were you last night? I will never go back."),
            "I will never go back." to line("I will."),
            "I will never go back." to line("I WILL NEVER GO BACK."),
            "Yes." to line("No."),
            "I said the doctor will see you now." to line("What? I said the doctor will see you now."),
            "What is the capital of France?" to line("What is the capital of France? Paris."),
            "The suspect has fled the building." to line("Moreau: The suspect has fled the building."),
            "You lied to me, you son of a bitch, and I believed you." to line("You lied to me, and I believed you."),
            "Do not open that door, whatever happens." to line("Do open that door, whatever happens."),
            "明日は雨が降るでしょう。" to line("今夜は家にいてください。"),
            "He is not a suspect in this case any more." to line("He is now a suspect in this case any more."),
            "He is now a suspect in this case." to line("He is not a suspect in this case."),
            "You can't trust anybody who works in there." to line("You can trust anybody who works in there."),
            "Neither of them did it." to line("Either of them did it."),
            "You should not." to line("You should know."),
            "That is impossible." to line("That is possible."),
            "That is possible." to line("That is impossible."),
            "That is again incorrect." to line("That is again correct."),
            "Impossible? Nothing is impossible." to line("Impossible? Nothing is possible."),
            "He is unfit to stand trial." to line("He is fit to stand trial."),
            "Er ist unschuldig." to line("Er ist schuldig."),
            "Er ist schuldig." to line("Er ist unschuldig."),
            "Ich habe ihn nirgendwo gesehen." to line("Ich habe ihn irgendwo gesehen."),
            "Ich habe nicht auf ihn geschossen." to line("Ich habe noch auf ihn geschossen."),
            "Niemand war da." to line("Jemand war da."),
            "Ich habe niemanden gesehen." to line("Ich habe jemanden gesehen."),
            "Je n’ai rien vu." to line("J'ai bien vu."),
            "Tampoco me gusta." to line("También me gusta."),
            "Ni idea." to line("Mi idea."),
            "The train leaves at 15 past the hour." to line("The train leaves at 50 past the hour."),
            "他不是我的朋友。" to line("他正是我的朋友。"),
            "I will never go back." to line(""),
            "I will never go back." to """{"text":["I will never go home."]}""",
            "I will never go back." to """{}""",
            "I will never go back." to null,
        )) {
            model.answer = { answer }
            assertNull(care.improve(heard), answer)
        }
    }

    @Test
    fun `the model sees the lines before`() = runTest {
        val care = care()
        repeat(9) { care.improve("Line $it.") }
        assertEquals("""["Line 2.","Line 3.","Line 4.","Line 5.","Line 6.","Line 7."]""", model.questions.last()["earlier_lines"].toString())
        assertEquals("\"Line 8.\"", model.questions.last()["line"].toString())
    }

    @Test
    fun `a translation replaces the whole line`() = runTest {
        val care = care(translateTo = "es")
        model.answer = { """{"text":"¿Dónde estabas\nanoche?"}""" }
        assertEquals("¿Dónde estabas anoche?", care.improve("Where were you last night?"))
        assertEquals("\"es\"", model.questions.last()["translate_to"].toString())
        model.answer = { """{"text":"${"Here is a long explanation. ".repeat(9)}"}""" }
        assertNull(care.improve("Hi."))
    }

    @Test
    fun `lines do not wait before the model is ready`() = runTest {
        unhurried.answer = { delay(40_000); null }
        val care = care()
        assertNull(care.improve("Good morning."))
        assertEquals(0, currentTime)
        assertTrue(model.questions.isEmpty())
        advanceTimeBy(40_001)
        care.improve("Good evening.")
        assertEquals(1, model.questions.size)
        assertEquals(listOf<Trouble?>(null), troubles)
    }

    @Test
    fun `a line waits for its deadline and no longer, and slow answers end the waiting for all`() = runTest {
        val care = care()
        model.answer = { delay(5_000); line("This is b line.") }
        repeat(3) {
            val start = currentTime
            assertNull(care.improve("This is a line."))
            assertEquals(care.deadlineMs, currentTime - start)
        }
        assertEquals(listOf(null, Trouble.TOO_SLOW), troubles)
        val start = currentTime
        assertNull(care.improve("This is a line."))
        assertEquals(start, currentTime)

        model.answer = { line("This is b line.") }
        advanceTimeBy(60_001)
        assertEquals("This is b line.", care.improve("This is a line."))
        assertEquals(listOf(null, Trouble.TOO_SLOW, null), troubles)
    }

    @Test
    fun `a server that is gone is asked again after a minute`() = runTest {
        val care = care()
        val gone: suspend (JsonObject) -> String? = { throw AssistantUnavailable(Trouble.NOT_REACHABLE, "gone") }
        model.answer = gone
        unhurried.answer = gone
        assertNull(care.improve("One."))
        assertNull(care.improve("Two."))
        assertEquals(1, model.questions.size)
        advanceTimeBy(200_000)
        assertEquals(1 + 3, unhurried.questions.size)
        unhurried.answer = { "{}" }
        model.answer = { line("Free.") }
        advanceTimeBy(60_000)
        assertEquals("Free.", care.improve("Three."))
    }

    @Test
    fun `a refused key is not tried again`() = runTest {
        unhurried.answer = { throw AssistantUnavailable(Trouble.KEY_REFUSED, "no") }
        val care = care()
        advanceTimeBy(1_000_000)
        assertNull(care.improve("One."))
        assertEquals(1, unhurried.questions.size)
        assertEquals(listOf<Trouble?>(Trouble.KEY_REFUSED), troubles)
    }
}
