package com.danielpetty.accessibilitv.connect.listening

import com.danielpetty.accessibilitv.connect.parseObject
import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable
import com.danielpetty.accessibilitv.core.assistant.Trouble
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resumeWithException

/** LocalAI's answers are far shorter. A longer one comes from something else, and a TV has little memory to spare. */
private const val LONGEST_ANSWER = 64 * 1024L

/** An answer that has arrived completely. */
internal class LocalAiAnswer(val status: Int, private val text: String) {
    /** What was asked for. Throws [AssistantUnavailable] when LocalAI said no, or when something else has answered. */
    fun content(): JsonObject {
        if (status !in 200..299) throw refusal()
        return parseObject(text) ?: throw AssistantUnavailable(Trouble.NOT_REACHABLE, "The answer does not come from LocalAI")
    }

    private fun refusal(): AssistantUnavailable {
        val trouble = when (status) {
            401 -> Trouble.KEY_REFUSED
            429, 503 -> Trouble.LIMIT_REACHED
            // With 403, LocalAI has accepted the key but does not have the model. With 500, and only on some routes with 501, it
            // says that the model cannot do this or that its engine does not start.
            in 400..501 -> Trouble.REQUEST_REFUSED
            else -> Trouble.NOT_REACHABLE
        }
        // Some routes explain themselves with an object, others with plain text.
        val error = parseObject(text)?.get("error")
        val reason = (error as? JsonObject)?.text("message") ?: (error as? JsonPrimitive)?.contentOrNull
        return AssistantUnavailable(trouble, listOfNotNull("LocalAI answered with status $status", reason).joinToString(": "))
    }
}

/** Sends [request] and waits for the whole answer. Hangs up when the coroutine is cancelled. */
internal suspend fun OkHttpClient.ask(request: Request): LocalAiAnswer = try {
    suspendCancellableCoroutine { waiting ->
        val call = newCall(request)
        waiting.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) = waiting.resumeWithException(e)

                // The text is read here, so that cancelling also ends an answer that is still arriving.
                override fun onResponse(call: Call, response: Response) =
                    waiting.resumeWith(runCatching { response.use { it.readCompletely() } })
            },
        )
    }
} catch (e: IOException) {
    throw AssistantUnavailable(Trouble.NOT_REACHABLE, e.message ?: "LocalAI did not answer", e)
}

private fun Response.readCompletely(): LocalAiAnswer {
    val source = body.source()
    if (source.request(LONGEST_ANSWER + 1)) throw IOException("The answer is longer than $LONGEST_ANSWER bytes")
    return LocalAiAnswer(code, source.readUtf8())
}

internal fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
