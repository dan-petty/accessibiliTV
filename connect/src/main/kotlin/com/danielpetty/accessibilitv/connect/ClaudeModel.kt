package com.danielpetty.accessibilitv.connect

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaJsonOutputFormat
import com.anthropic.models.beta.messages.BetaMessage
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTool
import com.anthropic.models.beta.messages.BetaToolResultBlockParam
import com.anthropic.models.beta.messages.MessageCreateParams
import com.danielpetty.accessibilitv.core.assistant.AssistantModel
import com.danielpetty.accessibilitv.core.assistant.AssistantTurn
import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable
import com.danielpetty.accessibilitv.core.assistant.ToolCall
import com.danielpetty.accessibilitv.core.assistant.ToolResult
import com.danielpetty.accessibilitv.core.assistant.ToolSpec
import com.danielpetty.accessibilitv.core.assistant.Trouble
import com.danielpetty.accessibilitv.core.assistant.TurnEnd
import kotlinx.coroutines.future.await
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Duration

/** How much Claude thinks before it answers. Quick answers are for work that has a deadline of a second or two. */
enum class Care { QUICK, NORMAL }

/** Claude, through Anthropic's own SDK. */
class ClaudeModel(
    apiKey: String,
    model: String = "",
    private val care: Care = Care.NORMAL,
    baseUrl: String = "https://api.anthropic.com",
) : AssistantModel, AutoCloseable {
    private val model = model.ifBlank { if (care == Care.QUICK) QUICK_MODEL else DEFAULT_MODEL }
    private val client = AnthropicOkHttpClient.builder()
        .apiKey(apiKey)
        .baseUrl(baseUrl)
        .timeout(Duration.ofSeconds(if (care == Care.QUICK) 10 else 60))
        .maxRetries(if (care == Care.QUICK) 0 else 2)
        .build()

    override fun startConversation(instructions: String, tools: List<ToolSpec>): AssistantModel.Conversation {
        val request = newRequest(instructions, format = null)
        tools.forEach { request.addTool(it.toClaude()) }
        return object : AssistantModel.Conversation {
            override suspend fun say(text: String): AssistantTurn = ask(request.addUserMessage(text))

            override suspend fun returnResults(results: List<ToolResult>): AssistantTurn =
                ask(request.addUserMessageOfContentBlockParams(results.map { BetaContentBlockParam.ofToolResult(it.toClaude()) }))

            private suspend fun ask(request: MessageCreateParams.Builder): AssistantTurn {
                val answer = send(request.build())
                // The whole answer goes back next time, unchanged. Claude checks that its earlier thinking is intact.
                request.addMessage(answer)
                return answer.toTurn()
            }
        }
    }

    override suspend fun answerAsJson(instructions: String, question: String, schema: JsonObject): JsonObject? {
        val answer = send(newRequest(instructions, format = schema).addUserMessage(question).build())
        if (answer.stopReason().orElse(null) != BetaStopReason.END_TURN) return null
        return parseObject(answer.text())
    }

    override fun close() = client.close()

    private fun newRequest(instructions: String, format: JsonObject?): MessageCreateParams.Builder {
        val output = BetaOutputConfig.builder().effort(if (care == Care.QUICK) BetaOutputConfig.Effort.LOW else BetaOutputConfig.Effort.MEDIUM)
        if (format != null) {
            val schema = BetaJsonOutputFormat.Schema.builder().putAllAdditionalProperties(format.toClaude()).build()
            output.format(BetaJsonOutputFormat.builder().schema(schema).build())
        }
        val request = MessageCreateParams.builder().model(model).maxTokens(MAX_TOKENS).system(instructions).outputConfig(output.build())
        // When a safety check turns a harmless request down by mistake, another Claude model answers it instead.
        if (HAS_FALLBACK.any { model.startsWith(it) }) request.fallbacksDefault().addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
        return request
    }

    private suspend fun send(request: MessageCreateParams): BetaMessage = try {
        client.async().beta().messages().create(request).await()
    } catch (e: AnthropicServiceException) {
        val trouble = when (e.statusCode()) {
            401, 403 -> Trouble.KEY_REFUSED
            402, 429, 529 -> Trouble.LIMIT_REACHED
            in 400..499 -> Trouble.REQUEST_REFUSED
            else -> Trouble.NOT_REACHABLE
        }
        throw AssistantUnavailable(trouble, e.message ?: "Claude answered with status ${e.statusCode()}", e)
    } catch (e: AnthropicException) {
        throw AssistantUnavailable(Trouble.NOT_REACHABLE, e.message ?: "Claude did not answer", e)
    }

    companion object {
        const val DEFAULT_MODEL = "claude-opus-5-6"

        /** Subtitle lines have to be repaired within about a second, which the larger models cannot promise. */
        const val QUICK_MODEL = "claude-haiku-5-5"

        private const val MAX_TOKENS = 8_000L
        private val HAS_FALLBACK = listOf("claude-opus-5", "claude-sonnet-5-5", "claude-sonnet-5-6", "claude-fable-5")
    }
}

private fun BetaMessage.text(): String = content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("\n").trim()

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
    return AssistantTurn(text(), calls, end)
}

private fun ToolSpec.toClaude(): BetaTool {
    val schema = inputSchema.toClaude()
    @Suppress("UNCHECKED_CAST")
    val properties = (inputSchema["properties"] as? JsonObject).orEmpty().let(::JsonObject).toClaude()
    return BetaTool.builder()
        .name(name)
        .description(description)
        .strict(true)
        .inputSchema(
            BetaTool.InputSchema.builder()
                .properties(BetaTool.InputSchema.Properties.builder().putAllAdditionalProperties(properties).build())
                .required((inputSchema["required"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content })
                .putAdditionalProperty("additionalProperties", schema["additionalProperties"] ?: JsonValue.from(false))
                .build(),
        )
        .build()
}

private fun ToolResult.toClaude(): BetaToolResultBlockParam =
    BetaToolResultBlockParam.builder().toolUseId(callId).content(content).isError(isError).build()

private fun JsonObject.toClaude(): Map<String, JsonValue> = mapValues { (_, value) -> JsonValue.from(value.toPlain()) }
