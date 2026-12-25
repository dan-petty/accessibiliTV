package com.danielpetty.accessibilitv.connect

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.core.Timeout
import com.anthropic.errors.AnthropicException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaJsonOutputFormat
import com.anthropic.models.beta.messages.BetaMessage
import com.anthropic.models.beta.messages.BetaMessageContentParam
import com.anthropic.models.beta.messages.BetaMessageParam
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTool
import com.anthropic.models.beta.messages.BetaToolResultBlockParam
import com.anthropic.models.beta.messages.BetaUserMessageParam
import com.anthropic.models.beta.messages.MessageCreateParams
import com.anthropic.models.models.ModelInfo
import com.anthropic.models.models.ModelListParams
import com.danielpetty.accessibilitv.core.assistant.AssistantModel
import com.danielpetty.accessibilitv.core.assistant.AssistantTurn
import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable
import com.danielpetty.accessibilitv.core.assistant.OfferedModel
import com.danielpetty.accessibilitv.core.assistant.ToolCall
import com.danielpetty.accessibilitv.core.assistant.ToolResult
import com.danielpetty.accessibilitv.core.assistant.ToolSpec
import com.danielpetty.accessibilitv.core.assistant.Trouble
import com.danielpetty.accessibilitv.core.assistant.TurnEnd
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How long an answer may take, and how much thought goes into it. */
enum class Care {
    /** For work that has a deadline of a second or two. */
    QUICK,

    /** The same with time to wait, because a server at home first has to load the model. */
    UNHURRIED,
    NORMAL,
}

/**
 * Claude, through Anthropic's own SDK.
 *
 * Making the first one and asking the first question load the SDK, which keeps the calling thread busy long enough to
 * freeze a screen. Neither belongs on the main thread. A model that is no longer needed can simply be dropped, because
 * its idle connections and threads end by themselves.
 */
