package com.danielpetty.accessibilitv.connect.listening

import com.danielpetty.accessibilitv.connect.HomeNetwork
import com.danielpetty.accessibilitv.core.assistant.AssistantUnavailable
import com.danielpetty.accessibilitv.core.assistant.Trouble
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs

class LocalAiPairingTest {
    private val server = MockWebServer()

    @BeforeTest
    fun start() = server.start()

    @AfterTest
    fun stop() = server.close()

    private fun pair(status: Int, answer: String): PairingResult {
        server.enqueue(MockResponse(code = status, body = answer))
        return runBlocking { LocalAiPairing(HomeNetwork("127.0.0.1"), server.port).pair("7kq3m-x9ptd", "Living room") }
    }

    @Test
    fun `a code becomes a key for this TV`() {
        val result = pair(201, """{"id":"1","name":"Living room","keyPrefix":"lai-0123","allModels":true,"key":"lai-0123456789"}""")
        assertIs<PairingResult.Paired>(result)
        assertEquals("lai-0123456789", result.key)
        assertFalse("lai-" in result.toString(), "the key would end up in logs")

        val request = server.takeRequest()
        assertEquals("POST /api/client/pair", "${request.method} ${request.target}")
        // LocalAI answers any other type as if the code was mistyped.
        assertEquals("application/json; charset=utf-8", request.headers["Content-Type"])
        assertEquals("""{"code":"7kq3m-x9ptd","name":"Living room"}""", request.body?.utf8())
        assertEquals(null, request.headers["Authorization"])
    }

    @Test
    fun `a mistyped code is told apart from a wrong, used or expired one`() {
        assertEquals(PairingResult.Mistyped, pair(400, """{"error":"a pairing code looks like 7KQ3M-X9PTD"}"""))
        assertEquals(PairingResult.Refused, pair(401, """{"error":"invalid or expired pairing code"}"""))
    }

    @Test
    fun `a server that cannot pair says why`() {
        val tooMany = assertFailsWith<AssistantUnavailable> { pair(429, """{"error":"too many attempts, try again later"}""") }
        assertEquals(Trouble.LIMIT_REACHED, tooMany.trouble)
        val signInOff = assertFailsWith<AssistantUnavailable> { pair(409, """{"error":"client pairing needs sign-in to be enabled"}""") }
        assertEquals(Trouble.REQUEST_REFUSED, signInOff.trouble)
        assertEquals("LocalAI answered with status 409: client pairing needs sign-in to be enabled", signInOff.message)
    }

    @Test
    fun `a server that takes too long over its answer is not reachable`() {
        server.enqueue(MockResponse.Builder().code(201).body("""{"key":"lai-0123456789"}""").bodyDelay(2, TimeUnit.SECONDS).build())
        val pairing = LocalAiPairing(HomeNetwork("127.0.0.1"), server.port, timeout = Duration.ofMillis(300))
        val tooSlow = assertFailsWith<AssistantUnavailable> { runBlocking { pairing.pair("7kq3m-x9ptd", "Living room") } }
        assertEquals(Trouble.NOT_REACHABLE, tooSlow.trouble)
    }

    @Test
    fun `a port that does not exist is not reachable`() {
        for (port in listOf(0, 80_811)) {
            val mistyped = assertFailsWith<AssistantUnavailable> {
                runBlocking { LocalAiPairing(HomeNetwork("127.0.0.1"), port).pair("7kq3m-x9ptd", "Living room") }
            }
            assertEquals(Trouble.NOT_REACHABLE, mistyped.trouble)
        }
    }

    @Test
    fun `an answer without a key does not count as paired`() {
        for (answer in listOf("{}", "<html>Welcome to your router</html>", """{"id":"1","key":null}""")) {
            assertEquals(Trouble.NOT_REACHABLE, assertFailsWith<AssistantUnavailable> { pair(200, answer) }.trouble, answer)
        }
    }
}
