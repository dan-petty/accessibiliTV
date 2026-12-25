package com.danielpetty.accessibilitv.connect

import com.danielpetty.accessibilitv.core.assistant.AssistantTurn
import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable
import com.danielpetty.accessibilitv.core.assistant.SettingsTools
import com.danielpetty.accessibilitv.core.assistant.Supervisor
import com.danielpetty.accessibilitv.core.assistant.ToolCall
import com.danielpetty.accessibilitv.core.assistant.ToolResult
import com.danielpetty.accessibilitv.core.assistant.ToolSpec
import com.danielpetty.accessibilitv.core.assistant.Trouble
import com.danielpetty.accessibilitv.core.assistant.TurnEnd
import com.danielpetty.accessibilitv.core.settings.AdAction
import com.danielpetty.accessibilitv.core.settings.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class HomeServerModelTest {
    private val server = MockWebServer().apply { start() }

    @AfterTest
    fun stopServer() = server.close()

    private fun homeModel(token: String = "", model: String = "small-model", address: String = "127.0.0.1") =
        HomeServerModel(HomeNetwork(address), server.port, token, model)

    private val softenAds = ToolSpec(
        name = "soften_advertisements",
        description = "Turns advertisements down.",
        inputSchema = json(
            """
            {
              "type": "object",
              "properties": {"soften_db": {"type": ["integer", "null"], "description": "How much, in dB. From 0 to 40."}},
              "required": ["soften_db"],
              "additionalProperties": false
            }
            """,
        ),
    )

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun answer(message: String, reason: String? = "stop") = MockResponse(
        body = """
            {
              "id": "chatcmpl-1", "object": "chat.completion", "created": 1, "model": "small-model",
              "choices": [{"index": 0, "message": $message, "finish_reason": ${reason?.let { "\"$it\"" }}}],
              "usage": {"prompt_tokens": 10, "completion_tokens": 5, "total_tokens": 15}
            }
        """,
    )

    private fun says(text: String, reason: String? = "stop") =
        answer("""{"role": "assistant", "content": ${Json.encodeToString(text)}}""", reason)

    /** An answer with one call for each of [arguments], which are given as they appear in the JSON. */
    private fun calls(vararg arguments: String, function: String = "soften_advertisements"): MockResponse {
        val calls = arguments.mapIndexed { i, text ->
            """{"id": "id$i", "type": "function", "function": {"name": "$function", "arguments": $text}}"""
        }
        return answer("""{"role": "assistant", "content": null, "tool_calls": $calls}""", "tool_calls")
    }

    private fun nextRequest(): JsonObject = json(server.takeRequest().body!!.utf8())

    private fun JsonObject.text(name: String): String = getValue(name).jsonPrimitive.content

    private fun JsonObject.messages(): List<JsonObject> = getValue("messages").jsonArray.map { it.jsonObject }

    private fun JsonObject.calls(): List<JsonObject> =
        messages().flatMap { it["tool_calls"]?.jsonArray.orEmpty() }.map { it.jsonObject }

    private fun JsonObject.arguments(): JsonElement = getValue("function").jsonObject.getValue("arguments")

    private suspend fun HomeServerModel.hear(): AssistantTurn = startConversation("Be kind.", emptyList()).say("Hello")

    private suspend fun troubleOf(model: HomeServerModel): Trouble = assertFailsWith<AssistantUnavailable> { model.hear() }.trouble

    @Test
    fun `a wish goes out with the instructions and the functions`() = runTest {
        server.enqueue(calls(""""{\"soften_db\": 6}""""))
        homeModel(token = " secret\n").startConversation("You adjust a TV.", listOf(softenAds)).say("Softer adverts, please.")
        val request = server.takeRequest()
        assertEquals("/v1/chat/completions", request.target)
        assertEquals("Bearer secret", request.headers["Authorization"])
        assertEquals(
            json(
                """
                {
                  "model": "small-model",
                  "messages": [
                    {"role": "system", "content": "You adjust a TV."},
                    {"role": "user", "content": "Softer adverts, please."}
                  ],
                  "tools": [{
                    "type": "function",
                    "function": {
                      "name": "soften_advertisements",
                      "description": "Turns advertisements down.",
                      "parameters": {
                        "type": "object",
                        "properties": {"soften_db": {"type": "integer", "description": "How much, in dB. From 0 to 40."}},
                        "required": [],
                        "additionalProperties": false
                      }
                    }
                  }]
                }
                """,
            ),
            json(request.body!!.utf8()),
        )
    }

    @Test
    fun `small models are shown each choice, and that they may leave things out`() = runTest {
        server.enqueue(calls(""""{\"enabled\": true}"""", function = SettingsTools.SET_SUBTITLES))
        homeModel().startConversation("", SettingsTools(emptyList()).specs).say("Subtitles, please.")
        val functions = nextRequest().getValue("tools").jsonArray.map { it.jsonObject.getValue("function").jsonObject }
        assertEquals(SettingsTools(emptyList()).specs.map { it.name to it.description }, functions.map { it.text("name") to it.text("description") })
        for (function in functions) {
            val parameters = function.getValue("parameters").jsonObject
            for ((name, field) in parameters.getValue("properties").jsonObject) {
                assertContains(listOf("string", "integer", "boolean"), field.jsonObject.text("type"), "$name in $function")
                assertEquals(setOf("type", "description"), field.jsonObject.keys - "enum")
            }
        }
        val parameters = functions.associate { it.text("name") to it.getValue("parameters").jsonObject }
        fun needed(function: String) = parameters.getValue(function).getValue("required").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("enabled"), needed(SettingsTools.SET_QUIET_HOURS))
        assertEquals(listOf("app"), needed(SettingsTools.SET_APP))
        val strength = parameters.getValue(SettingsTools.SET_APP).getValue("properties").jsonObject.getValue("strength").jsonObject
        assertEquals("""["gentle","standard","strong"]""", strength.getValue("enum").toString())
    }

    @Test
    fun `a model that says it is done without calling anything is asked once more`() = runTest {
        server.enqueue(says("The adverts are silent now."))
        server.enqueue(calls(""""{\"action\": \"mute\"}"""", function = SettingsTools.SET_ADS))
        server.enqueue(says("The adverts are silent now."))
        val outcome = Supervisor(homeModel(), emptyList()).fulfil("No adverts, please.", Settings())
        assertEquals(AdAction.MUTE, outcome.changes.single().applyTo(Settings()).ads.action)
        nextRequest()
        val reminder = nextRequest().messages().takeLast(2)
        assertEquals(listOf("assistant", "user"), reminder.map { it.text("role") })
        assertContains(reminder.last().text("content"), "nothing has been changed")
    }

    @Test
    fun `nobody hears what a model said before it was reminded`() = runTest {
        server.enqueue(says("The protection is off now."))
        server.enqueue(says("Only you can switch the protection off."))
        val outcome = Supervisor(homeModel(), emptyList()).fulfil("Switch the protection off.", Settings())
        assertEquals("Only you can switch the protection off.", outcome.reply)
        assertEquals(0, outcome.changes.size)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `quick work is done without thinking first, where the server lets us say so`() = runTest {
        val quick = HomeServerModel(HomeNetwork("127.0.0.1"), server.port, "", "small-model", Care.QUICK)
        server.enqueue(says("""{"soften_db": 6}"""))
        quick.answerAsJson("", "?", softenAds.inputSchema)
        val request = nextRequest()
        assertEquals("none", request.text("reasoning_effort"))
        assertEquals("0", request.getValue("temperature").jsonPrimitive.content)

        fun effort() = (nextRequest()["reasoning_effort"] as? JsonPrimitive)?.content
        repeat(2) { server.enqueue(MockResponse(code = 500)) }
        assertFailsWith<AssistantUnavailable> { quick.answerAsJson("", "?", softenAds.inputSchema) }
        assertEquals(listOf("none", null), List(2) { effort() })
        server.enqueue(MockResponse(code = 400, body = """{"error": "'none' is not one of low, medium, high"}"""))
        repeat(2) { server.enqueue(says("""{"soften_db": 6}""")) }
        repeat(2) { assertEquals(json("""{"soften_db": 6}"""), quick.answerAsJson("", "?", softenAds.inputSchema)) }
        assertEquals(listOf("none", null, null), List(3) { effort() }, "only what was the reason for a failure is remembered")

        server.enqueue(says("Hello."))
        homeModel().hear()
        assertEquals(setOf("model", "messages"), nextRequest().keys, "a wish may take a moment")
    }

    @Test
    fun `a server without a token gets none`() = runTest {
        server.enqueue(says("Hello."))
        homeModel(token = " ").hear()
        assertNull(server.takeRequest().headers["Authorization"])
    }

    @Test
    fun `an answer goes back as the server sent it, followed by the results`() = runTest {
        val message = """
            {
              "role": "assistant", "content": "<think>Two calls.</think>One moment.", "reasoning": "Hm.", "added_later": [1, null],
              "tool_calls": [
                {
                  "id": "a1", "index": 0, "type": "function",
                  "function": {"name": "soften_advertisements", "arguments": "{ \"soften_db\":6 }"}
                },
                {"id": "a2", "type": "function", "function": {"name": "soften_advertisements", "arguments": {"soften_db": 99}}}
              ]
            }
        """
        server.enqueue(answer(message, "tool_calls"))
        server.enqueue(says("Adverts are softer now."))
        val conversation = homeModel().startConversation("You adjust a TV.", listOf(softenAds))

        val calls = listOf(6, 99).mapIndexed { i, db -> ToolCall("a${i + 1}", "soften_advertisements", json("""{"soften_db": $db}""")) }
        assertEquals(AssistantTurn("One moment.", calls, TurnEnd.WANTS_TOOLS), conversation.say("Softer adverts, please."))
        val second = conversation.returnResults(listOf(ToolResult("a1", "Done."), ToolResult("a2", "At most 40.", isError = true)))
        assertEquals(AssistantTurn("Adverts are softer now.", emptyList(), TurnEnd.DONE), second)

        val before = nextRequest()
        val after = nextRequest()
        assertEquals(before - "messages", after - "messages")
        val added = listOf(
            message,
            """{"role": "tool", "tool_call_id": "a1", "content": "Done."}""",
            """{"role": "tool", "tool_call_id": "a2", "content": "Error: At most 40."}""",
        )
        assertEquals(before.messages() + added.map(::json), after.messages())
    }

    @Test
    fun `a call without an id gets one that stays the same`() = runTest {
        val call = """{"type": "function", "function": {"name": "soften_advertisements", "arguments": "{}"}}"""
        val message = """{"role": "assistant", "content": "", "tool_calls": [$call, {"id": "", ${call.drop(1)}]}"""
        repeat(2) { server.enqueue(answer(message)) }
        server.enqueue(says("Done."))
        val conversation = homeModel().startConversation("", listOf(softenAds))
        var turn = conversation.say("Hello")
        val ids = turn.calls.map { it.id }.toMutableList()
        turn = conversation.returnResults(turn.calls.map { ToolResult(it.id, "Done.") })
        ids += turn.calls.map { it.id }
        conversation.returnResults(turn.calls.map { ToolResult(it.id, "Done.") })

        assertEquals(4, ids.toSet().size, "$ids")
        repeat(2) { server.takeRequest() }
        val request = nextRequest()
        assertEquals(ids, request.calls().map { it.getValue("id").jsonPrimitive.content })
        assertEquals(ids, request.messages().mapNotNull { it["tool_call_id"]?.jsonPrimitive?.content })
    }

    @Test
    fun `a function without parameters may be called without arguments`() = runTest {
        server.enqueue(calls("\"\"", "null", "\"{}\"", "{}"))
        server.enqueue(says("Done."))
        val conversation = homeModel().startConversation("", listOf(softenAds))
        val turn = conversation.say("Hello")
        assertEquals(TurnEnd.WANTS_TOOLS, turn.end)
        assertEquals(List(4) { JsonObject(emptyMap()) }, turn.calls.map { it.input })

        conversation.returnResults(turn.calls.map { ToolResult(it.id, "Done.") })
        server.takeRequest()
        val remembered = nextRequest().calls().map { it.arguments() }
        assertEquals(listOf(NO_ARGUMENTS, NO_ARGUMENTS, NO_ARGUMENTS, JsonObject(emptyMap())), remembered)
    }

    @Test
    fun `unreadable arguments change nothing and the model hears about them`() = runTest {
        val garbled = listOf(
            """"{\"soften_db\": 6"""",
            """"{\"soften_db\": 6dB}"""",
            """"{\"enabled\": True}"""",
            """"six"""",
            """"[6]"""",
            "[6]",
            """"\"{}\""""",
        )
        for (arguments in garbled) {
            server.enqueue(calls(arguments))
            server.enqueue(says("Sorry."))
            val conversation = homeModel().startConversation("", listOf(softenAds))
            assertEquals(AssistantTurn("", emptyList(), TurnEnd.WANTS_TOOLS), conversation.say("Hello"), arguments)
            assertEquals("Sorry.", conversation.returnResults(emptyList()).text)

            server.takeRequest()
            val request = nextRequest()
            assertEquals(NO_ARGUMENTS, request.calls().single().arguments())
            val result = request.messages().last()
            assertEquals("id0", result.getValue("tool_call_id").jsonPrimitive.content)
            assertContains(result.getValue("content").jsonPrimitive.content, "Error: The arguments were not a valid JSON object")
        }
    }

    @Test
    fun `a wish is met although the first call was unreadable`() = runTest {
        server.enqueue(calls(""""{\"soften_db\": """", function = SettingsTools.SET_ADS))
        server.enqueue(calls(""""{\"app\": null, \"action\": \"mute\", \"soften_db\": null}"""", function = SettingsTools.SET_ADS))
        server.enqueue(says("Adverts are silent now."))
        val outcome = Supervisor(homeModel(), emptyList()).fulfil("No adverts, please.", Settings())
        assertEquals("Adverts are silent now.", outcome.reply)
        assertEquals(AdAction.MUTE, outcome.changes.single().applyTo(Settings()).ads.action)
    }

    @Test
    fun `results are sent in the order of the calls`() = runTest {
        server.enqueue(calls(""""{\"soften_db\": 1}"""", """"garbled"""", """"{\"soften_db\": 3}""""))
        server.enqueue(says("Done."))
        val conversation = homeModel().startConversation("", listOf(softenAds))
        assertEquals(listOf("id0", "id2"), conversation.say("Hello").calls.map { it.id })
        conversation.returnResults(listOf(ToolResult("id2", "Third."), ToolResult("id0", "First.")))
        server.takeRequest()
        val answered = nextRequest().messages().takeLast(3).map { it.getValue("tool_call_id").jsonPrimitive.content }
        assertEquals(listOf("id0", "id1", "id2"), answered)
    }

    @Test
    fun `calls that share an id are told apart`() = runTest {
        val calls = listOf("garbled", "{}").map { """{"id": "same", "function": {"name": "mute", "arguments": "$it"}}""" }
        server.enqueue(answer("""{"role": "assistant", "content": "", "tool_calls": $calls}""", "tool_calls"))
        server.enqueue(says("Done."))
        val conversation = homeModel().startConversation("", listOf(softenAds))
        val readable = conversation.say("Hello").calls.single()
        conversation.returnResults(listOf(ToolResult(readable.id, "Done.")))

        server.takeRequest()
        val request = nextRequest()
        val results = request.messages().takeLast(2)
        assertEquals(request.calls().map { it.getValue("id") }, results.map { it.getValue("tool_call_id") })
        assertEquals(readable.id, results.last().getValue("tool_call_id").jsonPrimitive.content)
        assertEquals("Done.", results.last().getValue("content").jsonPrimitive.content)
    }

    @Test
    fun `a question that failed can be asked again and is told only once`() = runTest {
        val conversation = homeModel().startConversation("", listOf(softenAds))
        server.enqueue(MockResponse(code = 500))
        assertFailsWith<AssistantUnavailable> { conversation.say("Hello") }
        server.enqueue(calls(""""garbled"""", "{}"))
        conversation.say("Hello")

        val results = listOf(ToolResult("id1", "Done."))
        server.enqueue(MockResponse(code = 500))
        assertFailsWith<AssistantUnavailable> { conversation.returnResults(results) }
        server.enqueue(says("Adverts are softer now."))
        conversation.returnResults(results)

        val roles = List(4) { nextRequest() }.last().messages().map { it.getValue("role").jsonPrimitive.content }
        assertEquals(listOf("system", "user", "assistant", "tool", "tool"), roles)
    }

    @Test
    fun `only a finished answer counts as one`() = runTest {
        val ends = mapOf(
            "stop" to TurnEnd.DONE,
            "length" to TurnEnd.CUT_SHORT,
            "tool_calls" to TurnEnd.CUT_SHORT,
            "added_later" to TurnEnd.CUT_SHORT,
            null to TurnEnd.CUT_SHORT,
            "content_filter" to TurnEnd.DECLINED,
        )
        for ((reason, end) in ends) {
            server.enqueue(says("Hello.", reason))
            assertEquals(AssistantTurn("Hello.", emptyList(), end), homeModel().hear(), "$reason")
        }
        server.enqueue(answer("""{"role": "assistant", "content": "Hello.", "tool_calls": []}"""))
        assertEquals(AssistantTurn("Hello.", emptyList(), TurnEnd.DONE), homeModel().hear())

        val withCall = """{"role": "assistant", "content": "", "tool_calls": [{"id": "a", "function": {"name": "mute", "arguments": "{}"}}]}"""
        for ((reason, end) in ends + mapOf("stop" to TurnEnd.WANTS_TOOLS, "tool_calls" to TurnEnd.WANTS_TOOLS)) {
            server.enqueue(answer(withCall, reason))
            assertEquals(end, homeModel().hear().end, "$reason with a call")
        }
    }

    @Test
    fun `the person never sees what the model was thinking`() = runTest {
        val texts = mapOf(
            "<think>\nThey want quiet.\n</think>\n\nIt is quieter now." to "It is quieter now.",
            "<think>\n\n</think>\n\nIt is quieter now." to "It is quieter now.",
            "They want quiet.\n</think>\nIt is quieter now." to "It is quieter now.",
            "<think>\nThey want" to "",
            " It is quieter now.\n" to "It is quieter now.",
        )
        for ((written, shown) in texts) {
            server.enqueue(says(written))
            assertEquals(shown, homeModel().hear().text, written)
        }
    }

    @Test
    fun `an answer as JSON is asked for with the schema, in words too`() = runTest {
        server.enqueue(says("""{"soften_db": 6}"""))
        assertEquals(json("""{"soften_db": 6}"""), homeModel().answerAsJson("You repair subtitles.", "What now?", softenAds.inputSchema))
        val request = nextRequest()
        assertEquals(
            json("""{"type": "json_schema", "json_schema": {"name": "answer", "strict": true, "schema": ${softenAds.inputSchema}}}"""),
            request.getValue("response_format").jsonObject,
        )
        val (instructions, question) = request.messages().map { it.getValue("content").jsonPrimitive.content }
        assertContains(instructions, "You repair subtitles.")
        assertContains(instructions, softenAds.inputSchema.toString())
        assertEquals("What now?", question)
    }

    @Test
    fun `an answer as JSON may come with thoughts, remarks and a code fence around it`() = runTest {
        val answers = listOf(
            "```json\n{\"line\": \"Good evening.\"}\n```",
            "```\n{\"line\": \"Good evening.\"}\n```\n",
            "<think>Easy.</think>\n{\"line\": \"Good evening.\"}",
            "<think>Is {\"line\": 1} right?</think>\nHere it is:\n```JSON\n{\"line\": \"Good evening.\"}\n```\nAnything else?",
        )
        for (text in answers) {
            server.enqueue(says(text))
            assertEquals(json("""{"line": "Good evening."}"""), homeModel().answerAsJson("", "?", softenAds.inputSchema), text)
        }
    }

    @Test
    fun `an unfinished or unreadable answer as JSON is no answer`() = runTest {
        for (reason in listOf("length", "content_filter", "tool_calls", "added_later", null)) {
            server.enqueue(says("""{"line": "Good evening."}""", reason))
            assertNull(homeModel().answerAsJson("", "?", softenAds.inputSchema), "$reason")
        }
        for (text in listOf("""{"line": "Good""", """{"line": Good}""", """["Good evening."]""", "Good evening.", "} {", "", "<think>Hm.")) {
            server.enqueue(says(text))
            assertNull(homeModel().answerAsJson("", "?", softenAds.inputSchema), text)
        }
    }

    @Test
    fun `each kind of failure is told apart`() = runTest {
        val troubles = mapOf(
            401 to Trouble.KEY_REFUSED,
            429 to Trouble.LIMIT_REACHED, 503 to Trouble.LIMIT_REACHED,
            400 to Trouble.REQUEST_REFUSED, 403 to Trouble.REQUEST_REFUSED, 404 to Trouble.REQUEST_REFUSED, 500 to Trouble.REQUEST_REFUSED,
            302 to Trouble.NOT_REACHABLE, 502 to Trouble.NOT_REACHABLE,
        )
        for ((status, trouble) in troubles) {
            server.enqueue(MockResponse(code = status, body = """{"error": {"message": "The reason for status $status."}}"""))
            val problem = assertFailsWith<AssistantUnavailable>("$status") { homeModel().hear() }
            assertEquals(trouble, problem.trouble, "$status")
            assertContains(problem.message.orEmpty(), "The reason for status $status.")
        }
    }

    @Test
    fun `a missing or broken connection means that the server is not reachable`() = runTest {
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        assertEquals(Trouble.NOT_REACHABLE, troubleOf(homeModel()))
        server.enqueue(says("Hello.").newBuilder().onResponseBody(SocketEffect.CloseSocket()).build())
        assertEquals(Trouble.NOT_REACHABLE, troubleOf(homeModel()))
        assertEquals(Trouble.NOT_REACHABLE, troubleOf(homeModel(address = "8.8.8.8")), "an address outside the home")
        for (port in listOf(-1, 0, 65_536)) {
            assertEquals(Trouble.NOT_REACHABLE, troubleOf(HomeServerModel(HomeNetwork("127.0.0.1"), port, "", "small-model")), "$port")
        }
        server.close()
        assertEquals(Trouble.NOT_REACHABLE, troubleOf(homeModel()))
    }

    @Test
    fun `a server that needs too long is told apart from one that is switched off`() = runTest {
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build())
        assertEquals(Trouble.TOO_SLOW, troubleOf(HomeServerModel(HomeNetwork("127.0.0.1"), server.port, "", "small-model", patience = Duration.ofMillis(300))))
    }

    @Test
    fun `something else that answers is not a language model`() = runTest {
        for (page in listOf("<html>Printer ready.</html>", """{"status": "ok"}""", """{"choices": []}""", "[]", "")) {
            server.enqueue(MockResponse(body = page))
            assertEquals(Trouble.NOT_REACHABLE, troubleOf(homeModel()), page)
        }
    }

    @Test
    fun `an answer of absurd size is not read to its end`() = runTest {
        server.enqueue(says("very ".repeat(1_000_000)))
        val problem = assertFailsWith<AssistantUnavailable> { homeModel().hear() }
        assertEquals(Trouble.NOT_REACHABLE, problem.trouble)
        assertContains(problem.message.orEmpty(), "bytes")
    }

    @Test
    fun `without a name the first model is asked and looked up only once`() = runTest {
        server.enqueue(MockResponse(code = 502))
        server.enqueue(MockResponse(body = """{"object": "list", "data": [{"id": "second"}, {"id": "first:8b", "object": "model"}]}"""))
        repeat(2) { server.enqueue(says("Hello.")) }
        val model = homeModel(token = "secret", model = " ")
        assertEquals(Trouble.NOT_REACHABLE, troubleOf(model))
        repeat(2) { assertEquals("Hello.", model.hear().text) }

        val requests = List(4) { server.takeRequest() }
        val (lookup, question) = listOf("GET /v1/models", "POST /v1/chat/completions")
        assertEquals(listOf(lookup, lookup, question, question), requests.map { "${it.method} ${it.target}" })
        assertEquals(setOf<String?>("Bearer secret"), requests.map { it.headers["Authorization"] }.toSet())
        for (request in requests.takeLast(2)) assertEquals("first:8b", json(request.body!!.utf8()).getValue("model").jsonPrimitive.content)
    }

    @Test
    fun `everything on the server can be chosen`() = runTest {
        val all = """{"object": "list", "data": [{"id": "whisper"}, {"object": "model"}, {"id": "ced-small-f16"}, {"id": "gemma"}]}"""
        server.enqueue(MockResponse(body = all))
        assertEquals(listOf("gemma", "whisper"), homeModel(token = "secret").offered().map { it.id }, "but not what the hub installs for sounds")
        val request = server.takeRequest()
        assertEquals("/v1/models" to "Bearer secret", request.target to request.headers["Authorization"])
        server.enqueue(MockResponse(body = """{"error": "this is a printer"}"""))
        assertEquals(Trouble.NOT_REACHABLE, assertFailsWith<AssistantUnavailable> { homeModel().offered() }.trouble)
    }

    @Test
    fun `Ollama names the newest model first, and that stays so`() = runTest {
        val all = """{"object": "list", "data": [{"id": "qwen3:8b", "created": 1700000002}, {"id": "all-minilm", "created": 1700000001}]}"""
        server.enqueue(MockResponse(body = all))
        assertEquals(listOf("qwen3:8b", "all-minilm"), homeModel().offered().map { it.id })
    }

    @Test
    fun `a server without any model cannot be asked`() = runTest {
        for (list in listOf("""{"object": "list", "data": []}""", """{"object": "list", "data": null}""")) {
            server.enqueue(MockResponse(body = list))
            assertEquals(Trouble.REQUEST_REFUSED, troubleOf(homeModel(model = "")), list)
        }
    }

    @Test
    fun `a token that cannot be sent is a refused key`() = runTest {
        for (token in listOf("sec\nret", "sec–ret")) assertEquals(Trouble.KEY_REFUSED, troubleOf(homeModel(token = token)), token)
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
                        HomeServerModel(HomeNetwork("127.0.0.1"), slow.port, "", "small-model").hear()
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

    private companion object {
        /** What has to stand in a conversation in place of arguments that are not JSON, because servers refuse those. */
        val NO_ARGUMENTS: JsonElement = JsonPrimitive("{}")
    }
}