class ClaudeModel(
    apiKey: String,
    model: String = "",
    private val care: Care = Care.NORMAL,
    baseUrl: String = "https://api.anthropic.com",
    patience: Duration = Duration.ofSeconds(if (care == Care.QUICK) 10 else 60),
) : AssistantModel {
    private val apiKey = apiKey.trim()
    private val model = model.trim().ifEmpty { if (care == Care.NORMAL) DEFAULT_MODEL else QUICK_MODEL }
    private val waitsBetweenAttempts = if (care == Care.QUICK) emptyList() else listOf(1.seconds, 3.seconds)
    private val client = AnthropicOkHttpClient.builder()
        .apiKey(this.apiKey)
        .baseUrl(baseUrl)
        // One clock for the whole answer. Another one for the pieces of it could end first, and look like a connection that broke.
        .timeout(Timeout.builder().connect(Duration.ofSeconds(5)).read(Duration.ZERO).write(Duration.ZERO).request(patience).build())
        .maxRetries(0)
        .build()

    override fun startConversation(instructions: String, tools: List<ToolSpec>): AssistantModel.Conversation {
        val request = newRequest(instructions, format = null)
        var unions = 0
        for (tool in tools) {
            unions += tool.inputSchema.unions()
            request.addTool(tool.toClaude(strict = unions <= MAX_STRICT_UNIONS))
        }
        return object : AssistantModel.Conversation {
            private var messages = emptyList<BetaMessageParam>()

            override suspend fun say(text: String): AssistantTurn = ask(BetaMessageContentParam.ofString(text))

            override suspend fun returnResults(results: List<ToolResult>): AssistantTurn =
                ask(BetaMessageContentParam.ofContentBlockParams(results.map { BetaContentBlockParam.ofToolResult(it.toClaude()) }))

            private suspend fun ask(content: BetaMessageContentParam): AssistantTurn {
                val next = messages + BetaMessageParam.ofUser(BetaUserMessageParam.builder().content(content).build())
                val answer = send(request.messages(next).build())
                // The whole answer goes back next time, unchanged. Claude checks that its earlier thinking is intact.
                messages = next + answer.toParam()
                return answer.toTurn()
            }
        }
    }

    override suspend fun answerAsJson(instructions: String, question: String, schema: JsonObject): JsonObject? {
        val answer = send(newRequest(instructions, format = schema).addUserMessage(question).build())
        if (answer.stopReason().orElse(null) != BetaStopReason.END_TURN) return null
        // A remark may come first, in a block of its own.
        return answer.texts().lastOrNull()?.let(::parseObject)
    }

    /**
     * The models that this key may use and that can do what is asked of them here, newest first. The question costs nothing,
     * so it also shows whether the key works.
     */
    suspend fun offered(): List<OfferedModel> {
        checkKey(apiKey)
        return translated {
            val page = client.async().models().list(ModelListParams.builder().limit(MOST_MODELS).build()).await()
            page.items().filter { it.canHelp() }.map { OfferedModel(it.id(), it.displayName()) }
        }
    }

    private fun newRequest(instructions: String, format: JsonObject?): MessageCreateParams.Builder {
        val output = BetaOutputConfig.builder().effort(if (care == Care.NORMAL) BetaOutputConfig.Effort.MEDIUM else BetaOutputConfig.Effort.LOW)
        if (format != null) {
            val schema = BetaJsonOutputFormat.Schema.builder().putAllAdditionalProperties(format.toClaude()).build()
            output.format(BetaJsonOutputFormat.builder().schema(schema).build())
        }
        val request = MessageCreateParams.builder().model(model).maxTokens(MAX_TOKENS).system(instructions).outputConfig(output.build())
        // When a safety check turns a harmless request down by mistake, another Claude model may answer it instead.
        if (model in HAS_FALLBACK) request.fallbacksDefault().addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
        return request
    }

    /**
     * Tries again when Claude is busy or out of reach. The SDK can do that too, but it waits for as long as the service
     * tells it to, and nobody sits in front of a TV that long. A question that took too long is not repeated, because it
     * would take as long again and be paid for once more.
     */
    private suspend fun send(request: MessageCreateParams): BetaMessage {
        checkKey(apiKey)
        for (wait in waitsBetweenAttempts) {
            try {
                return sendOnce(request)
            } catch (e: AssistantUnavailable) {
                if (e.trouble != Trouble.LIMIT_REACHED && e.trouble != Trouble.NOT_REACHABLE) throw e
                delay(wait)
            }
        }
        return sendOnce(request)
    }

    private suspend fun sendOnce(request: MessageCreateParams): BetaMessage =
        translated { client.async().beta().messages().create(request).await().also { it.toTurn() } }

    /** The answer has to be read inside of [ask]. That fails when something else sent it, for example the sign-in page of a hotel network. */
    private inline fun <T> translated(ask: () -> T): T = try {
        ask()
    } catch (e: AnthropicServiceException) {
        throw AssistantUnavailable(troubleBehind(e.statusCode()), e.message ?: "Claude answered with status ${e.statusCode()}", e)
    } catch (e: AnthropicException) {
        throw AssistantUnavailable(if (e.isOutOfTime()) Trouble.TOO_SLOW else Trouble.NOT_REACHABLE, e.message ?: "Claude did not answer", e)
    }

    companion object {
        const val DEFAULT_MODEL = "claude-opus-5-6"

        /** Subtitle lines have to be repaired within about a second, which the larger models cannot promise. */
        const val QUICK_MODEL = "claude-haiku-5-5"

        private const val MAX_TOKENS = 8_000L
        private const val MOST_MODELS = 100L

        /**
         * How many fields may take more than one type, such as a number or null, in all strict functions of a request
         * together. Claude 5.5 and earlier refuse a request with more, and one of them may have to step in for a newer
         * model. The functions beyond that are offered without being strict, so whoever carries out a call still has to
         * check its values. See https://platform.claude.com/docs/en/build-with-claude/structured-outputs/earlier-models.
         */
        private const val MAX_STRICT_UNIONS = 16

        /**
         * Other models may refuse the setting.
         * See https://platform.claude.com/docs/en/build-with-claude/refusals-and-fallback/server-side-fallback.
         */
        private val HAS_FALLBACK = setOf(
            "claude-fable-5", "claude-fable-5-1", "claude-fable-5-2",
            "claude-opus-5", "claude-opus-5-5", "claude-opus-5-6",
            "claude-sonnet-5-5", "claude-sonnet-5-6",
        )
    }
}

