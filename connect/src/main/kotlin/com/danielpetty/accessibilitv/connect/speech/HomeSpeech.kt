package com.danielpetty.accessibilitv.connect.speech

import com.danielpetty.accessibilitv.connect.HomeNetwork
import com.danielpetty.accessibilitv.core.subtitle.SpeechEngine
import com.danielpetty.accessibilitv.core.subtitle.SpeechEvents
import com.danielpetty.accessibilitv.core.subtitle.SpeechSession
import com.danielpetty.accessibilitv.core.subtitle.SpeechState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.Request
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Speech recognition on a computer in the home, over one connection that stays open for as long as the TV listens. */
abstract class HomeSpeech internal constructor(private val home: HomeNetwork, private val url: HttpUrl, token: String) : SpeechEngine {
    private val token = token.trim()

    internal abstract fun newConnection(events: SpeechEvents): SpeechConnection

    /**
     * Connects once, and returns when the connection has ended. A server that takes longer than [ping] to answer one is given
     * up. NeMo-Speech.cpp first works through all sound that came before, so a long recording is better played without pings.
     */
    internal suspend fun connect(
        events: SpeechEvents,
        ping: Duration = Duration.ZERO,
        talk: suspend (SpeechConnection) -> Unit,
    ): SpeechState {
        // OkHttp throws when it is given such a token, and somebody may have typed it by hand.
        if (token.any { it !in ' '..'~' }) return SpeechState.KEY_REFUSED
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
        return newConnection(events).hold(home.client.newBuilder().pingInterval(ping).build(), request, talk)
    }

    override fun open(events: SpeechEvents): SpeechSession = LiveSpeech(this, events)
}

/** Hands live sound to the server, and finds the way back when the connection is lost. */
private class LiveSpeech(private val engine: HomeSpeech, events: SpeechEvents) : SpeechSession {
    /**
     * A piece of sound, or none when a pause has just begun. It knows how many [pauses] there have been, because one that
     * was dropped with the sound around it must not get lost, or the phrase before it would never end.
     */
    private class Input(val pauses: Int, val samples: ShortArray?)

    private val reports = Reports(events)

    /** Half a second of sound. As much again may wait in the socket. When it is too much, the oldest is dropped. */
    private val inputs = Channel<Input>(capacity = 25, BufferOverflow.DROP_OLDEST)
    private val pauses = AtomicInteger()
    private var zeros = 0L

    private val listening = CoroutineScope(Dispatchers.Default).launch { stayConnected() }

    override fun hear(samples: ShortArray) {
        for (frame in samples.frames()) {
            zeros = if (frame.all { it == 0.toShort() }) zeros + frame.size else 0
            // A paused app plays exact zeros, sometimes for hours. The server does not need to hear them.
            if (zeros <= SAMPLE_RATE / 2) inputs.trySend(Input(pauses.get(), frame))
        }
    }

    override fun pause() {
        inputs.trySend(Input(pauses.incrementAndGet(), samples = null))
    }

    override fun close() {
        reports.close()
        listening.cancel()
    }

    private suspend fun stayConnected() {
        reports.stateChanged(SpeechState.CONNECTING)
        var losses = 0
        while (true) {
            val start = TimeSource.Monotonic.markNow()
            val state = engine.connect(reports, PING, ::talk)
            reports.stateChanged(state)
            if (state == SpeechState.KEY_REFUSED || state == SpeechState.NOT_USABLE) return
            // A connection that has held for a while was a good one, so the waiting starts from the beginning.
            if (start.elapsedNow() > WAITS.last()) losses = 0
            delay(WAITS[minOf(losses++, WAITS.lastIndex)] * Random.nextDouble(0.8, 1.2))
        }
    }

    private suspend fun talk(connection: SpeechConnection) = coroutineScope {
        var passedOn = 0
        var sincePause = 0
        fun endPhrase() {
            sincePause = 0
            // The server is asked at once, before it gets the sound that follows. Only its answer is awaited on the side.
            launch(start = CoroutineStart.UNDISPATCHED) { connection.answersInTime { pause() } }
        }

        forgetWaiting()
        reports.stateChanged(SpeechState.LISTENING)
        for (input in inputs) {
            if (input.pauses > passedOn) {
                passedOn = input.pauses
                endPhrase()
            }
            val samples = input.samples ?: continue
            val isTaken = withTimeoutOrNull(STALLED) { connection.send(samples) } != null
            sincePause += samples.size
            // Servers collect sound until there is a pause, and nobody pauses where nobody speaks.
            if (sincePause > LONGEST_WITHOUT_PAUSE && connection.phrase.isEmpty()) endPhrase()
            if (!isTaken || connection.isBehind) {
                reports.stateChanged(SpeechState.BEHIND)
                if (!connection.answersInTime { finish() }) break
                forgetWaiting()
                reports.stateChanged(SpeechState.LISTENING)
            }
        }
    }

    /** Asks the server for something, and gives it up when no answer comes. Then only a new connection helps. */
    private suspend fun SpeechConnection.answersInTime(question: suspend SpeechConnection.() -> Unit): Boolean {
        val isAnswered = withTimeoutOrNull(PATIENCE) { question() } != null
        if (!isAnswered) giveUp()
        return isAnswered
    }

    /** Drops sound that has waited while the server could not listen. Subtitles for it would only come late. */
    private fun forgetWaiting() {
        while (inputs.tryReceive().isSuccess) continue
    }

    private companion object {
        val WAITS = listOf(1, 2, 4, 8, 15, 30).map { it.seconds }

        /** Notices a computer that was switched off. Missing words do not show it, because none come while nobody speaks. */
        val PING = 10.seconds
        val PATIENCE = 5.seconds

        /** When the network has not taken a piece of sound for this long, the pieces after it are being dropped. */
        val STALLED = 1.seconds

        /**
         * Two minutes. A pause costs nothing while nobody speaks, and without any NeMo-Speech.cpp refuses more sound after 512
         * megabytes, about four and a half hours.
         */
        const val LONGEST_WITHOUT_PAUSE = 2 * 60 * SAMPLE_RATE
    }
}

/** Passes reports on: a state only when it has changed, and nothing after the end. */
private class Reports(private val events: SpeechEvents) : SpeechEvents {
    private var state: SpeechState? = null
    private var isClosed = false

    @Synchronized
    override fun heard(phrase: String) {
        if (!isClosed) events.heard(phrase)
    }

    @Synchronized
    override fun finished(phrase: String) {
        if (!isClosed) events.finished(phrase)
    }

    @Synchronized
    override fun stateChanged(state: SpeechState) {
        if (isClosed || state == this.state) return
        this.state = state
        events.stateChanged(state)
    }

    /** Waits for a report that is just being made, so that none can come afterwards. */
    @Synchronized
    fun close() {
        isClosed = true
    }
}
