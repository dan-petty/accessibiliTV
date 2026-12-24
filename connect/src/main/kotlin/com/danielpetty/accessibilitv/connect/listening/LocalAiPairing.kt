package com.danielpetty.accessibilitv.connect.listening

import com.danielpetty.accessibilitv.connect.HomeNetwork
import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable
import com.danielpetty.accessibilitv.core.assistant.Trouble
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Duration

/** What LocalAI made of a pairing code. The TV shows a different hint for each. */
sealed interface PairingResult {
    /**
     * LocalAI gives out the [key] only this once, so it has to be kept.
     * This is not a data class, because its text would then carry the key into every log.
     */
    class Paired(val key: String) : PairingResult

    /** The text is not shaped like a code, so something was mistyped. This does not use up a try. */
    data object Mistyped : PairingResult

    /** The code is wrong, was used before or has expired. LocalAI does not say which, to help nobody who is guessing. */
    data object Refused : PairingResult
}

/**
 * Exchanges a one-time code for a key, because nobody can be asked to type a key of 68 characters with a remote control.
 *
 * The owner of the computer makes the code with hub/pair.sh. The key belongs to this TV alone. It reaches the few routes
 * of LocalAI 5.3.1 that [LocalAiListener] and a language model need, and the owner can withdraw it at any time.
 */
class LocalAiPairing(
    private val home: HomeNetwork,
    private val port: Int = LocalAiListener.DEFAULT_PORT,
    timeout: Duration = Duration.ofSeconds(30),
) {
    // The limit in home.client is for each piece of an answer, so a server that sends tiny pieces could keep somebody waiting for hours.
    private val client = home.client.newBuilder().callTimeout(timeout).build()

    /**
     * [tvName] is what the owner sees in the list of paired devices.
     *
     * Throws [AssistantUnavailable] when nobody answers, with [Trouble.LIMIT_REACHED] after ten tries within a minute, and
     * with [Trouble.REQUEST_REFUSED] when sign-in is switched off at the server or it has no room for another device.
     */
    suspend fun pair(code: String, tvName: String): PairingResult {
        // OkHttp throws when it is given such a port, and somebody may have typed it by hand.
        if (port !in 1..65_535) throw AssistantUnavailable(Trouble.NOT_REACHABLE, "There is no port $port")
        val body = buildJsonObject {
            put("code", code)
            put("name", tvName)
        }
        val request = Request.Builder()
            .url(home.url(port, "/api/client/pair"))
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val answer = client.ask(request)
        if (answer.status == 400) return PairingResult.Mistyped
        if (answer.status == 401) return PairingResult.Refused
        val key = answer.content().text("key")
        return PairingResult.Paired(key ?: throw AssistantUnavailable(Trouble.NOT_REACHABLE, "The answer does not come from LocalAI"))
    }
}
