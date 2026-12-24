package com.danielpetty.accessibilitv.connect.speech

import com.danielpetty.accessibilitv.connect.HomeNetwork
import com.danielpetty.accessibilitv.core.subtitle.SpeechEvents
import com.danielpetty.accessibilitv.core.subtitle.SpeechSession
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okio.ByteString
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** What every server in the home has in common, tried with one of them. */
class HomeSpeechTest {
    private val web = MockWebServer()
    private val server = FakeNemo()
    private val reported = Reported()
    private var session: SpeechSession? = null

    @AfterTest
    fun stop() {
        session?.close()
        web.close()
    }

    private fun open(events: SpeechEvents = reported): SpeechSession =
        NemoSpeech(HomeNetwork("127.0.0.1"), web.port, "secret", "en-US").open(events).also { session = it }

    private fun listen(to: FakeNemo = server, port: Int = 0): SpeechSession {
        web.expect(to)
        web.start(port)
        return open().also { reported.expect("CONNECTING", "LISTENING") }
    }

    /** Sound of level 5 that was played while the server could not hear it would only bring late subtitles. */
    private fun SpeechSession.expectNoOldSound(at: FakeServer) {
        hear(sound(0.02, level = 7))
        at.await("the new sound") { 7 in at.pieces }
        assertFalse(5 in at.pieces)
    }

    @Test
    fun `a pause is only passed on when there was sound before it`() {
        val session = listen()
        session.pause()
        session.play(0.5, server)
        session.pause()
        session.pause()
        session.play(1.0, server)
        session.pause()
        server.await("the second pause") { server.commits.size == 2 }
        assertEquals(listOf(8_000, 24_000), server.commits)
        assertEquals(0, reported.count)
    }

    @Test
    fun `a pause gets through even when the sound around it has to be left out`() {
        val tvIsBusy = CountDownLatch(1)
        web.expect(server)
        web.start()
        val session = open(object : SpeechEvents by reported {
            override fun heard(phrase: String) {
                reported.heard(phrase)
                tvIsBusy.await(15, TimeUnit.SECONDS)
            }
        })
        reported.expect("CONNECTING", "LISTENING")
        session.play(0.5, server)
        server.understands("Hello")
        reported.expect("heard: Hello")
        session.hear(sound(0.1))
        session.pause()
        session.hear(sound(10.0))
        session.hear(sound(0.02, level = 7))
        tvIsBusy.countDown()
        reported.expect("finished: Hello.")
        server.await("the newest sound") { 7 in server.pieces }
        assertEquals(1, server.commits.size)
        assertTrue(server.samples < 17_000, "half a second at most has waited")
    }

