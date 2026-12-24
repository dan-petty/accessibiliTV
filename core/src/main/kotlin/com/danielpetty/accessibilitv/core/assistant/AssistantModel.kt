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

/** [calls] can be empty although the model wants tools, namely when none of its calls could be read. It then tries again. */
data class AssistantTurn(val text: String, val calls: List<ToolCall>, val end: TurnEnd)

/** Why a model could not be asked. The TV shows a different hint for each. */
enum class Trouble {
    /** No answer at all: no network, a wrong address, or a server that is not running. */
    NOT_REACHABLE,

    /** The key or token was not accepted. */
    KEY_REFUSED,

    /** The account's limit is used up, or the service is busy. */
    LIMIT_REACHED,

    /** The service understood the request and turned it down, for example because it does not know the model. */
    REQUEST_REFUSED,

    /** It does not answer in time. Live subtitles can only wait for a second or two, a wish can wait for a minute. */
    TOO_SLOW,
}

/** Thrown by an [AssistantModel] when it cannot be asked. [message] is for a log or a details line. */
class AssistantUnavailable(val trouble: Trouble, message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * A language model, whoever provides it. The implementation keeps the conversation in the provider's own format,
 * because some providers need their earlier answers returned unchanged. Every call throws [AssistantUnavailable] when
 * the model cannot be asked.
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
