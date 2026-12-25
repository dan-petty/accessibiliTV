package com.danielpetty.accessibilitv.connect

import com.danielpetty.accessibilitv.connect.listening.LocalAiListener
import com.danielpetty.accessibilitv.core.assistant.AssistantModel
import com.danielpetty.accessibilitv.core.assistant.AssistantTurn
import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable
import com.danielpetty.accessibilitv.core.assistant.OfferedModel
import com.danielpetty.accessibilitv.core.assistant.ToolCall
import com.danielpetty.accessibilitv.core.assistant.ToolResult
import com.danielpetty.accessibilitv.core.assistant.ToolSpec
import com.danielpetty.accessibilitv.core.assistant.Trouble
import com.danielpetty.accessibilitv.core.assistant.TurnEnd
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers.Companion.headersOf
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.time.Duration
import kotlin.coroutines.resumeWithException

/**
 * A language model on a computer in the home, through the chat format that Ollama, llama.cpp, LM Studio, LocalAI and
 * vLLM share. The token may be blank. Without a model name, the first model that the server offers is asked.
 *
 * Without [Care.NORMAL], the model is told not to think first, and always to take the likeliest word, so that no line is changed by
 * chance. With [Care.QUICK], nobody waits for long either. The server must have loaded the model by then, because Ollama stops
 * loading when the question is given up.
 *
 * Small models need some help with functions:
 * - Now and then they write a call with arguments that are not valid JSON. Such a call is not handed out, so nothing can
 *   come of it. The model hears about the mistake with the next results. An answer in which no call was readable therefore
 *   still ends with [TurnEnd.WANTS_TOOLS], and returning no results lets the model correct itself.
 * - They like to plan a call, forget to make it, and say that it is done. So a model that has called nothing is asked once
 *   more before anybody hears what it says.
 */