    @Test
    fun `music without words changes nothing, however long it lasts`() {
        val server = object : FakeNemo() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                super.onMessage(webSocket, text)
                if (commits.isNotEmpty()) understands("Hello")
            }
        }
        val session = listen(server)
        val playing = AtomicBoolean(true)
        val music = thread { while (playing.get()) session.hear(sound(0.02)) }
        // A server only collects so much sound, and nobody pauses where nobody speaks.
        server.await("a pause after two minutes") { server.commits.isNotEmpty() }
        reported.expect("heard: Hello")
        // Another one now would cut the phrase in two.
        server.awaitSound(2 * server.commits.first() + 16_000)
        playing.set(false)
        music.join()
        assertEquals(1, server.commits.size)
    }

    @Test
    fun `complete silence is not sent for longer than half a second`() {
        val session = listen()
        session.play(0.4, server, level = 0)
        session.hear(sound(60.0, level = 0))
        session.hear(sound(0.02, level = 7))
        server.await("the sound after the silence") { 7 in server.pieces }
        assertEquals(8_000 + 320, server.samples)
    }

    @Test
    fun `a server that stays behind is given time to catch up`() {
        val slow = FakeNemo(answersCommits = false)
        val session = listen(slow)
        session.play(4.0, slow)
        // A single busy moment does not count.
        for ((words, behind) in listOf(3.0, 3.0, 3.0, 0.5, 3.0, 3.0, 3.0, 3.0).withIndex()) {
            session.play(0.1, slow)
            slow.understands("So" + " and so".repeat(words), behind)
            reported.expect("heard: So" + " and so".repeat(words))
        }
        session.hear(sound(0.02))
        reported.expect("BEHIND")
        slow.await("the question whether it has caught up") { slow.commits.size == 1 }

        session.hear(sound(0.5, level = 5))
        slow.completes("So that was it.")
        slow.answerCommit()
        reported.expect("finished: So that was it.", "LISTENING")
        session.expectNoOldSound(at = slow)

        // Two seconds are not good, but better than a gap.
        session.play(3.0, slow)
        for (words in 0..4) {
            slow.understands("Then" + " and then".repeat(words), secondsBehind = 2.0)
            reported.expect("heard: Then" + " and then".repeat(words))
        }
        session.play(0.5, slow)
        assertEquals(0, reported.count)
    }

    @Test
    fun `a server that fails is tried again after longer and longer waits, one that can never work is not`() {
        web.enqueue(MockResponse(code = 401))
        web.enqueue(MockResponse(code = 404))
        web.start()
        for (reason in listOf("KEY_REFUSED", "NOT_USABLE")) {
            val refused = Reported()
            open(refused)
            refused.expect("CONNECTING", reason)
        }

        MockWebServer().use { failing ->
            failing.enqueue(MockResponse(code = 503))
            failing.expect(object : FakeNemo() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    super.onOpen(webSocket, response)
                    fails("unavailable")
                }
            })
            failing.expect(server)
            failing.start()
            val start = TimeSource.Monotonic.markNow()
            NemoSpeech(HomeNetwork("127.0.0.1"), failing.port, "secret", "en-US").open(reported).use {
                reported.expect("CONNECTING", "NOT_REACHABLE", "LISTENING")
            }
            assertTrue(start.elapsedNow() > 2.3.seconds, "one second and two seconds, each a fifth shorter at most")
        }
        assertEquals(2, web.requestCount)
    }

    @Test
    fun `a token can also be refused after the greeting`() {
        web.expect(object : FakeNemo() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.close(1008, "invalid bearer token")
            }
        })
        web.start()
        open()
        reported.expect("CONNECTING", "KEY_REFUSED")
    }

    @Test
    fun `space around a token does not matter, but one that cannot be sent counts as refused`() {
        web.expect(server)
        web.start()
        NemoSpeech(HomeNetwork("127.0.0.1"), web.port, " secret\n", "en-US").open(reported).use { reported.expect("CONNECTING", "LISTENING") }
        assertEquals("Bearer secret", web.takeRequest().headers["Authorization"])
        NemoSpeech(HomeNetwork("127.0.0.1"), web.port, "sécret", "en-US").open(reported).use { reported.expect("CONNECTING", "KEY_REFUSED") }
        assertEquals(1, web.requestCount)
    }

    @Test
    fun `a server that comes back is found again`() {
        // Only a server that was started with a fixed port leaves it free for the next one at once.
        val port = ServerSocket(0).use { it.localPort }
        val session = listen(port = port)
        session.play(0.5, server)
        server.understands("Hello out")
        reported.expect("heard: Hello out")
        web.close()
        reported.expect("finished: Hello out", "NOT_REACHABLE")

        session.hear(sound(0.5, level = 5))
        val returned = FakeNemo()
        MockWebServer().use { web ->
            web.expect(returned)
            web.start(port)
            reported.expect("LISTENING")
            session.expectNoOldSound(at = returned)
            returned.understands("there")
            reported.expect("heard: there")
        }
    }

    @Test
    fun `closing says goodbye to the server`() {
        val session = listen()
        session.play(0.5, server)
        session.close()
        server.await("the goodbye") { server.closeCode != null }
        assertEquals(1000, server.closeCode)
        assertEquals(listOf(8_000), server.commits)
    }

    @Test
    fun `nothing is reported after closing, not even words that have already arrived`() {
        val moreIsComing = CountDownLatch(1)
        web.expect(server)
        web.start()
        open(object : SpeechEvents by reported {
            override fun heard(phrase: String) {
                reported.heard(phrase)
                moreIsComing.await(15, TimeUnit.SECONDS)
                session?.close()
                // Nothing shows from outside when the rest has arrived, so it is given some time.
                Thread.sleep(200)
            }
        })
        reported.expect("CONNECTING", "LISTENING")
        for (number in 1..3) {
            server.understands("Number $number")
            server.completes("Number $number.")
        }
        moreIsComing.countDown()
        server.await("the goodbye") { server.closeCode != null }
        reported.expect("heard: Number 1")
        assertEquals(0, reported.count)
    }

    @Test
    fun `closing waits for a report that is just being made`() {
        val isReporting = CountDownLatch(1)
        val mayGoOn = CountDownLatch(1)
        web.expect(server)
        web.start()
        val session = open(object : SpeechEvents by reported {
            override fun heard(phrase: String) {
                isReporting.countDown()
                mayGoOn.await(15, TimeUnit.SECONDS)
            }
        })
        reported.expect("CONNECTING", "LISTENING")
        server.understands("Hello")
        isReporting.await(15, TimeUnit.SECONDS)
        val closing = thread { session.close() }
        closing.join(200)
        assertTrue(closing.isAlive)
        mayGoOn.countDown()
        closing.join(15_000)
        assertFalse(closing.isAlive)
    }

    @Test
    fun `closing while the connection is being made reports nothing more`() {
        web.enqueue(MockResponse.Builder().webSocketUpgrade(server).headersDelay(1, TimeUnit.MINUTES).build())
        web.start()
        val session = open()
        web.takeRequest()
        session.close()
        web.close()
        reported.expect("CONNECTING")
        assertEquals(0, reported.count)
    }

    @Test
    fun `when sound comes too fast the oldest is left out`() {
        val session = listen()
        val last = 30_000
        thread { for (level in 1..last) session.hear(sound(0.02, level)) }
        server.await("the newest sound") { server.pieces.lastOrNull() == last }
        assertEquals(server.pieces.sorted(), server.pieces)
    }

    @Test
    fun `a server that stops listening or answering never holds up the sound and is left in the end`() {
        // Both are given several seconds, so they are tried at the same time.
        val withoutAnswers = FakeNemo(answersCommits = false)
        val released = CountDownLatch(1)
        web.expect(withoutAnswers)
        web.expect(object : FakeNemo() {
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = released.await()
        })
        web.start()

        val waiting = Reported()
        val unanswered = open(waiting)
        waiting.expect("CONNECTING", "LISTENING")
        unanswered.play(0.5, withoutAnswers)
        unanswered.pause()

        val session = open()
        reported.expect("CONNECTING", "LISTENING")
        val playing = AtomicBoolean(true)
        val tv = thread { while (playing.get()) session.hear(sound(0.02)) }
        reported.expect("BEHIND")
        playing.set(false)
        tv.join(10_000)
        assertFalse(tv.isAlive)

        waiting.expect("NOT_REACHABLE")
        unanswered.close()
        reported.expect("NOT_REACHABLE")
        released.countDown()
    }
}
