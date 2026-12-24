package com.danielpetty.accessibilitv.connect.speech

import com.danielpetty.accessibilitv.connect.HomeNetwork
import com.danielpetty.accessibilitv.core.subtitle.SpeechSession
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.MockWebServer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class NemoSpeechTest {
    private val web = MockWebServer()
    private val server = FakeNemo()
    private val reported = Reported()
    private var session: SpeechSession? = null

    @AfterTest
    fun stop() {
        session?.close()
        web.close()
    }

    private fun open(): SpeechSession =
        NemoSpeech(HomeNetwork("127.0.0.1"), web.port, "secret", "en-US").open(reported).also { session = it }

    private fun listen(): SpeechSession {
        web.expect(server)
        web.start()
        return open().also { reported.expect("CONNECTING", "LISTENING") }
    }

    @Test
    fun `words appear while they are spoken and the pause finishes the phrase`() {
        val session = listen()
        val request = web.takeRequest()
        assertEquals("/v1/audio/transcriptions/realtime", request.target)
        assertEquals("Bearer secret", request.headers["Authorization"])
        assertEquals(buildJsonObject { put("sample_rate", 16000); put("language", "en-US") }, server.settings)

        session.play(1.0, server)
        server.understands("Hello")
        server.understands("Hello out")
        server.understands("Hello out")
        server.understands("Hello out there")
        reported.expect("heard: Hello", "heard: Hello out", "heard: Hello out there")
        session.pause()
        reported.expect("finished: Hello out there.")
    }

    @Test
    fun `a line that the server sends again replaces the one before`() {
        listen()
        server.understands("I want to fl")
        server.understands("I want to flying")
        server.understands("I went to try it")
        server.understands("I went to try it on")
        reported.expect("heard: I want to fl", "heard: I want to flying", "heard: I went to try it", "heard: I went to try it on")
    }

    @Test
    fun `a word that repeats its own beginning is not taken for a new line`() {
        listen()
        server.understands("Ma")
        server.understands("Mama")
        reported.expect("heard: Ma", "heard: Mama")
    }

    @Test
    fun `the end of a word is not taken for the first word of the line`() {
        listen()
        server.understands("I love sush")
        server.understands("I love sushi and rice")
        reported.expect("heard: I love sush", "heard: I love sushi and rice")
    }

    @Test
    fun `phrases that the server ends by itself follow each other`() {
        listen()
        server.understands("one")
        server.completes("One.")
        server.understands("two")
        server.completes("Two.")
        reported.expect("heard: one", "finished: One.", "heard: two", "finished: Two.")
    }

    @Test
    fun `a model that only takes whole recordings cannot be used`() {
        web.expect(FakeNemo(canStream = false))
        web.start()
        open()
        reported.expect("CONNECTING", "NOT_USABLE")
    }

    @Test
    fun `settings that the server does not accept cannot be used`() {
        listen()
        server.fails("invalid_argument")
        reported.expect("NOT_USABLE")
    }
}