/** Older models refuse some of the settings that every request here has. */
private fun ModelInfo.canHelp(): Boolean {
    val known = _lifecycle().asKnown().orElse(ModelInfo.Lifecycle.ACTIVE)
    val can = capabilities().orElse(null)
    return known == ModelInfo.Lifecycle.ACTIVE && (can == null || can.effort().supported() && can.structuredOutputs().supported())
}

/** What a refusal with this HTTP status means for the person. */
internal fun troubleBehind(status: Int): Trouble = when (status) {
    401, 403 -> Trouble.KEY_REFUSED
    // Ollama answers 503 when it is busy, and llama.cpp while it still loads the model.
    402, 429, 503, 529 -> Trouble.LIMIT_REACHED
    in 400..499 -> Trouble.REQUEST_REFUSED
    else -> Trouble.NOT_REACHABLE
}

/** The time for the whole answer has run out. A connection that never came about ends with its own kind of exception. */
internal fun Throwable.isOutOfTime(): Boolean = generateSequence(this) { it.cause }.any { it is InterruptedIOException && it !is SocketTimeoutException }

/** Refuses a mistyped key that cannot be sent at all, because HTTP headers only carry plain characters. */
internal fun checkKey(key: String) {
    if (key.any { it !in '!'..'~' }) throw AssistantUnavailable(Trouble.KEY_REFUSED, "The key contains a character that no key has")
}

private fun BetaMessage.texts(): List<String> = content().mapNotNull { it.text().orElse(null)?.text() }

private fun BetaMessage.toTurn(): AssistantTurn {
    val calls = content().mapNotNull { it.toolUse().orElse(null) }.map { use ->
        @Suppress("UNCHECKED_CAST")
        ToolCall(use.id(), use.name(), (use._input().convert(Map::class.java) as? Map<String, Any?>).orEmpty().toJson())
    }
    val end = when (stopReason().orElse(null)) {
        BetaStopReason.END_TURN, BetaStopReason.STOP_SEQUENCE -> TurnEnd.DONE
        BetaStopReason.TOOL_USE -> TurnEnd.WANTS_TOOLS
        BetaStopReason.REFUSAL -> TurnEnd.DECLINED
        else -> TurnEnd.CUT_SHORT
    }
    return AssistantTurn(texts().joinToString("\n").trim(), calls, end)
}

/** How many fields take more than one type, which a schema says with anyOf or with a list of types. */
private fun JsonElement.unions(): Int = when (this) {
    is JsonObject -> values.sumOf { it.unions() } + if ("anyOf" in this || get("type") is JsonArray) 1 else 0
    is JsonArray -> sumOf { it.unions() }
    is JsonPrimitive -> 0
}

private fun ToolSpec.toClaude(strict: Boolean): BetaTool = BetaTool.builder()
    .name(name)
    .description(description)
    .strict(strict)
    // The SDK writes the type itself, because it is always "object".
    .inputSchema(BetaTool.InputSchema.builder().putAllAdditionalProperties((inputSchema - "type").toClaude()).build())
    .build()

private fun ToolResult.toClaude(): BetaToolResultBlockParam =
    BetaToolResultBlockParam.builder().toolUseId(callId).content(content).isError(isError).build()

private fun Map<String, JsonElement>.toClaude(): Map<String, JsonValue> = mapValues { (_, value) -> JsonValue.from(value.toPlain()) }
