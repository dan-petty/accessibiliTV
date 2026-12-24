package com.danielpetty.accessibilitv.connect.phone

import okhttp3.HttpUrl
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal class Request(val method: String, val path: String, val body: ByteArray)

/** The server stops as soon as an answer that [isLast] is on its way. */
internal class Response(
    val status: String,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray = ByteArray(0),
    val isLast: Boolean = false,
)

/**
 * A web server that shows a page and takes a message, for the few minutes in which somebody needs it.
 *
 * Every device in the home network can call it. So each, known by its address, gets only a little: one small request per
 * connection, a few connections a second and a few seconds for each. A device that uses up its share takes nothing from
 * the others.
 */
internal class SmallWebServer(address: InetAddress) : AutoCloseable {
    /** Waits for a caller only this long at a time, so that [serve] gets to look at the clock as well. */
    private val listener = ServerSocket(0, 50, address).apply { soTimeout = 250 }

    /** Address and port in the form that browsers send as Host. */
    val authority: String =
        HttpUrl.Builder().scheme("http").host(address.hostAddress).port(listener.localPort).build().toUri().authority

    private class Caller(val socket: Socket) {
        val device: InetAddress = socket.inetAddress
        val since = TimeSource.Monotonic.markNow()
    }

    /** Lets [answer] reply to callers. Returns when [time] is up, after the last answer, or when the server is closed. */
    fun serve(time: Duration, answer: (Request) -> Response) {
        val end = TimeSource.Monotonic.markNow() + time
        val callers = mutableListOf<Caller>()
        while (end.hasNotPassedNow()) {
            val socket = try {
                listener.accept()
            } catch (e: SocketTimeoutException) {
                null
            } catch (e: IOException) {
                break // The server was closed, or the TV has lost its network.
            }
            callers.filter { it.since.elapsedNow() > LONGEST_CALL }.forEach { it.socket.close() }
            callers.removeAll { it.socket.isClosed && it.since.elapsedNow() > SHORTEST_CALL }
            if (socket == null) continue
            if (callers.count { it.device == socket.inetAddress } == CALLS_PER_DEVICE) {
                socket.close()
                continue
            }
            // Many devices at once can fill the server, but whoever comes next still gets in. The call that is cut off for
            // this goes on counting for its device. Otherwise several devices together could call as often as they like.
            val connected = callers.filterNot { it.socket.isClosed }
            if (connected.size == CALLS) connected.first().socket.close()
            callers += Caller(socket)
            thread(name = "phone-entry", isDaemon = true) { talk(socket, answer) }
        }
        close()
        callers.forEach { it.socket.close() }
    }

    override fun close() = listener.close()

    private fun talk(socket: Socket, answer: (Request) -> Response) {
        var isLast = false
        try {
            socket.use {
                val response = respond(it.getInputStream().buffered(), answer)
                isLast = response.isLast
                it.getOutputStream().write(response.toBytes())
            }
        } catch (e: IOException) {
            // The caller hung up or was cut off, so there is nobody left to answer.
        }
        if (isLast) close()
    }

    private fun respond(input: InputStream, answer: (Request) -> Response): Response {
        val badRequest = Response("400 Bad Request")
        val head = input.readHead()
        if (head.length == HEAD_LIMIT) return Response("431 Request Header Fields Too Large")
        val lines = head.split("\r\n")
        val (method, path) = REQUEST_LINE.matchEntire(lines.first())?.destructured ?: return badRequest
        val headers = lines.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        // A website can make its own name lead to the TV. The visitor's browser then calls here, but with that name.
        val host = headers["host"] ?: return badRequest
        if (host != authority) return Response("421 Misdirected Request")
        val length = (headers["content-length"] ?: "0").toIntOrNull() ?: return badRequest
        if (length !in 0..BODY_LIMIT) return Response("413 Content Too Large")
        val body = ByteArray(length)
        DataInputStream(input).readFully(body)
        return answer(Request(method, path, body))
    }

    /**
     * Reads the lines before the body. Stops early at the limit and at anything that is no text: some browsers try
     * HTTPS first and turn to HTTP when that fails, so it has to fail at once.
     */
    private fun InputStream.readHead(): String {
        val head = StringBuilder()
        while (head.length < HEAD_LIMIT && !head.endsWith("\r\n\r\n")) {
            val next = read()
            if (next < ' '.code && next.toChar() !in "\r\n\t") break
            head.append(next.toChar())
        }
        return head.toString()
    }

    private fun Response.toBytes(): ByteArray {
        val all = headers + mapOf("Content-Length" to body.size, "Cache-Control" to "no-store", "Connection" to "close")
        return all.entries.joinToString("\r\n", "HTTP/1.1 $status\r\n", "\r\n\r\n") { "${it.key}: ${it.value}" }.toByteArray() + body
    }

    private companion object {
        /** How many calls one device can have at a time. Browsers open at most six connections to one server. */
        const val CALLS_PER_DEVICE = 8
        const val CALLS = 16

        /** A call counts for this long even when it is over sooner. This is what limits the calls per second. */
        val SHORTEST_CALL = 1.seconds
        val LONGEST_CALL = 5.seconds
        const val HEAD_LIMIT = 8 * 1024
        const val BODY_LIMIT = 64 * 1024
        val REQUEST_LINE = Regex("""([A-Z]+) (\S+) HTTP/1\.[01]""")
    }
}
