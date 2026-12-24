package com.danielpetty.accessibilitv.connect.speech

import com.danielpetty.accessibilitv.connect.HomeNetwork
import com.danielpetty.accessibilitv.core.subtitle.SpeechSession
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class WhisperLiveSpeechTest {
    private val web = MockWebServer()
    private val server = FakeWhisperLive()
    private val reported = Reported()
    private var session: SpeechSession? = null

    @AfterTest
    fun stop() {
        session?.close()
        web.close()
    }

    private fun open(vararg servers: FakeWhisperLive, language: String = "en-US"): SpeechSession {
        servers.forEach { web.expect(it) }
        web.start()
        return WhisperLiveSpeech(HomeNetwork("127.0.0.1"), web.port, "secret", language).open(reported).also { session = it }
    }

    private fun listen(vararg servers: FakeWhisperLive = arrayOf(server), language: String = "en-US"): SpeechSession =
        open(*servers, language = language).also { reported.expect("CONNECTING", "LISTENING") }

    @Test
    fun `confirmed words and the guess after them make up the phrase`() {
        val session = listen()
        val request = web.takeRequest()
        assertEquals("/asr?mode=diff&language=en", request.target)
        assertEquals("Bearer secret", request.headers["Authorization"])
        session.play(0.5, server)

        server.shows(guess = " Hello")
        server.shows(" Hello", guess = " out hair")
        server.shows(" Hello out", guess = "there", secondsBehind = 0.4)
        server.shows(" Hello out", guess = "there", secondsBehind = 0.3)
        reported.expect("heard: Hello", "heard: Hello out hair", "heard: Hello out there")
        session.pause()
        reported.expect("finished: Hello out there")
    }

    @Test
    fun `words that the server confirms after the pause are not said twice`() {
        val session = listen()
        server.shows(" We were", guess = " out there")
        reported.expect("heard: We were out there")
        session.pause()
        reported.expect("finished: We were out there")

        server.shows(" We were out", guess = " there. And then")
        server.shows(" We were out there. And", guess = " then it")
        reported.expect("heard: And then", "heard: And then it")
        session.pause()
        reported.expect("finished: And then it")
    }

    @Test
    fun `a word that has changed since the pause is shown again`() {
        val session = listen()
        server.shows(guess = " He was there")
        reported.expect("heard: He was there")
        session.pause()
        reported.expect("finished: He was there")
        server.shows(guess = " He was therefore late")
        reported.expect("heard: He was therefore late")
    }

    @Test
    fun `the same word after a long silence is a new word`() {
        val session = listen()
        server.shows(guess = " Yes")
        reported.expect("heard: Yes")
        session.pause()
        reported.expect("finished: Yes")
        // The server gives up what it was not sure of and notes the silence.
        server.shows("")
        server.shows("", guess = " Yes, we do")
        reported.expect("heard: Yes, we do")
    }

    @Test
    fun `a phrase that is confirmed only in part does not hide the next one`() {
        val session = listen()
        server.shows(guess = " We do")
        reported.expect("heard: We do")
        session.pause()
        reported.expect("finished: We do")
        server.shows(" We")
        server.shows(" We", "", guess = " We went")
        reported.expect("heard: We went")
    }

    @Test
    fun `scripts without spaces stay without them`() {
        val session = listen(language = "ja-JP")
        server.shows("こんにちは", guess = "世界")
        reported.expect("heard: こんにちは世界")
        session.pause()
        reported.expect("finished: こんにちは世界")
        server.shows("こんにちは世界", guess = "。元気ですか")
        reported.expect("heard: 元気ですか")
    }

    @Test
    fun `words are not lost or repeated when the server forgets old ones`() {
        listen()
        server.shows(" One.", "", " Two.", "", " Three four")
        server.shows(" One.", "", " Two.", "", " Three four five")
        server.shows(" Two.", "", " Three four five six")
        server.shows(" four five six seven")
        reported.expect("heard: One. Two. Three four", "heard: One. Two. Three four five")
        reported.expect("heard: One. Two. Three four five six", "heard: One. Two. Three four five six seven")
    }

    @Test
    fun `a message with impossible numbers does no harm`() {
        val confused = object : FakeWhisperLive() {
            fun confuses() = say("diff") { put("n_lines", -1); put("lines_pruned", -1); put("buffer_transcription", " Hello") }
        }
        listen(confused)
        confused.confuses()
        reported.expect("heard: Hello")
    }

    @Test
    fun `a server that stays behind is asked to finish and close the session`() {
        val session = listen()
        // The backlog of a server also grows while nobody speaks. That is no reason to worry.
        server.shows(" One")
        for (tenths in 1..50) server.shows(" One", secondsBehind = tenths / 10.0)
        server.shows(" One two")
        reported.expect("heard: One", "heard: One two")

        for (more in 1..4) {
            session.play(1.5, server)
            server.shows(" One two" + " and more".repeat(more), secondsBehind = 3.0)
            reported.expect("heard: One two" + " and more".repeat(more))
        }
        session.hear(sound(0.02))
        reported.expect("BEHIND")
        server.await("the end of the sound") { server.hasEnded }
        server.shows(" One two" + " and more".repeat(4) + " again")
        server.finishes()
        val phrase = "One two and more and more and more and more again"
        reported.expect("heard: $phrase", "finished: $phrase", "CONNECTING")
    }

    @Test
    fun `a server that has lost count of the sound is not taken for a slow one`() {
        val session = listen()
        session.play(3.0, server)
        for (more in 1..8) {
            server.shows(" One" + " and more".repeat(more), secondsBehind = 3.0)
            reported.expect("heard: One" + " and more".repeat(more))
            session.play(0.5, server)
        }
        assertEquals(0, reported.count)
    }

    @Test
    fun `a session that was ended because it was quiet is opened again`() {
        val next = FakeWhisperLive()
        val session = listen(server, next)
        server.close(1001)
        reported.expect("CONNECTING", "LISTENING")
        session.play(0.5, next)
    }

    @Test
    fun `a server that does not take raw sound cannot be used`() {
        open(FakeWhisperLive(takesRawSound = false))
        reported.expect("CONNECTING", "NOT_USABLE")
    }

    @Test
    fun `a language goes by the name that Whisper has for it, however it is written`() {
        web.start()
        for ((tag, name) in mapOf("pt-BR" to "pt", "DE-de" to "de", "nb-NO" to "no", "fil-PH" to "tl", "jv-ID" to "jw")) {
            web.enqueue(MockResponse(code = 404))
            WhisperLiveSpeech(HomeNetwork("127.0.0.1"), web.port, "secret", tag).open(reported).use {
                assertEquals("/asr?mode=diff&language=$name", web.takeRequest().target)
            }
        }
    }

    @Test
    fun `a language that the server does not know cannot be used`() {
        val picky = object : FakeWhisperLive() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.close(4400, "invalid session parameters")
            }
        }
        open(picky, language = "nb-NO")
        reported.expect("CONNECTING", "NOT_USABLE")
        assertEquals("/asr?mode=diff&language=no", web.takeRequest().target)
        assertEquals(0, reported.count)
    }
}
