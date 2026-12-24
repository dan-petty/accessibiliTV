package com.danielpetty.accessibilitv.connect.speech

import com.danielpetty.accessibilitv.core.subtitle.SpeechEvents
import com.danielpetty.accessibilitv.core.subtitle.SpeechState
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** What a server made of recorded speech. */
data class SpeechCheck(
    /** [SpeechState.LISTENING] when the server answered, otherwise what is wrong with it. */
    val state: SpeechState,
    /** The words that came back. */
    val words: String,
    /** 2.0 when the server took half as long as the sample lasts, 0.0 when it did not answer. */
    val timesLive: Double,
)

/**
 * Plays recorded speech to a server as fast as it takes it. About ten seconds of speech without long pauses work best, and
 * live subtitles should be off meanwhile, because the server would have to share its time.
 *
 * A server has to be clearly faster than live, or it never catches up after a busy moment. WhisperLiveKit works through
 * all waiting sound at once, so it looks faster here than it is with live sound.
 */
suspend fun checkSpeechServer(engine: HomeSpeech, sample: ShortArray): SpeechCheck {
    // The first sound takes a server much longer than the rest.
    val warmUp = engine.play(sample.copyOf(minOf(sample.size, 2 * SAMPLE_RATE)))
    return if (warmUp.state == SpeechState.LISTENING) engine.play(sample) else warmUp
}

private suspend fun HomeSpeech.play(sample: ShortArray): SpeechCheck {
    val phrases = mutableListOf<String>()
    val events = object : SpeechEvents {
        override fun heard(phrase: String) = Unit
        override fun finished(phrase: String) {
            phrases += phrase
        }
        override fun stateChanged(state: SpeechState) = Unit
    }
    var start: TimeMark? = null
    val length = (sample.size / SAMPLE_RATE.toDouble()).seconds
    val state = withTimeoutOrNull(length + 20.seconds) {
        connect(events) { connection ->
            start = TimeSource.Monotonic.markNow()
            sample.frames().forEach { connection.send(it) }
            connection.finish()
        }
    }
    val took = start?.elapsedNow() ?: return SpeechCheck(state ?: SpeechState.NOT_REACHABLE, "", 0.0)
    return when (state) {
        // Some servers close the connection when they are done. Without any state the server was still not done after all that time.
        null, SpeechState.LISTENING, SpeechState.CONNECTING -> SpeechCheck(SpeechState.LISTENING, phrases.joinToString(" "), length / took)
        else -> SpeechCheck(state, "", 0.0)
    }
}
