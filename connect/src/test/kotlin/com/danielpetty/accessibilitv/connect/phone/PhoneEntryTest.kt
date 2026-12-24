package com.danielpetty.accessibilitv.connect.phone

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class PhoneEntryTest {
    private val tv = InetAddress.getByName("127.0.0.1")
    private val fields = listOf(PhoneField("server", "Address of the home server"), PhoneField("token", "Token", secret = true))
    private val typed = mapOf("server" to "http://192.168.1.20:8080", "token" to "Grüße, \"日本語\" \\ 🔑")

    private fun onTheTv(
        fields: List<PhoneField> = this.fields,
        waitsFor: Duration = 1.minutes,
        test: suspend CoroutineScope.(PhoneEntry, Phone) -> Unit,
    ) = runBlocking {
        withTimeout(30.seconds) {
            PhoneEntry(fields, tv, waitsFor).use { test(it, Phone(it.url)) }
        }
    }

    /** Does what the page does, without a browser. Every address [from] 127.0.0.1 on is a device of its own. */
    private class Phone(url: String, private val from: String = "127.0.0.1") {
        private val address = URI(url)
        private val key = Base64.getUrlDecoder().decode(address.fragment)
        val host: String = address.authority

        fun connect(): Socket =
            Socket(InetAddress.getByName(address.host), address.port, InetAddress.getByName(from), 0).apply { soTimeout = 10_000 }

        fun call(request: ByteArray): String = connect().use { it.finish(request) }

        fun call(line: String, vararg headers: String): String =
            call(listOf(line, *headers).joinToString("\r\n", postfix = "\r\n\r\n").toByteArray())

        fun open(): String = call("GET / HTTP/1.1", "Host: $host")

        fun request(message: ByteArray): ByteArray =
            "POST /secret HTTP/1.1\r\nHost: $host\r\nContent-Length: ${message.size}\r\n\r\n".toByteArray() + message

        fun post(message: ByteArray): String = call(request(message))

        fun encrypt(
            typed: Map<String, String>,
            key: ByteArray = this.key,
            boundTo: String = "accessibiliTV phone entry $host",
        ): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
            cipher.updateAAD(boundTo.toByteArray())
            return cipher.iv + cipher.doFinal(Json.encodeToString(typed).toByteArray())
        }
    }

    private fun assertStatus(status: Int, answer: String) = assertContains(answer, Regex("^HTTP/1.1 $status "))

    /** True when the TV hangs up in time. */
    private fun Socket.isCutOff(within: Duration): Boolean = try {
        soTimeout = within.inWholeMilliseconds.toInt()
        getInputStream().read() == -1
    } catch (e: SocketTimeoutException) {
        false
    } catch (e: IOException) {
        true
    }

    @Test
    fun `what was typed on the phone reaches the TV, which then stops listening`() = onTheTv { entry, phone ->
        val message = phone.encrypt(typed)
        assertStatus(200, phone.post(message))
        assertEquals(typed, entry.await())
        assertFailsWith<ConnectException> { phone.post(message) }
    }

    @Test
    fun `what was typed arrives even when the phone hangs up at once`() = onTheTv { entry, phone ->
        phone.connect().use {
            it.setSoLinger(true, 0) // Closing now resets the connection, so the TV cannot answer.
            it.getOutputStream().write(phone.request(phone.encrypt(typed)))
        }
        assertEquals(typed, entry.await())
    }

    @Test
    fun `every entry has its own key, behind the part of the address that is sent`() = onTheTv { entry, _ ->
        assertContains(entry.url, Regex("^http://127\\.0\\.0\\.1:\\d+/#[A-Za-z0-9_-]{43}$"))
        PhoneEntry(fields, tv).use { assertNotEquals(URI(entry.url).fragment, URI(it.url).fragment) }
    }

    @Test
    fun `a message made with another key or for another address is refused, and the TV keeps waiting`() = onTheTv { entry, phone ->
        assertStatus(403, phone.post(phone.encrypt(typed, key = ByteArray(32))))
        assertStatus(403, phone.post(phone.encrypt(typed, boundTo = "accessibiliTV phone entry 127.0.0.1:1")))
        assertStatus(403, phone.post(phone.encrypt(typed - "token")))
        assertStatus(200, phone.post(phone.encrypt(typed)))
        assertEquals(typed, entry.await())
    }

    @Test
    fun `a message that was changed on the way is refused`() = onTheTv { entry, phone ->
        val message = phone.encrypt(typed)
        for (place in listOf(0, 20, message.lastIndex)) {
            assertStatus(403, phone.post(message.copyOf().also { it[place] = (it[place] + 1).toByte() }))
        }
        assertStatus(403, phone.post(message.copyOf(message.size - 1)))
        assertStatus(403, phone.post(message.copyOf(5)))
        assertStatus(200, phone.post(message))
        assertEquals(typed, entry.await())
    }

    @Test
    fun `when several phones send at once, one is accepted and only that one is told so`() = onTheTv { entry, _ ->
        val answers = (1..6).map { number ->
            async(Dispatchers.IO) {
                val typed = mapOf("server" to "$number", "token" to "")
                val phone = Phone(entry.url)
                typed to try { phone.post(phone.encrypt(typed)) } catch (e: IOException) { "" }
            }
        }.awaitAll()
        val accepted = answers.filter { (_, answer) -> answer.startsWith("HTTP/1.1 200 ") }
        assertEquals(accepted.single().first, entry.await())
    }

    @Test
    fun `the page brings everything along and allows nothing from elsewhere`() = onTheTv { _, phone ->
        val (head, page) = phone.open().split("\r\n\r\n", limit = 2)
        assertStatus(200, head)
        val policy = head.lines().single { it.startsWith("Content-Security-Policy: ") }.substringAfter(": ")
        assertEquals(
            "default-src 'none'; script-src; style-src; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
            policy.replace(Regex(" 'sha256-[^']+'"), ""),
        )
        val inline = Regex("<(script|style)>(.*?)</\\1>", RegexOption.DOT_MATCHES_ALL).findAll(page).toList()
        assertEquals(listOf("style", "script", "script"), inline.map { it.groupValues[1] })
        for (part in inline) {
            val hash = MessageDigest.getInstance("SHA-256").digest(part.groupValues[2].toByteArray())
            assertContains(policy, "'sha256-${Base64.getEncoder().encodeToString(hash)}'")
        }
        assertFalse(Regex("\\{\\{|(src|href|action)=|https?:").containsMatchIn(page))
    }

    @Test
    fun `labels and hints cannot break the page`() {
        val field = PhoneField("key", "</script><script>alert(1)</script>", hint = "<!-- \" ' & {{encryption}}", value = "</script>")
        onTheTv(listOf(field)) { _, phone ->
            val list = phone.open().substringAfter("type=\"application/json\">").substringBefore("</script>")
            assertEquals(listOf(field), Json.decodeFromString<List<PhoneField>>(list))
        }
    }

    @Test
    fun `a website that lends its name to the TV gets no page and cannot send`() = onTheTv { _, phone ->
        assertStatus(421, phone.call("GET / HTTP/1.1", "Host: example.com"))
        assertStatus(421, phone.call("GET / HTTP/1.1", "Host: ${phone.host.substringBefore(':')}"))
        assertStatus(421, phone.call("POST /secret HTTP/1.1", "Host: example.com", "Content-Length: 0"))
        assertStatus(400, phone.call("GET / HTTP/1.1"))
        assertStatus(200, phone.call("GET / HTTP/1.1", "hOST:${phone.host}"))
    }

    @Test
    fun `there is nothing else to find`() = onTheTv { _, phone ->
        for (line in listOf("GET /favicon.ico", "GET /secret", "POST /", "DELETE /secret", "GET //", "OPTIONS *")) {
            assertStatus(404, phone.call("$line HTTP/1.1", "Host: ${phone.host}"))
        }
    }

    @Test
    fun `what is no proper request is turned down at once`() = onTheTv { _, phone ->
        val startOfHttps = byteArrayOf(0x16, 0x03, 0x01, 0x02, 0x00, 0x01, 0x00, 0x01, 0x7f)
        phone.connect().use {
            it.getOutputStream().write(startOfHttps)
            assertStatus(400, it.getInputStream().readBytes().decodeToString())
        }
        for (line in listOf("", "hello", "GET /", "GET / HTTP/2.0", "get / HTTP/1.1", "GET  / HTTP/1.1")) {
            assertStatus(400, phone.call(line, "Host: ${phone.host}"))
        }
    }

    @Test
    fun `requests that are too large are turned down before they are read`() = onTheTv { _, phone ->
        assertStatus(431, phone.call(ByteArray(8 * 1024) { 'a'.code.toByte() }))
        assertStatus(413, phone.call("POST /secret HTTP/1.1", "Host: ${phone.host}", "Content-Length: 65537"))
        assertStatus(413, phone.call("POST /secret HTTP/1.1", "Host: ${phone.host}", "Content-Length: -1"))
        assertStatus(400, phone.call("POST /secret HTTP/1.1", "Host: ${phone.host}", "Content-Length: 99999999999"))
        assertStatus(403, phone.post(ByteArray(64 * 1024)))
    }

    @Test
    fun `whoever is silent or slow is cut off, and the TV keeps waiting`() = onTheTv { entry, phone ->
        val silent = phone.connect()
        val unfinished = phone.connect()
        unfinished.getOutputStream().write("POST /secret HTTP/1.1\r\nHost: ${phone.host}\r\nContent-Length: 100\r\n\r\nabc".toByteArray())
        val slow = phone.connect()
        thread(isDaemon = true) {
            try {
                while (true) {
                    slow.getOutputStream().write('a'.code)
                    Thread.sleep(100)
                }
            } catch (e: IOException) {
                // The TV hung up.
            }
        }
        for (socket in listOf(silent, unfinished, slow)) assertTrue(socket.use { it.isCutOff(within = 10.seconds) })
        assertStatus(200, phone.post(phone.encrypt(typed)))
        assertEquals(typed, entry.await())
    }

    @Test
    @DisabledOnOs(OS.MAC, disabledReason = "macOS has only 127.0.0.1")
    fun `a device gets a few tries a second and cannot lock the phone out`() = onTheTv { entry, phone ->
        val stranger = Phone(entry.url, from = "127.0.0.2")
        val start = TimeSource.Monotonic.markNow()
        val answered = List(100) { stranger.post(ByteArray(100)) }.count { it.isNotEmpty() }
        assertTrue(answered in 1..8 * (start.elapsedNow().inWholeSeconds.toInt() + 1), "$answered tries")

        repeat(4) {
            launch(Dispatchers.IO) {
                try {
                    while (true) stranger.post(ByteArray(100))
                } catch (e: IOException) {
                    // The TV has what it wanted and no longer listens.
                }
            }
        }
        assertStatus(200, phone.open())
        assertStatus(200, phone.post(phone.encrypt(typed)))
        assertEquals(typed, entry.await())
    }

    @Test
    @DisabledOnOs(OS.MAC, disabledReason = "macOS has only 127.0.0.1")
    fun `several devices at once get no more tries each than one alone`() = onTheTv { entry, _ ->
        val strangers = (2..4).map { Phone(entry.url, from = "127.0.0.$it") }
        val start = TimeSource.Monotonic.markNow()
        // The TV has no room for all of these, so it cuts some of them off. They count all the same.
        val silent = strangers.flatMap { stranger -> List(8) { stranger.connect() } }
        val answered = (1..50).sumOf { strangers.count { it.post(ByteArray(100)).isNotEmpty() } }
        val tries = silent.size + answered
        assertTrue(tries <= strangers.size * 8 * (start.elapsedNow().inWholeSeconds + 1), "$tries tries")
        silent.forEach { it.close() }
    }

    @Test
    @DisabledOnOs(OS.MAC, disabledReason = "macOS has only 127.0.0.1")
    fun `many devices that call and say nothing cannot lock the phone out`() = onTheTv { entry, phone ->
        val strangers = (2..6).flatMap { device -> List(8) { Phone(entry.url, from = "127.0.0.$device").connect() } }
        assertStatus(200, phone.open())
        assertTrue(strangers.first().isCutOff(within = 1.seconds), "the oldest call makes room")
        assertStatus(200, phone.post(phone.encrypt(typed)))
        assertEquals(typed, entry.await())
        strangers.forEach { it.close() }
    }

    @Test
    @DisabledOnOs(OS.MAC, disabledReason = "macOS has only 127.0.0.1")
    fun `no nonsense makes the TV stop listening`() = onTheTv { entry, phone ->
        val random = Random(1)
        val request = "POST /secret HTTP/1.1\r\nHost: ${phone.host}\r\nContent-Length: 20\r\n\r\n".toByteArray() + ByteArray(20)
        repeat(500) { round ->
            val nonsense = if (round % 5 == 0) random.nextBytes(random.nextInt(300)) else request.copyOf()
            if (nonsense.isNotEmpty()) repeat(random.nextInt(4)) { nonsense[random.nextInt(nonsense.size)] = random.nextInt().toByte() }
            Phone(entry.url, from = "127.0.1.${round % 250 + 1}").call(nonsense)
        }
        assertStatus(200, phone.post(phone.encrypt(typed)))
        assertEquals(typed, entry.await())
    }

    @Test
    fun `the TV stops listening when the time is up`() = onTheTv(waitsFor = 300.milliseconds) { entry, phone ->
        assertNull(entry.await())
        assertFailsWith<ConnectException> { phone.open() }
    }

    @Test
    fun `an entry can be closed before it has begun to listen`() {
        repeat(200) {
            onTheTv { entry, _ ->
                entry.close()
                assertNull(entry.await())
            }
        }
    }

    @Test
    fun `a phone that is still sending when the TV stops waiting is not told that it worked`() = onTheTv { entry, phone ->
        val request = phone.request(phone.encrypt(typed))
        phone.connect().use {
            it.getOutputStream().write(request.copyOf(100))
            assertStatus(200, phone.open()) // The TV takes calls in their order, so it has taken the first one too.
            entry.close()
            assertNull(entry.await())
            assertEquals("", it.finish(request.copyOfRange(100, request.size)))
        }
    }

    @Test
    fun `closing the entry ends the wait and frees the port`() = onTheTv { entry, phone ->
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { entry.await() }
        entry.close()
        assertNull(waiting.await())
        assertFailsWith<ConnectException> { phone.open() }
    }
}

/** Sends the rest of a request and returns everything the TV answers. Blank when it hangs up without a word. */
private fun Socket.finish(request: ByteArray): String = try {
    getOutputStream().write(request)
    shutdownOutput()
    getInputStream().readBytes().decodeToString()
} catch (e: IOException) {
    ""
}
