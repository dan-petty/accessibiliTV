package com.danielpetty.accessibilitv.connect.speech

import com.danielpetty.accessibilitv.connect.HomeNetwork
import com.danielpetty.accessibilitv.core.subtitle.SpeechState
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.WebSocket
import okio.ByteString
import java.net.ServerSocket
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpeechCheckTest {
    private val web = MockWebServer()

    @AfterTest
    fun stop() = web.close()

    private fun nemo(port: Int = web.port) = NemoSpeech(HomeNetwork("127.0.0.1"), port, "secret", "en-US")

    private fun check(engine: HomeSpeech, sample: ShortArray) = runBlocking { checkSpeechServer(engine, sample) }

    /** Understands [words] in any sound, and takes [millis] for it. */
    private class PreparedNemo(private val words: String, private val millis: Long = 0) : FakeNemo() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            if ("commit" in text) {
                Thread.sleep(millis)
                understands(words)
            }
            super.onMessage(webSocket, text)
        }
    }

    @Test
    fun `a quick server passes with its words`() {
        val servers = listOf(PreparedNemo("one two"), PreparedNemo("one two three"))
        servers.forEach { web.expect(it) }
        web.start()
        val check = check(nemo(), sound(10.0))
        assertEquals(SpeechState.LISTENING, check.state)
        assertEquals("one two three.", check.words)
        assertTrue(check.timesLive > 1.5, "${check.timesLive} times")
        assertEquals(listOf(32_000, 160_000), servers.map { it.samples })
    }

    @Test
    fun `a slow server shows how slow it is`() {
        web.expect(PreparedNemo("one"))
        web.expect(PreparedNemo("one two", millis = 200))
        web.start()
        val check = check(nemo(), sound(0.1))
        assertEquals("one two.", check.words)
        assertTrue(check.timesLive in 0.01..0.5, "${check.timesLive} times")
    }

    @Test
    fun `a server that ends the connection with its answer passes too`() {
        repeat(2) {
            web.expect(object : FakeWhisperLive() {
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    super.onMessage(webSocket, bytes)
                    if (hasEnded) {
                        shows(" one two", guess = " three")
                        shows(" one two three")
                        finishes()
                    }
                }
            })
        }
        web.start()
        val check = check(WhisperLiveSpeech(HomeNetwork("127.0.0.1"), web.port, "secret", "en-US"), sound(3.0))
        assertEquals(SpeechState.LISTENING, check.state)
        assertEquals("one two three", check.words)
    }

    @Test
    fun `the reason is given when there is no answer`() {
        // A server of another kind does not know the path. WhisperLiveKit says so with 403.
        val answers = mapOf(401 to SpeechState.KEY_REFUSED, 403 to SpeechState.NOT_USABLE, 404 to SpeechState.NOT_USABLE)
        answers.keys.forEach { web.enqueue(MockResponse(code = it)) }
        web.start()
        for (reason in answers.values) assertEquals(SpeechCheck(reason, "", 0.0), check(nemo(), sound(1.0)))
        val nobody = ServerSocket(0).use { it.localPort }
        assertEquals(SpeechCheck(SpeechState.NOT_REACHABLE, "", 0.0), check(nemo(nobody), sound(1.0)))
    }
}
