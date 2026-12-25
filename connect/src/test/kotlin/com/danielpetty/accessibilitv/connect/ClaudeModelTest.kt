package com.danielpetty.accessibilitv.connect

import com.danielpetty.accessibilitv.core.assistant.AssistantTurn
import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable
import com.danielpetty.accessibilitv.core.assistant.OfferedModel
import com.danielpetty.accessibilitv.core.assistant.ToolCall
import com.danielpetty.accessibilitv.core.assistant.ToolResult
import com.danielpetty.accessibilitv.core.assistant.ToolSpec
import com.danielpetty.accessibilitv.core.assistant.Trouble
import com.danielpetty.accessibilitv.core.assistant.TurnEnd
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.Headers.Companion.headersOf
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class ClaudeModelTest {
    private val server = MockWebServer().apply { start() }

    @AfterTest
    fun stopServer() = server.close()

    private fun claude(model: String = "", care: Care = Care.NORMAL, key: String = "test-key") =
        ClaudeModel(key, model, care, server.url("/").toString())

    private val softenAds = ToolSpec(
        name = "soften_advertisements",
        description = "Turns advertisements down.",
        inputSchema = json(
            """
            {
              "type": "object",
              "properties": {
                "soften_db": {"type": ["number", "null"], "description": "How much, in dB. From 0 to 40."},
                "action": {"anyOf": [{"type": "string", "enum": ["mute", "soften"]}, {"type": "null"}], "description": "What to do."}
              },
              "required": ["soften_db", "action"],
              "additionalProperties": false
            }
            """,
        ),
    )

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun answer(content: String, stopReason: String? = "end_turn") = MockResponse(
        headers = headersOf("Content-Type", "application/json"),
        body = """
            {
              "id": "msg_1", "type": "message", "role": "assistant", "model": "claude-opus-5-6", "content": $content,
              "stop_reason": ${stopReason?.let { "\"$it\"" }}, "stop_sequence": null, "usage": {"input_tokens": 10, "output_tokens": 5}
            }
        """,
    )

    private fun says(text: String, stopReason: String? = "end_turn") =
        answer("""[{"type": "text", "text": ${Json.encodeToString(text)}, "citations": null}]""", stopReason)

    private fun failure(status: Int, vararg headers: String) = MockResponse(
        code = status,
        headers = headersOf("Content-Type", "application/json", *headers),
        body = """{"type": "error", "error": {"type": "some_error", "message": "The reason for status $status."}, "request_id": "req_1"}""",
    )

    private fun nextRequest(): JsonObject = json(server.takeRequest().body!!.utf8())

    private suspend fun ClaudeModel.hear(text: String = "Hello"): AssistantTurn = startConversation("Be kind.", emptyList()).say(text)

    private suspend fun troubleOf(model: ClaudeModel): Trouble = assertFailsWith<AssistantUnavailable> { model.hear() }.trouble

    @Test
    fun `a wish goes out with the instructions and strict functions`() = runTest {
        server.enqueue(says("Done."))
        claude().startConversation("You adjust a TV.", listOf(softenAds)).say("Softer adverts, please.")

        val request = server.takeRequest()
        assertEquals("/v1/messages", request.target)
        assertEquals("Bearer test-key", request.headers["Authorization"])
        assertEquals(
            json(
                """
                {
                  "model": "claude-opus-5-6",
                  "max_tokens": 8000,
                  "system": "You adjust a TV.",
                  "messages": [{"role": "user", "content": "Softer adverts, please."}],
                  "tools": [{
                    "name": "soften_advertisements",
                    "description": "Turns advertisements down.",
                    "strict": true,
                    "input_schema": ${softenAds.inputSchema}
                  }],
                  "output_config": {"effort": "medium"},
                  "fallbacks": "default"
                }
                """,
            ),
            json(request.body!!.utf8()),
        )
    }

    @Test
    fun `no more functions are strict than every Claude model accepts`() = runTest {
        server.enqueue(says("Done."))
        // Each of them has two fields of more than one type, and all strict functions together may have sixteen.
        claude().startConversation("", List(9) { softenAds.copy(name = "function_$it") }).say("Hello")
        val strict = nextRequest().getValue("tools").jsonArray.map { it.jsonObject.getValue("strict").jsonPrimitive.boolean }
        assertEquals(List(8) { true } + false, strict)
    }

    @Test
    fun `quick work goes to a small model that thinks little`() = runTest {
        server.enqueue(says("Done."))
        claude(care = Care.QUICK).hear()
        val request = server.takeRequest()
        val body = json(request.body!!.utf8())
        assertEquals("claude-haiku-5-5", body.getValue("model").jsonPrimitive.content)
        assertEquals(json("""{"effort": "low"}"""), body.getValue("output_config").jsonObject)
        assertEquals("10", request.headers["X-Stainless-Timeout"], "the seconds after which the SDK gives up")
    }

    @Test
    fun `another model may step in only where Anthropic offers that`() = runTest {
        val offered = listOf(
            "claude-fable-5", "claude-fable-5-1", "claude-fable-5-2", "claude-opus-5", "claude-opus-5-5", "claude-opus-5-6",
            "claude-sonnet-5-5", "claude-sonnet-5-6",
        )
        val notOffered = listOf("claude-haiku-5-5", "claude-sonnet-5", "claude-opus-4-8", "claude-opus-5-7", "some-new-model")
        for (model in offered + notOffered) {
            server.enqueue(says("Done."))
            claude(model).hear()
            val request = server.takeRequest()
            val body = json(request.body!!.utf8())
            assertEquals(model, body.getValue("model").jsonPrimitive.content)
            assertEquals(if (model in offered) "default" else null, body["fallbacks"]?.jsonPrimitive?.content, model)
            assertEquals(if (model in offered) "server-side-fallback-2026-07-01" else null, request.headers["anthropic-beta"], model)
        }
    }

    @Test
    fun `an answer goes back unchanged, followed by the results`() = runTest {
        val content = """
            [
              {"type": "fallback", "from": {"model": "claude-opus-5-6"}, "to": {"model": "claude-opus-4-8"}, "trigger": {"type": "refusal"}},
              {"type": "thinking", "thinking": "", "signature": "EqQBCkgIARABGAIiQL8=", "added_later": {"depth": [1, 2.5, null]}},
              {"type": "redacted_thinking", "data": "EmwKAhgBEgy3va3="},
              {"type": "added_later", "payload": {"any": ["thing", true]}},
              {"type": "text", "text": "One moment.", "citations": null, "added_later": 7},
              {
                "type": "tool_use", "id": "toolu_1", "name": "soften_advertisements", "input": {"soften_db": 6, "action": null},
                "caller": {"type": "direct"}
              },
              {"type": "tool_use", "id": "toolu_2", "name": "soften_advertisements", "input": {"soften_db": 99.5, "action": "soften"}}
            ]
        """
        server.enqueue(answer(content, "tool_use"))
        server.enqueue(says("Adverts are softer now."))
        val conversation = claude().startConversation("You adjust a TV.", listOf(softenAds))

        val first = conversation.say("Softer adverts, please.")
        assertEquals(TurnEnd.WANTS_TOOLS, first.end)
        assertEquals("One moment.", first.text)
        val results = listOf(ToolResult("toolu_1", "Done."), ToolResult("toolu_2", "At most 40.", isError = true))
        assertEquals(AssistantTurn("Adverts are softer now.", emptyList(), TurnEnd.DONE), conversation.returnResults(results))

        val before = nextRequest()
        val after = nextRequest()
        assertEquals(before - "messages", after - "messages")
        assertEquals(
            Json.parseToJsonElement(
                """
                [
                  {"role": "user", "content": "Softer adverts, please."},
                  {"role": "assistant", "content": $content},
                  {"role": "user", "content": [
                    {"type": "tool_result", "tool_use_id": "toolu_1", "content": "Done.", "is_error": false},
                    {"type": "tool_result", "tool_use_id": "toolu_2", "content": "At most 40.", "is_error": true}
                  ]}
                ]
                """,
            ),
            after.getValue("messages"),
        )
    }

    @Test
    fun `a question that failed can be asked again and is told only once`() = runTest {
        val conversation = claude(care = Care.QUICK).startConversation("", listOf(softenAds))
        server.enqueue(failure(500))
        assertFailsWith<AssistantUnavailable> { conversation.say("Hello") }
        server.enqueue(answer("""[{"type": "tool_use", "id": "toolu_1", "name": "soften_advertisements", "input": {}}]""", "tool_use"))
        conversation.say("Hello")

        val results = listOf(ToolResult("toolu_1", "Done."))
        server.enqueue(failure(500))
        assertFailsWith<AssistantUnavailable> { conversation.returnResults(results) }
        server.enqueue(says("Adverts are softer now."))
        conversation.returnResults(results)

        val messages = List(4) { nextRequest() }.last().getValue("messages").jsonArray
        assertEquals(listOf("user", "assistant", "user"), messages.map { it.jsonObject.getValue("role").jsonPrimitive.content })
    }

    @Test
    fun `text and calls are read with every kind of value`() = runTest {
        val input = """
            {
              "whole": 6, "fraction": 2.5, "negative": -3, "big": 12345678901, "off": false, "nothing": null,
              "nested": {"list": [1, "a", {"b": null}]}
            }
        """
        server.enqueue(
            answer(
                """
                [
                  {"type": "text", "text": "First.", "citations": null},
                  {"type": "tool_use", "id": "toolu_1", "name": "one", "input": $input},
                  {"type": "text", "text": "Second.", "citations": null},
                  {"type": "tool_use", "id": "toolu_2", "name": "two", "input": {}}
                ]
                """,
                "tool_use",
            ),
        )
        val calls = listOf(ToolCall("toolu_1", "one", json(input)), ToolCall("toolu_2", "two", JsonObject(emptyMap())))
        assertEquals(AssistantTurn("First.\nSecond.", calls, TurnEnd.WANTS_TOOLS), claude().hear())
    }

    @Test
    fun `only a finished answer counts as one`() = runTest {
        val ends = mapOf(
            "end_turn" to TurnEnd.DONE,
            "tool_use" to TurnEnd.WANTS_TOOLS,
            "max_tokens" to TurnEnd.CUT_SHORT,
            "model_context_window_exceeded" to TurnEnd.CUT_SHORT,
            "schema_enforcement_failed" to TurnEnd.CUT_SHORT,
            "added_later" to TurnEnd.CUT_SHORT,
            null to TurnEnd.CUT_SHORT,
            "refusal" to TurnEnd.DECLINED,
        )
        for ((reason, end) in ends) {
            server.enqueue(says("Hello.", reason))
            assertEquals(AssistantTurn("Hello.", emptyList(), end), claude().hear(), "$reason")
        }
        server.enqueue(answer("[]", "refusal"))
        assertEquals(AssistantTurn("", emptyList(), TurnEnd.DECLINED), claude().hear())
    }

    @Test
    fun `an answer as JSON is asked for with the schema`() = runTest {
        val schema = json(
            """
            {
              "type": "object",
              "properties": {"line": {"type": "string"}, "sure": {"type": "number", "enum": [0, 0.5, 1]}},
              "required": ["line", "sure"],
              "additionalProperties": false
            }
            """,
        )
        server.enqueue(says("""{"line": "Good evening.", "sure": 0.5}"""))
        val answer = claude().answerAsJson("You repair subtitles.", "What now?", schema)
        assertEquals(json("""{"line": "Good evening.", "sure": 0.5}"""), answer)
        assertEquals(
            json(
                """
                {
                  "model": "claude-opus-5-6",
                  "max_tokens": 8000,
                  "system": "You repair subtitles.",
                  "messages": [{"role": "user", "content": "What now?"}],
                  "output_config": {"effort": "medium", "format": {"type": "json_schema", "schema": $schema}},
                  "fallbacks": "default"
                }
                """,
            ),
            nextRequest(),
        )
    }

    @Test
    fun `the JSON is in the last piece of text`() = runTest {
        server.enqueue(
            answer(
                """
                [
                  {"type": "thinking", "thinking": "", "signature": "EqQB"},
                  {"type": "text", "text": "Here it is.", "citations": null},
                  {"type": "text", "text": "{\"line\": \"Good evening.\"}", "citations": null}
                ]
                """,
            ),
        )
        assertEquals(json("""{"line": "Good evening."}"""), claude().answerAsJson("", "?", softenAds.inputSchema))
    }

    @Test
    fun `an unfinished or unreadable answer as JSON is no answer`() = runTest {
        for (reason in listOf("max_tokens", "refusal", "schema_enforcement_failed", "tool_use", "added_later", null)) {
            server.enqueue(says("""{"line": "Good evening."}""", reason))
            assertNull(claude().answerAsJson("", "?", softenAds.inputSchema), "$reason")
        }
        for (text in listOf("""{"line": "Good""", """{"line": Good}""", """["Good evening."]""", "Good evening.", "null", "")) {
            server.enqueue(says(text))
            assertNull(claude().answerAsJson("", "?", softenAds.inputSchema), text)
        }
        server.enqueue(answer("[]"))
        assertNull(claude().answerAsJson("", "?", softenAds.inputSchema))
    }

    @Test
    fun `each kind of failure is told apart`() = runTest {
        val troubles = mapOf(
            401 to Trouble.KEY_REFUSED, 403 to Trouble.KEY_REFUSED,
            402 to Trouble.LIMIT_REACHED, 429 to Trouble.LIMIT_REACHED, 529 to Trouble.LIMIT_REACHED,
            400 to Trouble.REQUEST_REFUSED, 404 to Trouble.REQUEST_REFUSED, 413 to Trouble.REQUEST_REFUSED,
            500 to Trouble.NOT_REACHABLE, 504 to Trouble.NOT_REACHABLE,
        )
        for ((status, trouble) in troubles) {
            server.enqueue(failure(status))
            val problem = assertFailsWith<AssistantUnavailable>("$status") { claude(care = Care.QUICK).hear() }
            assertEquals(trouble, problem.trouble, "$status")
            assertContains(problem.message.orEmpty(), "The reason for status $status.")
        }
        assertEquals(troubles.size, server.requestCount, "quick work is never tried twice")
    }

    @Test
    fun `a missing or broken connection means that Claude is not reachable`() = runTest {
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        assertEquals(Trouble.NOT_REACHABLE, troubleOf(claude(care = Care.QUICK)))
        server.enqueue(says("Hello.").newBuilder().onResponseBody(SocketEffect.CloseSocket()).build())
        assertEquals(Trouble.NOT_REACHABLE, troubleOf(claude(care = Care.QUICK)))
        server.close()
        assertEquals(Trouble.NOT_REACHABLE, troubleOf(claude(care = Care.QUICK)))
    }

    @Test
    fun `something else that answers in place of Claude is not Claude`() = runTest {
        val pages = listOf(
            "<html>Welcome to our hotel. Please sign in.</html>",
            """{"status": "ok"}""",
            """{"content": "Welcome"}""",
            """{"content": [{"type": "text", "body": "Welcome"}]}""",
        )
        for (page in pages) {
            server.enqueue(MockResponse(body = page))
            assertEquals(Trouble.NOT_REACHABLE, troubleOf(claude(care = Care.QUICK)), page)
        }
    }

    @Test
    fun `a wish is tried again when the service is busy or the connection breaks`() = runTest {
        server.enqueue(failure(529))
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        server.enqueue(says("Hello."))
        assertEquals("Hello.", claude().hear().text)
        assertEquals(3, server.requestCount)

        repeat(3) { server.enqueue(failure(500)) }
        assertEquals(Trouble.NOT_REACHABLE, troubleOf(claude()))
        assertEquals(6, server.requestCount)
    }

    @Test
    fun `a wish is not tried again when that cannot help`() = runTest {
        server.enqueue(failure(401))
        assertEquals(Trouble.KEY_REFUSED, troubleOf(claude()))
        server.enqueue(failure(400))
        assertEquals(Trouble.REQUEST_REFUSED, troubleOf(claude()))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `a wish that took too long is not sent again, because each time costs money`() = runTest {
        repeat(3) { server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build()) }
        assertEquals(Trouble.TOO_SLOW, troubleOf(ClaudeModel("test-key", baseUrl = server.url("/").toString(), patience = Duration.ofMillis(300))))
        assertEquals(1, server.requestCount)
        // The SDK says so when it has one. It could end first now and then, and the wish would be sent again.
        assertNull(server.takeRequest().headers["X-Stainless-Read-Timeout"], "there is no second clock")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `nobody waits for a limit that lasts for hours`() = runTest {
        repeat(3) { server.enqueue(failure(429, "Retry-After", "86400")) }
        assertEquals(Trouble.LIMIT_REACHED, troubleOf(claude()))
        assertEquals(4_000, currentTime, "milliseconds between the three attempts")
    }

    @Test
    fun `the models to choose from are those that can do what is asked here`() = runTest {
        fun support(yes: Boolean) = """{"supported": $yes}"""
        fun model(name: String, effort: Boolean = true, json: Boolean = true, lifecycle: String = "active") = """
            {
              "type": "model", "id": "claude-$name", "display_name": "Claude $name", "created_at": "2026-12-01T00:00:00Z", "lifecycle": "$lifecycle",
              "capabilities": {
                "structured_outputs": ${support(json)},
                "effort": {"supported": $effort, "low": ${support(effort)}, "medium": ${support(effort)}, "high": ${support(effort)}, "max": ${support(effort)}}
              }
            }
        """
        val models = listOf(model("new"), model("old", effort = false), model("plain", json = false), model("leaving", lifecycle = "deprecated"), model("small"))
        val unknown = """{"type": "model", "id": "claude-next", "display_name": "Claude next", "created_at": "2027-01-01T00:00:00Z", "capabilities": null}"""
        server.enqueue(MockResponse(headers = headersOf("Content-Type", "application/json"), body = """{"data": [${(models + unknown).joinToString()}], "has_more": false, "first_id": "claude-new", "last_id": "claude-next"}"""))

        assertEquals(listOf(OfferedModel("claude-new", "Claude new"), OfferedModel("claude-small", "Claude small"), OfferedModel("claude-next", "Claude next")), claude().offered())
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/v1/models", request.target.substringBefore('?'))
    }

    @Test
    fun `asking for the models shows whether the key works`() = runTest {
        server.enqueue(failure(401))
        assertEquals(Trouble.KEY_REFUSED, assertFailsWith<AssistantUnavailable> { claude().offered() }.trouble)
        assertEquals(Trouble.KEY_REFUSED, assertFailsWith<AssistantUnavailable> { claude(key = "kéy").offered() }.trouble)
        server.enqueue(MockResponse(headers = headersOf("Content-Type", "text/html"), body = "<html>Sign in to the hotel</html>"))
        assertEquals(Trouble.NOT_REACHABLE, assertFailsWith<AssistantUnavailable> { claude().offered() }.trouble)
        server.close()
        assertEquals(Trouble.NOT_REACHABLE, assertFailsWith<AssistantUnavailable> { claude().offered() }.trouble)
    }

    @Test
    fun `spaces around a pasted key or model name do no harm`() = runTest {
        server.enqueue(says("Hello."))
        claude(model = " claude-sonnet-5-6\n", key = " test-key\n").hear()
        val request = server.takeRequest()
        assertEquals("Bearer test-key", request.headers["Authorization"])
        assertEquals("claude-sonnet-5-6", json(request.body!!.utf8()).getValue("model").jsonPrimitive.content)
    }

    @Test
    fun `a key that cannot be sent is a refused key`() = runTest {
        for (key in listOf("test\nkey", "test–key")) assertEquals(Trouble.KEY_REFUSED, troubleOf(claude(key = key)), key)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `giving up on a question ends the connection at once`() = runBlocking {
        val partOfAnAnswer = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 1000\r\n\r\n{"
        for (sent in listOf("", partOfAnAnswer)) {
            ServerThatNeverFinishes(sent).use { slow ->
                var thrown: Throwable? = null
                val question = launch(Dispatchers.Default) {
                    try {
                        ClaudeModel("test-key", baseUrl = "http://127.0.0.1:${slow.port}").hear()
                    } catch (e: Throwable) {
                        thrown = e
                        throw e
                    }
                }
                withTimeout(30.seconds) {
                    slow.asked.await()
                    question.cancelAndJoin()
                    slow.leftAlone.await()
                }
                assertIs<CancellationException>(thrown)
            }
        }
    }
}

/** Takes one question, sends [sent] and never finishes its answer. */
internal class ServerThatNeverFinishes(sent: String) : AutoCloseable {
    private val door = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val port: Int = door.localPort

    /** Completes when a question has begun to arrive. */
    val asked = CompletableDeferred<Unit>()

    /** Completes when the other side has closed the connection. */
    val leftAlone = CompletableDeferred<Unit>()

    init {
        thread(isDaemon = true) {
            door.accept().use { visitor ->
                val question = visitor.getInputStream()
                question.read()
                visitor.getOutputStream().apply { write(sent.toByteArray()) }.flush()
                asked.complete(Unit)
                try {
                    question.readAllBytes()
                } catch (e: IOException) {
                    // A connection that is cut off without a goodbye is closed as well.
                }
                leftAlone.complete(Unit)
            }
        }
    }

    override fun close() = door.close()
}
