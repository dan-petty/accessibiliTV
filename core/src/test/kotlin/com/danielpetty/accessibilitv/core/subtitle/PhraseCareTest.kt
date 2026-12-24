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

    private val model = FakeModel { """{"replacements":[]}""" }
    private val unhurried = FakeModel { """{"replacements":[]}""" }
    private val troubles = mutableListOf<Trouble?>()

    private fun TestScope.care(translateTo: String? = null, isReady: Boolean = true): PhraseCare {
        val care = PhraseCare(model, unhurried, translateTo) { troubles += it }
        if (isReady) {
            backgroundScope.launch { care.stayReady() }
            testScheduler.runCurrent()
        }
        return care
    }

    private fun replace(vararg pairs: Pair<String, String>) =
        pairs.joinToString(",", """{"replacements":[""", "]}") { (wrong, right) -> """{"wrong":"$wrong","right":"$right"}""" }

    @Test
    fun `a misheard name is put right and everything else stays`() = runTest {
        val care = care()
        model.answer = { replace("pick card" to "Picard") }
        assertEquals("Captain Picard, you ain't seen nothing yet.", care.improve("Captain pick card, you ain't seen nothing yet."))
    }

    @Test
    fun `most lines stay as they are`() = runTest {
        assertNull(care().improve("Where were you last night?"))
    }

    @Test
    fun `a model cannot rewrite a line`() = runTest {
        val care = care()
        val line = "I will never go back to that house again, I swear it."
        for (answer in listOf(
            replace(line to "I will gladly return to that house whenever you want me to."),
            replace("never" to "always", "back to that" to "home to my", "again I swear" to "tomorrow I promise"),
            replace("words that are not there" to "something else"),
            replace("never" to ""),
            replace("never" to "really never ever go"),
            """{"replacements":"never"}""",
            """{"replacements":["never"]}""",
            """{}""",
        )) {
            model.answer = { answer }
            assertNull(care.improve(line), answer)
        }
        model.answer = { null }
        assertNull(care.improve(line))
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
        unhurried.answer = { delay(40_000); """{"replacements":[]}""" }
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
        model.answer = { delay(5_000); replace("a" to "b") }
        repeat(3) {
            val start = currentTime
            assertNull(care.improve("This is a line."))
            assertEquals(care.deadlineMs, currentTime - start)
        }
        assertEquals(listOf(null, Trouble.TOO_SLOW), troubles)
        val start = currentTime
        assertNull(care.improve("This is a line."))
        assertEquals(start, currentTime)

        model.answer = { replace("a" to "b") }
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
        model.answer = { replace("Three." to "Free.") }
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
