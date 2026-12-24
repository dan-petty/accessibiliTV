package com.danielpetty.accessibilitv.connect.speech

import com.danielpetty.accessibilitv.connect.parseObject
import com.danielpetty.accessibilitv.core.subtitle.SpeechEvents
import com.danielpetty.accessibilitv.core.subtitle.SpeechState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import okio.ByteString

internal const val SAMPLE_RATE = 16_000

/** Copies sound into pieces of 20 ms. With pieces of 160 ms NeMo-Speech.cpp has been seen to send no more words after a long silence. */
internal fun ShortArray.frames(): List<ShortArray> = indices.step(FRAME).map { copyOfRange(it, minOf(it + FRAME, size)) }

/**
 * One connection to a speech server, from the greeting to the goodbye. Nothing in it outlives the connection, so the next
 * one starts clean. The subclasses know what their server says and what it wants to be told.
 */
internal abstract class SpeechConnection(private val events: SpeechEvents) : WebSocketListener() {
    private val messages = Channel<String>(Channel.UNLIMITED)
    private val ready = CompletableDeferred<Unit>()
    private val ending = CompletableDeferred<SpeechState>()
    private lateinit var socket: WebSocket
    private var timesLate = 0

    /** What was reported of the phrase in progress. */
    var phrase = ""
        private set

    /** Samples that were sent on this connection. */
    protected var sent = 0L
        private set

    /** True when the server was late several times in a row. A single time can be a busy moment. */
    val isBehind: Boolean get() = timesLate >= 4

    /** Ends the phrase in progress. Returns when the server has done its part. */
    abstract suspend fun pause()

    /** Has the server work through all sound it was sent. Returns when it has, unless the server ends the connection with that. */
    abstract suspend fun finish()

    protected abstract fun received(message: JsonObject)

    /** Called before the connection is closed. */
    protected open fun goodbye() = Unit

    /**
     * Connects and lets [talk] speak to the server as soon as it is ready. Returns when either side has ended the
     * connection, with the state that this leaves the engine in.
     */
    suspend fun hold(client: OkHttpClient, request: Request, talk: suspend (SpeechConnection) -> Unit): SpeechState =
        // One thing at a time, because what is sent and what comes back change the same values.
        withContext(Dispatchers.Default.limitedParallelism(1)) {
            socket = client.newWebSocket(request, this@SpeechConnection)
            val talking = launch {
                ready.await()
                talk(this@SpeechConnection)
                end(SpeechState.LISTENING)
            }
            try {
                for (message in messages) parseObject(message)?.let(::received)
                // The words that follow on another connection belong to a new phrase.
                finished(phrase)
                ending.await()
            } finally {
                talking.cancel()
                if (ready.isCompleted) {
                    goodbye()
                    socket.close(1000, null)
                } else {
                    socket.cancel()
                }
            }
        }

    /** Sends sound as soon as the network has room for it. OkHttp does not tell when that is, so it is asked again and again. */
    suspend fun send(samples: ShortArray) {
        while (socket.queueSize() > ROOM) delay(1)
        val bytes = Buffer()
        samples.forEach { bytes.writeShortLe(it.toInt()) }
        send(bytes.readByteString())
        sent += samples.size
    }

    /** Cuts the connection to a server that no longer answers. */
    fun giveUp() {
        socket.cancel()
        end(SpeechState.NOT_REACHABLE)
    }

    protected fun send(text: String) {
        socket.send(text)
    }

    protected fun send(bytes: ByteString) {
        socket.send(bytes)
    }

    /** The server is ready for sound. */
    protected fun ready() {
        ready.complete(Unit)
    }

    protected fun heard(text: String) {
        if (text.isEmpty() && phrase.isEmpty()) return
        phrase = text
        events.heard(text)
    }

    protected fun finished(text: String) {
        if (text.isEmpty() && phrase.isEmpty()) return
        phrase = ""
        events.finished(text)
    }

    /** Seconds of sound that were sent after this many samples. */
    protected fun secondsSince(sample: Long): Double = (sent - sample) / SAMPLE_RATE.toDouble()

    /** Notes how many seconds of sound the server still had to work through when it sent words. */
    protected fun late(seconds: Double) {
        timesLate = if (seconds > 2.5) timesLate + 1 else 0
    }

    /** Ends the connection once all messages that came before have been read. The first reason counts. */
    protected fun end(state: SpeechState) {
        ending.complete(state)
        messages.close()
    }

    // OkHttp calls these from its own threads.

    override fun onMessage(webSocket: WebSocket, text: String) {
        messages.trySend(text)
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = end(
        when (code) {
            // The server has nothing left to do, or closes connections that have been quiet for a while.
            1000, 1001 -> SpeechState.CONNECTING
            1008 -> SpeechState.KEY_REFUSED
            // WhisperLiveKit uses 4400 for settings that it cannot work with.
            1003, 4400 -> SpeechState.NOT_USABLE
            else -> SpeechState.NOT_REACHABLE
        },
    )

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = end(
        when (response?.code) {
            401 -> SpeechState.KEY_REFUSED
            // Something else answers at this port. WhisperLiveKit says 403 to a path that it does not know.
            403, 404 -> SpeechState.NOT_USABLE
            else -> SpeechState.NOT_REACHABLE
        },
    )
}

private const val FRAME = 320

/** Bytes that may wait in the socket, half a second of sound. OkHttp itself would let megabytes pile up. */
private const val ROOM = SAMPLE_RATE

/** Text in a message, or nothing when it is missing. */
internal fun JsonObject.text(name: String): String = (this[name] as? JsonPrimitive)?.contentOrNull.orEmpty()

internal fun JsonObject.number(name: String): Double? = (this[name] as? JsonPrimitive)?.doubleOrNull
