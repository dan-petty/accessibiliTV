package com.danielpetty.accessibilitv.core.assistant

import com.danielpetty.accessibilitv.core.settings.Adjustment
import com.danielpetty.accessibilitv.core.settings.Protection
import com.danielpetty.accessibilitv.core.settings.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SupervisorTest {
    private val apps = listOf(KnownApp("YouTube", "com.google.android.youtube.tv"))

    /** Plays back prepared turns and records what it was sent. */
    private class Script(vararg turns: AssistantTurn, val fail: Exception? = null) : AssistantModel, AssistantModel.Conversation {
        private val turns = ArrayDeque(turns.toList())
        val said = mutableListOf<String>()
        val results = mutableListOf<ToolResult>()

        override fun startConversation(instructions: String, tools: List<ToolSpec>) = this
        override suspend fun answerAsJson(instructions: String, question: String, schema: JsonObject): JsonObject? = null
        override suspend fun say(text: String): AssistantTurn { said += text; return next() }
        override suspend fun returnResults(results: List<ToolResult>): AssistantTurn { this.results += results; return next() }
        private fun next() = turns.removeFirstOrNull() ?: throw fail ?: error("the script has ended")
    }

    private fun wants(name: String, input: String, id: String = "c1") =
        AssistantTurn("", listOf(ToolCall(id, name, Json.parseToJsonElement(input).jsonObject)), TurnEnd.WANTS_TOOLS)

    private fun says(text: String, end: TurnEnd = TurnEnd.DONE) = AssistantTurn(text, emptyList(), end)

    @Test
    fun `a wish becomes a change and a short reply`() = runTest {
        val model = Script(wants("set_ad_handling", """{"app":"YouTube","action":"soften","soften_db":14}"""), says("YouTube adverts are quieter now."))
        val outcome = Supervisor(model, apps).fulfil("ads on youtube are way too loud", Settings())
        assertEquals("YouTube adverts are quieter now.", outcome.reply)
        assertEquals(listOf("Advertisements in YouTube: turned down by 14 dB"), outcome.changes.map { it.inWords(Settings()) })
        assertTrue(outcome.needAgreement.isEmpty())
        assertTrue(model.results.single().content.startsWith("Done."))
        assertTrue("ads on youtube are way too loud" in model.said.single())
    }

    @Test
    fun `the model is told when its change makes no difference`() = runTest {
        val model = Script(
            wants("set_ad_handling", """{"app":"YouTube","action":"soften","soften_db":8}"""),
            wants("set_ad_handling", """{"app":"YouTube","action":"soften","soften_db":14}"""),
            says("YouTube adverts are quieter now."),
        )
        Supervisor(model, apps).fulfil("ads on youtube are way too loud", Settings())
        val said = listOf("8 dB. It was like that before, so nothing sounds different.", "14 dB.").map { "Done. Advertisements in YouTube: turned down by $it" }
        assertEquals(said, model.results.map { it.content })
    }

    @Test
    fun `a louder change waits for the person and the model is told so`() = runTest {
        val model = Script(wants("set_protection", """{"strength":"gentle","extra_care_db":null,"lift_quiet_speech_db":null}"""), says("Please confirm on the TV."))
        val outcome = Supervisor(model, apps).fulfil("I want more drama", Settings())
        assertTrue(outcome.changes.isEmpty())
        assertEquals(listOf("Protection: gentle"), outcome.needAgreement.map { it.inWords(Settings()) })
        assertTrue(model.results.single().content.startsWith("Not done yet."))
    }

    @Test
    fun `the model knows what the TV holds down further by itself`() = runTest {
        val model = Script(says("You can take that back on the Assistant page."))
        val settings = Settings(adjustments = listOf(Adjustment("com.google.android.youtube.tv", onlyAds = true, db = 3.0), Adjustment("gone", onlyAds = false, db = 2.0)))
        Supervisor(model, apps).fulfil("why is YouTube so quiet?", settings)
        assertTrue(""""held_down_further_by_itself":["YouTube, only advertisements: 3 dB","gone: 2 dB"]""" in model.said.single(), model.said.single())
    }

    @Test
    fun `the model knows when a change may do nothing in the app that played last`() = runTest {
        val model = Script(says("That helps everywhere but in Films."), says("Done."))
        val supervisor = Supervisor(model, apps)
        val trouble = "Films sends its sound past the protection. Loud sounds in this app are not held down."
        supervisor.fulfil("Explosions are too loud", Settings(), WishContext(playedLast = "Films", trouble = trouble))
        supervisor.fulfil("Explosions are too loud", Settings())
        assertTrue(""""app_that_played_last":"Films","trouble":"$trouble"""" in model.said[0], model.said[0])
        assertTrue(""""trouble":null""" in model.said[1], model.said[1])
        assertTrue("\"trouble\"" in Supervisor.INSTRUCTIONS)
    }

    @Test
    fun `nobody is told that sounds are held down while the protection is off`() = runTest {
        val off = Settings(protection = Protection(enabled = false))
        val strong = """"strength":"strong","extra_care_db":null,"lift_quiet_speech_db":null"""
        val model = Script(wants("set_protection", """{"switch_on":null,$strong}"""), wants("set_protection", """{"switch_on":true,$strong}"""), says("It is on again."))
        val outcome = Supervisor(model, apps).fulfil("Explosions are too loud", off)
        assertTrue(""""protection_on":false""" in model.said.single(), model.said.single())
        assertEquals("Done. Protection: strong. The protection is switched off, so this only counts once it is on again.", model.results[0].content)
        assertEquals("Done. The protection is switched on. Protection: strong.", model.results[1].content)
        assertTrue(off.makeSafely(outcome.changes).settings.protection.enabled)
    }

    @Test
    fun `calls in an unfinished or declined answer are not carried out`() = runTest {
        for ((end, problem) in listOf(TurnEnd.CUT_SHORT to WishProblem.INCOMPLETE_ANSWER, TurnEnd.DECLINED to WishProblem.DECLINED)) {
            val turn = wants("set_ad_handling", """{"app":null,"action":"mute","soften_db":null}""").copy(end = end)
            val outcome = Supervisor(Script(turn), apps).fulfil("mute adverts", Settings())
            assertTrue(outcome.changes.isEmpty())
            assertEquals(problem, outcome.problem)
        }
    }

    @Test
    fun `what was decided before the connection failed is kept`() = runTest {
        val model = Script(wants("set_ad_handling", """{"app":null,"action":"mute","soften_db":null}"""), fail = AssistantUnavailable(Trouble.NOT_REACHABLE, "gone"))
        val outcome = Supervisor(model, apps).fulfil("mute adverts", Settings())
        assertEquals(1, outcome.changes.size)
        assertEquals(WishProblem.NOT_REACHABLE, outcome.problem)
    }

    @Test
    fun `the person learns why the assistant could not be asked`() = runTest {
        for (trouble in Trouble.entries - Trouble.TOO_SLOW) {
            val outcome = Supervisor(Script(fail = AssistantUnavailable(trouble, "no")), apps).fulfil("mute adverts", Settings())
            assertEquals(trouble.name, outcome.problem?.name)
        }
    }

    @Test
    fun `cancelling is not mistaken for a lost connection`() = runTest {
        assertFailsWith<CancellationException> { Supervisor(Script(fail = CancellationException("stop")), apps).fulfil("x", Settings()) }
    }

    @Test
    fun `a model that never stops calling is cut off`() = runTest {
        val turns = Array(20) { wants("set_protection", """{"strength":"nonsense"}""", "c$it") }
        assertEquals(WishProblem.TOO_MANY_STEPS, Supervisor(Script(*turns), apps).fulfil("x", Settings()).problem)
    }

    @Test
    fun `a change that became a weakening in the meantime is held back`() = runTest {
        val model = Script(wants("set_ad_handling", """{"app":null,"action":"soften","soften_db":12}"""), says("Done."))
        val outcome = Supervisor(model, apps).fulfil("quieter adverts", Settings())
        val editedMeanwhile = Settings().let { it.copy(ads = it.ads.copy(softenDb = 20.0)) }
        val edit = editedMeanwhile.makeSafely(outcome.changes)
        assertEquals(editedMeanwhile, edit.settings)
        assertEquals(1, edit.needAgreement.size)
        assertEquals(12.0, Settings().makeSafely(outcome.changes).settings.ads.softenDb)
    }
}
