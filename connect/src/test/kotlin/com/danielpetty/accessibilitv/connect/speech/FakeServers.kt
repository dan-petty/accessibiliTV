package com.danielpetty.accessibilitv.connect.speech

import com.danielpetty.accessibilitv.core.subtitle.SpeechEvents
import com.danielpetty.accessibilitv.core.subtitle.SpeechSession
import com.danielpetty.accessibilitv.core.subtitle.SpeechState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.roundToInt
import kotlin.test.assertEquals

/** Keeps what an engine reports, in the order in which it came. */
internal class Reported : SpeechEvents {
    private val reports = LinkedBlockingQueue<String>()
    private val reporting = AtomicBoolean()

    override fun heard(phrase: String) = keep("heard: $phrase")
    override fun finished(phrase: String) = keep("finished: $phrase")
    override fun stateChanged(state: SpeechState) = keep(state.name)

    val count: Int get() = reports.size

    /** Waits for these reports. Any other in between is an error. */
    fun expect(vararg expected: String) = expected.forEach { assertEquals(it, reports.poll(15, TimeUnit.SECONDS)) }

    private fun keep(report: String) {
        if (!reporting.compareAndSet(false, true)) reports += "two reports at once"
        reports += report
        reporting.set(false)
    }
}

/** The server's end of one connection. It listens on a thread of its own, while the test tells it what to say. */
internal abstract class FakeServer : WebSocketListener() {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private lateinit var socket: WebSocket

    /** Samples that have arrived. */
    var samples = 0
        private set

    /** The first sample of every piece of sound. */
    val pieces = mutableListOf<Int>()

    /** What the TV closed the connection with. */
    var closeCode: Int? = null
        private set

    override fun onOpen(webSocket: WebSocket, response: Response) {
        socket = webSocket
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) = change {
        samples += bytes.size / 2
        pieces += bytes.asByteBuffer().order(ByteOrder.LITTLE_ENDIAN).short.toInt()
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(code, null)
        change { closeCode = code }
    }

    fun close(code: Int) {
        socket.close(code, null)
    }

    fun awaitSound(total: Int) = await("$total samples") { samples >= total }

    fun await(what: String, condition: () -> Boolean) = lock.withLock {
        var left = TimeUnit.SECONDS.toNanos(15)
        while (!condition()) {
            check(left > 0) { "$what never came" }
            left = changed.awaitNanos(left)
        }
    }

    protected fun change(action: () -> Unit) = lock.withLock {
        action()
        changed.signalAll()
    }

    protected fun say(type: String, content: JsonObjectBuilder.() -> Unit = {}) {
        socket.send(buildJsonObject { put("type", type); content() }.toString())
    }
}

/** Speaks like server/http/http_server.cpp of NeMo-Speech.cpp 0.4.0. */
internal open class FakeNemo(private val canStream: Boolean = true, private val answersCommits: Boolean = true) : FakeServer() {
    var settings: JsonObject? = null
        private set

    /** How many samples had arrived at each commit. */
    val commits = mutableListOf<Int>()

    private var line = ""
    private var countsFrom = 0

    override fun onOpen(webSocket: WebSocket, response: Response) {
        super.onOpen(webSocket, response)
        if (!canStream) {
            fails("streaming_unsupported")
            return close(1003)
        }
        say("session.created") {
            putJsonObject("session") { put("input_audio_format", "pcm16"); put("sample_rate", 16000); put("model", "nemotron-en") }
        }
    }

    override fun onMessage(webSocket: WebSocket, text: String) = change {
        val message = Json.parseToJsonElement(text).jsonObject
        when (message.text("type")) {
            "session.update" -> {
                settings = message.getValue("session").jsonObject
                say("session.updated") { put("session", settings!!) }
            }
            "input_audio_buffer.commit" -> {
                commits += samples
                if (answersCommits) answerCommit()
            }
        }
    }

    /** The server's view of the line. It sends what is new, or the whole line when the start is not what it was. */
    fun understands(line: String, secondsBehind: Double = 0.2) = change {
        say("conversation.item.input_audio_transcription.delta") {
            put("delta", if (line.startsWith(this@FakeNemo.line)) line.drop(this@FakeNemo.line.length) else line)
            put("audio_processed", (samples - countsFrom) / 16000.0 - secondsBehind)
        }
        this.line = line
    }

    fun completes(line: String) = change {
        say("conversation.item.input_audio_transcription.completed") {
            put("transcript", line)
            put("audio_processed", (samples - countsFrom) / 16000.0)
        }
        this.line = ""
    }

    /** Finishes the line with a full stop, as the real server does. */
    fun answerCommit() = change {
        completes(if (line.isEmpty()) "" else "$line.")
        countsFrom = samples
        say("input_audio_buffer.committed")
    }

    fun fails(code: String) = say("error") {
        putJsonObject("error") { put("message", "something went wrong"); put("type", "server_error"); put("code", code) }
    }
}

/** Speaks like whisperlivekit/basic_server.py and diff_protocol.py of WhisperLiveKit 0.2.29. */
internal open class FakeWhisperLive(private val takesRawSound: Boolean = true) : FakeServer() {
    private var lines = emptyList<JsonObject>()
    private var updates = 0

    /** True when the TV has sent the empty piece of sound that ends a session. */
    var hasEnded = false
        private set

    override fun onOpen(webSocket: WebSocket, response: Response) {
        super.onOpen(webSocket, response)
        say("config") { put("useAudioWorklet", takesRawSound); put("mode", "diff") }
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) =
        if (bytes.size == 0) change { hasEnded = true } else super.onMessage(webSocket, bytes)

    /** Sends all lines the first time and after that only what has changed. An empty line stands for a long silence. */
    fun shows(vararg texts: String, guess: String = "", secondsBehind: Double = 0.2) = change {
        val now = texts.map { buildJsonObject { put("speaker", if (it.isEmpty()) -2 else 1); put("text", it) } }
        updates++
        val pruned = if (now.isEmpty()) lines.size else lines.indexOf(now.first()).let { if (it < 0) lines.size else it }
        val same = lines.drop(pruned).zip(now).takeWhile { (before, after) -> before == after }.size
        say(if (updates == 1) "snapshot" else "diff") {
            put("seq", updates)
            put("status", "active_transcription")
            if (updates == 1) {
                put("lines", JsonArray(now))
            } else {
                put("n_lines", now.size)
                if (pruned > 0) put("lines_pruned", pruned)
                if (same < now.size) put("new_lines", JsonArray(now.drop(same)))
            }
            put("buffer_transcription", guess)
            put("remaining_time_transcription_processing", secondsBehind)
        }
        lines = now
    }

    fun finishes() {
        say("ready_to_stop")
        close(1000)
    }
}

internal fun MockWebServer.expect(connection: FakeServer) = enqueue(MockResponse.Builder().webSocketUpgrade(connection).build())

internal fun sound(seconds: Double, level: Int = 1000) = ShortArray((seconds * SAMPLE_RATE).roundToInt()) { level.toShort() }

/** Plays sound no faster than the server receives it. Half a second at most is on its way, so nothing is dropped. */
internal fun SpeechSession.play(seconds: Double, to: FakeServer, level: Int = 1000) {
    val piece = sound(0.1, level)
    var played = to.samples
    repeat((seconds * 10).roundToInt()) {
        to.awaitSound(played - 4 * piece.size)
        hear(piece)
        played += piece.size
    }
    to.awaitSound(played)
}
