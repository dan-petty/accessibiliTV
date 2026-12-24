package com.danielpetty.accessibilitv.connect.listening

import com.danielpetty.accessibilitv.connect.HomeNetwork
import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable
import com.danielpetty.accessibilitv.core.assistant.Trouble
import com.danielpetty.accessibilitv.core.learn.HeardSound
import com.danielpetty.accessibilitv.core.learn.SoundAnalyst
import com.danielpetty.accessibilitv.core.learn.SoundReport
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration

/**
 * Lets LocalAI 5.3.1, on a computer in the home, listen to a recording.
 *
 * Sounds and words are two requests that run side by side. LocalAI could answer both at once on /v1/audio/diarization,
 * but it refuses that route to a key from [LocalAiPairing], and it leaves out every sound there that it is less than
 * 40 percent sure of. Recordings of up to ten seconds give the clearest result: in a longer one LocalAI scores every ten
 * seconds and reports the average.
 */
class LocalAiListener(
    private val home: HomeNetwork,
    private val token: String,
    private val port: Int = DEFAULT_PORT,
    private val soundModel: String = DEFAULT_MODEL,
    private val speechModel: String = DEFAULT_MODEL,
    timeout: Duration = Duration.ofSeconds(30),
) : SoundAnalyst {
    // LocalAI is silent until it has finished, so only the time for the whole request can be limited.
    private val client = home.client.newBuilder().readTimeout(Duration.ZERO).callTimeout(timeout).build()

    override suspend fun listen(samples: ShortArray): SoundReport = coroutineScope {
        val recording = samples.toWav().toRequestBody("audio/wav".toMediaType())
        val words = async { wordsIn(recording) }
        SoundReport(soundsIn(recording), words.await())
    }

    private suspend fun soundsIn(recording: RequestBody): List<HeardSound> {
        val answer = ask("/v1/audio/classification", soundModel, recording, "top_k" to "10")
        return (answer.content()["detections"] as? JsonArray).orEmpty().mapNotNull { it.toHeardSound() }
    }

    /** Blank when the model for speech is not installed, because the sounds are worth having without the words. */
    private suspend fun wordsIn(recording: RequestBody): String {
        // Without diarize=false LocalAI would also work out who is speaking, which takes time and is not used.
        val answer = ask("/v1/audio/transcriptions", speechModel, recording, "response_format" to "json", "diarize" to "false")
        // To the key of a paired TV, LocalAI answers 403 for a model that is not installed.
        if (answer.status == 403 || answer.status == 404) return ""
        return answer.content().text("text").orEmpty().trim()
    }

    private suspend fun ask(path: String, model: String, recording: RequestBody, vararg options: Pair<String, String>): LocalAiAnswer {
        // OkHttp throws when it is given such a port or token, and somebody may have typed them by hand.
        if (port !in 1..65_535) throw AssistantUnavailable(Trouble.NOT_REACHABLE, "There is no port $port")
        if (token.any { it !in ' '..'~' }) throw AssistantUnavailable(Trouble.KEY_REFUSED, "The token has characters that cannot be sent")
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "sound.wav", recording)
            .addFormDataPart("model", model)
        options.forEach { (name, value) -> form.addFormDataPart(name, value) }
        val request = Request.Builder().url(home.url(port, path)).header("Authorization", "Bearer $token").post(form.build())
        return client.ask(request.build())
    }

    companion object {
        /** Must match hub/compose.yaml. */
        const val DEFAULT_PORT = 8081

        /** One download that holds a model for sounds and one for speech in 25 European languages. hub/setup.sh installs it. */
        const val DEFAULT_MODEL = "parakeet-cpp-bundle-standard"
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
