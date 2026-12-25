package com.danielpetty.accessibilitv.connect

import com.danielpetty.accessibilitv.core.assistant.OfferedModel
import com.danielpetty.accessibilitv.core.assistant.Trouble
import com.danielpetty.accessibilitv.core.settings.Assistant
import com.danielpetty.accessibilitv.core.settings.AssistantProvider
import com.danielpetty.accessibilitv.core.settings.CaptionPace
import com.danielpetty.accessibilitv.core.settings.Hub
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.Subtitles
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class HelpersTest {
    private val claude = Settings(assistant = Assistant(AssistantProvider.CLAUDE))
    private val calm = Subtitles(pace = CaptionPace.CALM)

    @Test
    fun `nobody helps before somebody has set them up`() {
        for (helpers in listOf(Helpers(Settings(), Keys("a", "b", "c", "d")), Helpers(claude, Keys(listening = "c")), Helpers(Settings(assistant = Assistant(AssistantProvider.HOME_SERVER)), Keys("a", "b", "c", "d")))) {
            assertFalse(helpers.hasAssistant)
            assertNull(helpers.assistant())
            assertNull(helpers.phraseCare {})
            assertNull(helpers.soundAnalyst())
        }
        assertNull(Helpers(Settings(hub = Hub("192.168.1.5")), Keys()).soundAnalyst(), "the TV has not been paired yet")
        assertNotNull(Helpers(Settings(hub = Hub("192.168.1.5")), Keys(listening = "c")).soundAnalyst())
        assertNotNull(Helpers(claude, Keys("a")).assistant())
    }

    @Test
    fun `lines are only touched when somebody wants that and it can be shown`() {
        fun care(subtitles: Subtitles) = Helpers(claude.copy(subtitles = subtitles), Keys("a")).phraseCare {}
        assertNull(care(Subtitles()), "live subtitles show words at once")
        assertNull(care(calm.copy(polish = false)))
        assertEquals(false, assertNotNull(care(calm)).translates)
        assertEquals(true, assertNotNull(care(Subtitles(translateTo = "es"))).translates)
    }

    @Test
    fun `the model at home gets its name, its port and its key`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            repeat(4) { server.enqueue(MockResponse(body = """{"choices":[{"finish_reason":"stop","message":{"content":"{}"}}]}""")) }
            val settings = Settings(
                subtitles = calm,
                assistant = Assistant(AssistantProvider.HOME_SERVER, model = "big"),
                hub = Hub("127.0.0.1", modelPort = server.port),
            )
            fun next() = assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))

            Helpers(settings, Keys(listening = "paired")).assistant()!!.answerAsJson("", "", JsonObject(emptyMap()))
            next().let {
                assertEquals("Bearer paired", it.headers["Authorization"])
                assertContains(it.body!!.utf8(), "\"big\"")
            }
            Helpers(settings, Keys(listening = "paired", model = "own")).assistant()!!.answerAsJson("", "", JsonObject(emptyMap()))
            assertEquals("Bearer own", next().headers["Authorization"])

            for (small in listOf("", "small")) {
                val answers = Channel<Trouble?>(1)
                val care = Helpers(settings.copy(assistant = settings.assistant.copy(captionModel = small)), Keys()).phraseCare { answers.trySend(it) }!!
                val staysReady = launch { care.stayReady() }
                assertNull(withTimeout(5.seconds) { answers.receive() })
                next().body!!.utf8().let {
                    assertContains(it, "\"${small.ifEmpty { "big" }}\"")
                    assertContains(it, "\"reasoning_effort\":\"none\"", message = "it is asked the way it will be asked later")
                }
                staysReady.cancel()
            }
        }
    }

    @Test
    fun `the models to choose from come from whoever has been chosen`() = runBlocking {
        assertEquals(emptyList(), Helpers(Settings(), Keys("a", "b", "c", "d")).offeredModels())
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse(body = """{"data":[{"id":"gemma"}]}"""))
            val settings = Settings(assistant = Assistant(AssistantProvider.HOME_SERVER, model = "gone"), hub = Hub("127.0.0.1", modelPort = server.port))
            assertEquals(listOf(OfferedModel("gemma", "gemma")), Helpers(settings, Keys(model = "own")).offeredModels())
            assertEquals("Bearer own", server.takeRequest().headers["Authorization"])
        }
    }

    @Test
    fun `the page shows the models that are really used`() {
        val offered = listOf("claude-new", ClaudeModel.DEFAULT_MODEL, ClaudeModel.QUICK_MODEL).map { OfferedModel(it, it) }
        fun inUse(assistant: Assistant) = Helpers(Settings(assistant = assistant), Keys("a")).let { it.inUse(offered)?.id to it.inUseForSubtitles(offered)?.id }
        assertEquals(ClaudeModel.DEFAULT_MODEL to ClaudeModel.QUICK_MODEL, inUse(Assistant(AssistantProvider.CLAUDE)))
        assertEquals("claude-new" to null, inUse(Assistant(AssistantProvider.CLAUDE, model = "claude-new", captionModel = "claude-gone")))
        // Without a name, a server at home takes the first one that it has.
        assertEquals("claude-new" to "claude-new", inUse(Assistant(AssistantProvider.HOME_SERVER)))
        assertEquals(ClaudeModel.QUICK_MODEL to ClaudeModel.QUICK_MODEL, inUse(Assistant(AssistantProvider.HOME_SERVER, model = ClaudeModel.QUICK_MODEL)))
    }

    @Test
    fun `keys never show up in a text by accident`() {
        val keys = Keys("one", "two", "three", "four")
        for (secret in listOf("one", "two", "three", "four")) assertFalse(secret in keys.toString())
        assertEquals(keys, keys.with())
        assertNotEquals(keys, keys.with(speech = "other"))
        assertEquals("other", keys.with(speech = "other").speech)
    }
}
