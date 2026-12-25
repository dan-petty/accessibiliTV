package com.danielpetty.accessibilitv.connect.phone

import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** Does what the page does, without a browser. Every address [from] 127.0.0.1 on is a device of its own. */
internal class Phone(url: String, private val from: String = "127.0.0.1") {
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

/** Sends the rest of a request and returns everything the TV answers. Blank when it hangs up without a word. */
internal fun Socket.finish(request: ByteArray): String = try {
    getOutputStream().write(request)
    shutdownOutput()
    getInputStream().readBytes().decodeToString()
} catch (e: IOException) {
    ""
}
