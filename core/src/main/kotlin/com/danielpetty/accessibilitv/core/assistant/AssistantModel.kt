package com.danielpetty.accessibilitv.core.assistant

import kotlinx.serialization.json.JsonObject

/** One function a language model may call. [inputSchema] is strict JSON Schema and works with every provider. */
data class ToolSpec(val name: String, val description: String, val inputSchema: JsonObject)

data class ToolCall(val id: String, val name: String, val input: JsonObject)

data class ToolResult(val callId: String, val content: String, val isError: Boolean = false)

enum class TurnEnd {
    /** The model has said what it wanted to say. */
    DONE,

    /** The model waits for the results of its calls. Only then may they be carried out. */
    WANTS_TOOLS,

    /** The answer is incomplete or does not match the schema. Nothing in it may be used. */
    CUT_SHORT,

    /** The model declined to answer. */
    DECLINED,
}

data class AssistantTurn(val text: String, val calls: List<ToolCall>, val end: TurnEnd)

/**
 * A language model, whoever provides it. The implementation keeps the conversation in the provider's own format,
 * because some providers need their earlier answers returned unchanged.
 */
interface AssistantModel {
    fun startConversation(instructions: String, tools: List<ToolSpec>): Conversation

    /** Asks one question and returns an answer that follows [schema], or null when there is no usable answer. */
    suspend fun answerAsJson(instructions: String, question: String, schema: JsonObject): JsonObject?

    interface Conversation {
        suspend fun say(text: String): AssistantTurn
        suspend fun returnResults(results: List<ToolResult>): AssistantTurn
    }
}
