package com.danielpetty.accessibilitv.connect.listening

import com.danielpetty.accessibilitv.connect.HomeNetwork
import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable
import com.danielpetty.accessibilitv.core.assistant.Trouble
import com.danielpetty.accessibilitv.core.learn.HeardSound
import com.danielpetty.accessibilitv.core.learn.SoundAnalyst
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration

/**
 * Lets LocalAI 5.3.1, on a computer in the home, name the sounds in a recording. Up to ten seconds give the clearest result:
 * in a longer recording every ten seconds are scored, and the average is reported.
 */
class LocalAiListener(
    private val home: HomeNetwork,
    private val token: String,
    private val port: Int = DEFAULT_PORT,
    timeout: Duration = Duration.ofSeconds(30),
) : SoundAnalyst {
    // LocalAI is silent until it has finished, so only the time for the whole request can be limited.
    private val client = home.client.newBuilder().readTimeout(Duration.ZERO).callTimeout(timeout).build()

    override suspend fun listen(samples: ShortArray): List<HeardSound> {
        // OkHttp throws when it is given such a port or token, and somebody may have typed them by hand.
        if (port !in 1..65_535) throw AssistantUnavailable(Trouble.NOT_REACHABLE, "There is no port $port")
        if (token.any { it !in ' '..'~' }) throw AssistantUnavailable(Trouble.KEY_REFUSED, "The token has characters that cannot be sent")
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "sound.wav", samples.toWav().toRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", MODEL)
            .addFormDataPart("top_k", "10")
            .build()
        val request = Request.Builder().url(home.url(port, "/v1/audio/classification")).header("Authorization", "Bearer $token").post(form).build()
        return (client.ask(request).content()["detections"] as? JsonArray).orEmpty().mapNotNull { it.toHeardSound() }
    }

    companion object {
        /** Must match hub/compose.yaml. */
        const val DEFAULT_PORT = 8081

        /** Knows the 527 kinds of sound in Google's AudioSet list. hub/setup.sh installs it. */
        const val MODEL = "ced-small-f16"
    }
}

private fun JsonElement.toHeardSound(): HeardSound? {
    val sound = this as? JsonObject ?: return null
    val score = (sound["score"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it in 0.0..1.0 } ?: return null
    return HeardSound(sound.text("label") ?: return null, score)
}

/** A WAV file with 16 000 samples a second in one channel. */
private fun ShortArray.toWav(): ByteArray {
    val soundBytes = size * 2
    val file = ByteBuffer.allocate(44 + soundBytes).order(ByteOrder.LITTLE_ENDIAN)
    file.put("RIFF".encodeToByteArray()).putInt(36 + soundBytes).put("WAVE".encodeToByteArray())
    // Length of the format, uncompressed, one channel, samples and bytes a second, bytes and bits of a sample.
    file.put("fmt ".encodeToByteArray()).putInt(16).putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
    file.put("data".encodeToByteArray()).putInt(soundBytes)
    file.asShortBuffer().put(this)
    return file.array()
}
