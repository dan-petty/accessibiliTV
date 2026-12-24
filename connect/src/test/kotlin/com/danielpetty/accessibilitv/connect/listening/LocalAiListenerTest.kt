package com.danielpetty.accessibilitv.connect.listening

import com.danielpetty.accessibilitv.connect.HomeNetwork
import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable
import com.danielpetty.accessibilitv.core.assistant.Trouble
import com.danielpetty.accessibilitv.core.learn.HeardSound
import com.danielpetty.accessibilitv.core.learn.SoundReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.Headers.Companion.headersOf
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartReader
import okio.Buffer
import okio.ByteString
import org.junit.jupiter.api.Timeout
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// Without the limit, a request that never comes or never ends would hang the build and not fail it.
@Timeout(60)
class LocalAiListenerTest {
    private val server = MockWebServer()
    private val home = HomeNetwork("127.0.0.1")
    private val silence = MockResponse.Builder().onResponseStart(SocketEffect.Stall).build()

    @BeforeTest
    fun start() = server.start()

    @AfterTest
    fun stop() = server.close()

    /** The two questions arrive side by side, so every route has its own answer. */
    private fun answer(
        sounds: MockResponse = MockResponse(body = "{}"),
        words: MockResponse = MockResponse(body = "{}"),
        before: () -> Unit = {},
    ) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                before()
                return when (request.url.encodedPath) {
                    "/v1/audio/classification" -> sounds
                    "/v1/audio/transcriptions" -> words
                    else -> MockResponse(code = 404)
                }
            }
        }
    }

    private fun listen(
        samples: ShortArray = ShortArray(160),
        token: String = "lai-0123",
        timeout: Duration = Duration.ofSeconds(30),
    ): SoundReport = runBlocking { LocalAiListener(home, token, server.port, timeout = timeout).listen(samples) }

    private fun troubleOf(token: String = "lai-0123", timeout: Duration = Duration.ofSeconds(30)): Trouble =
        assertFailsWith<AssistantUnavailable> { listen(token = token, timeout = timeout) }.trouble

    @Test
    fun `a recording comes back as sounds and words`() {
        answer(
            sounds = MockResponse(
                body = """{"model":"m","detections":[{"index":426,"label":"Explosion","score":0.87},
                    {"index":0,"label":"Speech","score":0.41}]}""",
            ),
            words = MockResponse(body = """{"segments":[],"words":[],"text":" Get down! ","language":"en","duration":1.5}"""),
        )
        assertEquals(SoundReport(listOf(HeardSound("Explosion", 0.87), HeardSound("Speech", 0.41)), "Get down!"), listen())
    }

    @Test
    fun `both routes get the recording, a model and the token`() {
        answer()
        listen()
        val requests = List(2) { server.takeRequest() }.associateBy { it.url.encodedPath }
        assertEquals(setOf("/v1/audio/classification", "/v1/audio/transcriptions"), requests.keys)
        for (request in requests.values) {
            assertEquals("POST", request.method)
            assertEquals("Bearer lai-0123", request.headers["Authorization"])
        }
        assertEquals(
            mapOf("model" to "parakeet-cpp-bundle-standard", "top_k" to "10"),
            requests.getValue("/v1/audio/classification").fields(),
        )
        assertEquals(
            mapOf("model" to "parakeet-cpp-bundle-standard", "response_format" to "json", "diarize" to "false"),
            requests.getValue("/v1/audio/transcriptions").fields(),
        )
    }

    @Test
    fun `sounds and words can come from two models`() {
        answer()
        runBlocking { LocalAiListener(home, "lai-0123", server.port, soundModel = "hears", speechModel = "writes").listen(ShortArray(160)) }
        val models = List(2) { server.takeRequest() }.associate { it.url.encodedPath to it.fields()["model"] }
        assertEquals(mapOf("/v1/audio/classification" to "hears", "/v1/audio/transcriptions" to "writes"), models)
    }

    @Test
    fun `the recording is sent as a WAV file with the same samples`() {
        answer()
        val samples = ShortArray(1_600) { (it * 40 - 32_000).toShort() }
        listen(samples)
        repeat(2) {
            val file = server.takeRequest().parts().getValue("""form-data; name="file"; filename="sound.wav"""")
            // Java's reader below does not notice a wrong total size or a wrong number of bytes a second. This is what Python's
            // wave module writes in front of 1 600 samples.
            val header = "52494646a40c000057415645666d74201000000001000100803e0000007d00000200100064617461800c0000"
            assertEquals(header, file.substring(0, 44).hex())
            val wav = AudioSystem.getAudioInputStream(ByteArrayInputStream(file.toByteArray()))
            assertTrue(wav.format.matches(AudioFormat(16_000f, 16, 1, true, false)), wav.format.toString())
            assertEquals(1_600L, wav.frameLength)
            val sent = ShortArray(1_600).also { ByteBuffer.wrap(wav.readAllBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
            assertContentEquals(samples, sent)
        }
    }

    @Test
    fun `sounds and words are asked for at the same time`() {
        val both = CyclicBarrier(2)
        answer { both.await(20, TimeUnit.SECONDS) }
        listen()
    }

    @Test
    fun `a silent recording has no sounds and no words`() {
        answer(sounds = MockResponse(body = """{"model":"m","detections":[]}"""), words = MockResponse(body = """{"text":""}"""))
        assertEquals(SoundReport(emptyList(), ""), listen())
    }

    @Test
    fun `missing and unknown fields do no harm`() {
        answer()
        assertEquals(SoundReport(emptyList(), ""), listen())
        answer(
            sounds = MockResponse(
                body = """{"new":1,"detections":[{"label":"Bell","score":0.5,"new":{}},{"label":"Dog"},{"score":0.4},7]}""",
            ),
            words = MockResponse(body = """{"text":null}"""),
        )
        assertEquals(SoundReport(listOf(HeardSound("Bell", 0.5)), ""), listen())
    }

    @Test
    fun `a sound with an impossible score is left out`() {
        val scores = listOf("0", "1", "-0.1", "1.1", "1e999", "\"NaN\"")
        answer(sounds = MockResponse(body = scores.joinToString(",", """{"detections":[""", "]}") { """{"label":"Bell","score":$it}""" }))
        assertEquals(listOf(0.0, 1.0), listen().sounds.map { it.score })
    }

    @Test
    fun `sounds are reported without words when the model for speech is not installed`() {
        val sounds = MockResponse(body = """{"detections":[{"label":"Bell","score":0.5}]}""")
        for (status in listOf(403, 404)) {
            answer(sounds, words = MockResponse(code = status, body = """{"error":{"message":"this key cannot use the model: m"}}"""))
            assertEquals(SoundReport(listOf(HeardSound("Bell", 0.5)), ""), listen(), "$status")
        }
    }

    @Test
    fun `words that could not be written down are not mistaken for silence`() {
        answer(words = MockResponse(code = 500))
        assertEquals(Trouble.REQUEST_REFUSED, troubleOf())
    }

    @Test
    fun `every refusal leads to the hint that fits`() {
        val expected = mapOf(
            401 to Trouble.KEY_REFUSED,
            403 to Trouble.REQUEST_REFUSED,
            404 to Trouble.REQUEST_REFUSED,
            413 to Trouble.REQUEST_REFUSED,
            429 to Trouble.LIMIT_REACHED,
            // From a model that cannot name sounds, or from an engine that does not start.
            500 to Trouble.REQUEST_REFUSED,
            501 to Trouble.REQUEST_REFUSED,
            502 to Trouble.NOT_REACHABLE,
            503 to Trouble.LIMIT_REACHED,
        )
        for ((status, trouble) in expected) {
            answer(sounds = MockResponse(code = status))
            assertEquals(trouble, troubleOf(), "$status")
        }
    }

    @Test
    fun `the reason that LocalAI gives is passed on`() {
        answer(sounds = MockResponse(code = 404, body = """{"error":{"code":404,"message":"model 'm' not found","type":""}}"""))
        assertEquals("LocalAI answered with status 404: model 'm' not found", assertFailsWith<AssistantUnavailable> { listen() }.message)
    }

    @Test
    fun `a port that does not exist is not reachable`() {
        for (port in listOf(0, 80_811)) {
            val mistyped = assertFailsWith<AssistantUnavailable> {
                runBlocking { LocalAiListener(home, "lai-0123", port).listen(ShortArray(160)) }
            }
            assertEquals(Trouble.NOT_REACHABLE, mistyped.trouble)
        }
    }

    @Test
    fun `a token that cannot be sent counts as refused`() {
        assertEquals(Trouble.KEY_REFUSED, troubleOf(token = "Schlüssel"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `an answer from anything but LocalAI is not used`() {
        val others = listOf(
            MockResponse(body = "<html>Welcome to your router</html>"),
            MockResponse(code = 302, headers = headersOf("Location", "/login")),
            MockResponse(body = """{"detections":[],"filler":"${"x".repeat(100_000)}"}"""),
        )
        for (other in others) {
            answer(sounds = other)
            assertEquals(Trouble.NOT_REACHABLE, troubleOf())
        }
    }

    @Test
    fun `a server that does not answer in time is not reachable`() {
        answer(sounds = silence)
        assertEquals(Trouble.NOT_REACHABLE, troubleOf(timeout = Duration.ofMillis(300)))
    }

    @Test
    fun `a model that has to be loaded first is waited for`() {
        // Longer than HomeNetwork waits for a server that says nothing.
        val loading = home.client.readTimeoutMillis + 500L
        answer(sounds = MockResponse.Builder().headersDelay(loading, TimeUnit.MILLISECONDS).body("{}").build())
        assertEquals(SoundReport(emptyList(), ""), listen())
    }

    @Test
    fun `cancelling ends both requests at once`() {
        answer(sounds = silence, words = silence)
        val ended = CountDownLatch(1)
        home.client.dispatcher.idleCallback = Runnable { ended.countDown() }
        runBlocking {
            val listening = launch(Dispatchers.Default) { LocalAiListener(home, "lai-0123", server.port).listen(ShortArray(160)) }
            repeat(2) { server.takeRequest() }
            listening.cancelAndJoin()
        }
        assertTrue(ended.await(10, TimeUnit.SECONDS), "a request was still waiting for its answer")
    }

    /** The parts of the form, each by the header that names it. */
    private fun RecordedRequest.parts(): Map<String, ByteString> {
        val boundary = headers["Content-Type"]!!.toMediaType().parameter("boundary")!!
        return MultipartReader(Buffer().write(body!!), boundary).use { form ->
            generateSequence { form.nextPart() }.associate { it.headers["Content-Disposition"]!! to it.body.readByteString() }
        }
    }

    /** The parts that hold plain text. */
    private fun RecordedRequest.fields(): Map<String, String> =
        parts().filterKeys { "filename" !in it }.entries
            .associate { (header, value) -> header.substringAfter("name=").trim('"') to value.utf8() }
}