class HomeServerModel(
    private val home: HomeNetwork,
    private val port: Int,
    token: String,
    model: String,
    private val care: Care = Care.NORMAL,
    patience: Duration = Duration.ofSeconds(if (care == Care.QUICK) 6 else 120),
) : AssistantModel {
    private val token = token.trim()
    private val client = home.client.newBuilder()
        // Nothing arrives until the whole answer is written, so only the wait as a whole is limited.
        .readTimeout(Duration.ZERO)
        .callTimeout(patience)
        .build()
    private val choosingModel = Mutex()
    private var chosenModel = model.trim()

    /** Some servers refuse a question that says so, for example older versions of vLLM. */
    @Volatile
    private var maySayNotToThink = care != Care.NORMAL

    override fun startConversation(instructions: String, tools: List<ToolSpec>): AssistantModel.Conversation =
        object : AssistantModel.Conversation {
            private val functions = JsonArray(tools.map { it.toFunction() })
            private val messages = mutableListOf(message("system", instructions))
            private var lastCalls = emptyList<ChatCall>()

            override suspend fun say(text: String): AssistantTurn {
                val turn = ask(listOf(message("user", text)))
                return if (functions.isEmpty() || turn.end != TurnEnd.DONE) turn else ask(listOf(message("user", NOTHING_CALLED)))
            }

            override suspend fun returnResults(results: List<ToolResult>): AssistantTurn {
                val mistakes = lastCalls.filter { it.input == null }.map { ToolResult(it.id, UNREADABLE_CALL, isError = true) }
                // Many models are not shown the ids and match results to calls by their order.
                val inOrder = (results + mistakes).sortedBy { result -> lastCalls.indexOfFirst { it.id == result.callId } }
                return ask(inOrder.map { it.toMessage() })
            }

            private suspend fun ask(next: List<JsonObject>): AssistantTurn {
                val answer = send(messages + next) { if (functions.isNotEmpty()) put("tools", functions) }
                messages += next
                messages += answer.message
                lastCalls = answer.calls
                return AssistantTurn(answer.text, lastCalls.mapNotNull { it.toToolCall() }, answer.end)
            }
        }

    override suspend fun answerAsJson(instructions: String, question: String, schema: JsonObject): JsonObject? {
        // Servers that force the answer into the schema do not always show it to the model, so it is told in words too.
        val withSchema = "$instructions\n\nAnswer with one JSON object and nothing else. It has to follow this JSON Schema:\n$schema"
        val answer = send(listOf(message("system", withSchema), message("user", question))) {
            putJsonObject("response_format") {
                put("type", "json_schema")
                putJsonObject("json_schema") {
                    put("name", "answer")
                    put("strict", true)
                    put("schema", schema)
                }
            }
        }
        if (answer.end != TurnEnd.DONE) return null
        // Where nothing forces the answer into the schema, small models like to put remarks or a Markdown fence around it.
        val start = answer.text.indexOf('{')
        val end = answer.text.lastIndexOf('}')
        return if (start in 0..<end) parseObject(answer.text.substring(start..end)) else null
    }

    /**
     * What the server has, without the model for sounds that hub/setup.sh installs. Some of the rest may be no language model
     * either.
     */
    suspend fun offered(): List<OfferedModel> {
        val answer = exchange("/v1/models")
        if ("data" !in answer) throw notAnAnswer(answer.toString())
        // Ollama says null when it has none.
        val models = (answer["data"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val names = models.mapNotNull { it.string("id") } - LocalAiListener.MODEL
        // Ollama names the newest one first and says when it was made. LocalAI knows no order, and gives another one each time.
        return (if (models.any { "created" in it }) names else names.sorted()).map { OfferedModel(it, it) }
    }

    private suspend fun send(messages: List<JsonObject>, details: JsonObjectBuilder.() -> Unit): ChatAnswer {
        val model = chooseModel()
        val question = buildJsonObject {
            put("model", model)
            put("messages", JsonArray(messages))
            if (care != Care.NORMAL) put("temperature", 0)
            details()
        }
        suspend fun ask(question: JsonObject) = exchange("/v1/chat/completions", question.toString().toRequestBody(JSON)).toAnswer(messages.size)
        if (!maySayNotToThink) return ask(question)
        return try {
            ask(JsonObject(question + ("reasoning_effort" to JsonPrimitive("none"))))
        } catch (e: AssistantUnavailable) {
            if (e.trouble != Trouble.REQUEST_REFUSED) throw e
            ask(question).also { maySayNotToThink = false }
        }
    }

    private suspend fun chooseModel(): String = choosingModel.withLock {
        if (chosenModel.isEmpty()) {
            chosenModel = offered().firstOrNull()?.id ?: throw AssistantUnavailable(Trouble.REQUEST_REFUSED, "The home server has no language model")
        }
        chosenModel
    }

    private suspend fun exchange(path: String, body: RequestBody? = null): JsonObject {
        checkKey(token)
        if (port !in 1..65_535) throw AssistantUnavailable(Trouble.NOT_REACHABLE, "There is no port $port")
        val headers = if (token.isEmpty()) headersOf() else headersOf("Authorization", "Bearer $token")
        return try {
            client.newCall(Request(home.url(port, path), headers, body = body)).await { response ->
                val text = response.readText()
                if (!response.isSuccessful) {
                    val reason = "The home server answered with status ${response.code}: ${text.take(300)}"
                    throw AssistantUnavailable(troubleAtHome(response.code), reason)
                }
                parseObject(text) ?: throw notAnAnswer(text)
            }
        } catch (e: IOException) {
            throw AssistantUnavailable(if (e.isOutOfTime()) Trouble.TOO_SLOW else Trouble.NOT_REACHABLE, e.message ?: "The home server did not answer", e)
        }
    }

    private companion object {
        const val UNREADABLE_CALL = "The arguments were not a valid JSON object, so nothing was done. Call the function again."
        const val NOTHING_CALLED = "You have not called any function, so nothing has been changed. If the wish asks for a change, call the function now. " +
            "If it does not, answer once more in the language of the wish, and do not say that anything is different now."
        val JSON = "application/json".toMediaType()
    }
}

/** What the server answered. [message] is what goes back to it when the conversation goes on. */
private class ChatAnswer(val message: JsonObject, val text: String, val calls: List<ChatCall>, val end: TurnEnd)

/** One call as the model wrote it. No other call of the same answer has this [id]. */
private class ChatCall(sent: JsonObject, val id: String) {
    private val function = sent["function"] as? JsonObject ?: JsonObject(emptyMap())

    /** JSON inside a string or, from some servers, an object. A function without parameters may get nothing at all. */
    private val arguments = when (val given = function["arguments"]) {
        null, JsonNull, JsonPrimitive("") -> NO_ARGUMENTS
        else -> given
    }

    /** Null when the arguments are unreadable. */
    val input: JsonObject? = arguments as? JsonObject ?: (arguments as? JsonPrimitive)?.let { parseObject(it.content) }

    /**
     * The call as it was sent, except that it always has its own id, and that nothing is left of unreadable arguments.
     * Servers such as Ollama and llama.cpp refuse the whole conversation when it contains arguments that are not JSON.
     */
    val remembered: JsonObject = JsonObject(
        sent + mapOf(
            "id" to JsonPrimitive(id),
            "function" to JsonObject(function + ("arguments" to if (input == null) NO_ARGUMENTS else arguments)),
        ),
    )

    fun toToolCall(): ToolCall? = input?.let { ToolCall(id, function.string("name").orEmpty(), it) }

    private companion object {
        val NO_ARGUMENTS = JsonPrimitive("{}")
    }
}

/** Reads the answer to a conversation of [length] messages. */
private fun JsonObject.toAnswer(length: Int): ChatAnswer {
    val choice = (this["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
    val message = choice?.get("message") as? JsonObject ?: throw notAnAnswer(toString())
    // Some servers send no id, and LocalAI can give all calls of an answer the same one.
    val ids = mutableSetOf<String>()
    val calls = (message["tool_calls"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        .mapIndexed { index, call -> ChatCall(call, id = call.string("id")?.takeIf(ids::add) ?: "call_${length}_$index") }
    val end = when (choice.string("finish_reason")) {
        // Some servers say this even when the model wants to call something.
        "stop" -> if (calls.isEmpty()) TurnEnd.DONE else TurnEnd.WANTS_TOOLS
        "tool_calls" -> if (calls.isEmpty()) TurnEnd.CUT_SHORT else TurnEnd.WANTS_TOOLS
        "content_filter" -> TurnEnd.DECLINED
        else -> TurnEnd.CUT_SHORT
    }
    val remembered = if (calls.isEmpty()) message else JsonObject(message + ("tool_calls" to JsonArray(calls.map { it.remembered })))
    return ChatAnswer(remembered, message.string("content").orEmpty().withoutThoughts(), calls, end)
}

/**
 * Small models write their thoughts into the answer, between think tags. The first tag is often missing, because the
 * server has already written it for them, and the last one is missing when the answer was cut short.
 */
private fun String.withoutThoughts(): String = substringAfterLast("</think>").substringBefore("<think>").trim()

private fun notAnAnswer(text: String) =
    AssistantUnavailable(Trouble.NOT_REACHABLE, "Something other than a language model answered: ${text.take(300)}")

/** The text under [name], or null when there is none. */
private fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.ifBlank { null }

private fun message(role: String, content: String): JsonObject = buildJsonObject {
    put("role", role)
    put("content", content)
}

private fun ToolSpec.toFunction(): JsonObject = buildJsonObject {
    put("type", "function")
    putJsonObject("function") {
        put("name", name)
        put("description", description)
        put("parameters", inputSchema.inPlainForm())
    }
}

/**
 * The same schema, but a field that may be null is one that may be left out. Many chat templates only show the model a
 * single type and the choices right next to it. A model that does not see what it can choose from, or that a field is
 * optional, makes something up.
 */
private fun JsonObject.inPlainForm(): JsonObject {
    val optional = mutableSetOf<String>()
    val properties = (this["properties"] as? JsonObject).orEmpty().mapValues { (name, field) ->
        val kinds = (field as JsonObject)["anyOf"] as? JsonArray ?: (field["type"] as? JsonArray)?.map { JsonObject(mapOf("type" to it)) }
        val kind = kinds?.filterIsInstance<JsonObject>()?.singleOrNull { it.string("type") != "null" }
        if (kind == null) field else JsonObject(field - "anyOf" + kind).also { optional += name }
    }
    return JsonObject(this + mapOf("properties" to JsonObject(properties), "required" to JsonArray((properties.keys - optional).map(::JsonPrimitive))))
}

private fun ToolResult.toMessage(): JsonObject = buildJsonObject {
    put("role", "tool")
    put("tool_call_id", callId)
    // The format has no flag for errors.
    put("content", if (isError) "Error: $content" else content)
}

/**
 * Makes the call without blocking a thread. Cancelling the coroutine closes the connection, even while an answer is
 * arriving, and the server can stop working on it.
 */
private suspend fun <T> Call.await(read: (Response) -> T): T = suspendCancellableCoroutine { waiting ->
    waiting.invokeOnCancellation { cancel() }
    enqueue(
        object : Callback {
            override fun onResponse(call: Call, response: Response) = waiting.resumeWith(runCatching { response.use(read) })
            override fun onFailure(call: Call, e: IOException) = waiting.resumeWithException(e)
        },
    )
}

/**
 * Some numbers mean something else at home. With 403, LocalAI has accepted the key but does not have the model. With 500 or
 * 501, a server says that it cannot run this model, for example because the model needs more memory than there is.
 */
private fun troubleAtHome(status: Int): Trouble = if (status == 403 || status == 500 || status == 501) Trouble.REQUEST_REFUSED else troubleBehind(status)

private const val MAX_ANSWER_BYTES = 4L * 1024 * 1024

private fun Response.readText(): String {
    val source = body.source()
    if (source.request(MAX_ANSWER_BYTES + 1)) throw IOException("The home server sent more than $MAX_ANSWER_BYTES bytes")
    return source.buffer.readUtf8()
}
