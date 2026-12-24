package com.danielpetty.accessibilitv.core.subtitle

import java.util.concurrent.LinkedBlockingDeque

/** A recogniser that runs on the TV itself. It is made, used and closed on one thread. */
interface Recogniser : AutoCloseable {
    /** Works through this sound, which can take as long as the sound lasts. True when a phrase is complete. */
    fun accept(samples: ShortArray): Boolean

    /** The phrase so far, or after a complete one that phrase. */
    fun words(): String

    /** Finishes the phrase in progress and returns it. */
    fun finish(): String
}

/**
 * Runs a [Recogniser] beside live sound. A slow TV cannot keep up with everything, so waiting sound is dropped when it
 * becomes too much, and a TV that falls behind again and again gives up.
 */
class LocalSpeech(
    private val nowMs: () -> Long,
    /** Loads the recogniser, which can take a while. Throws when that is not possible. Called on the thread that uses it. */
    private val load: () -> Recogniser,
) : SpeechEngine {
    override val revises = true

    override fun open(events: SpeechEvents): SpeechSession = Session(events)

    private inner class Session(private val events: SpeechEvents) : SpeechSession {
        private val waiting = LinkedBlockingDeque<ShortArray>()
        private val lock = Any()
        private var isClosed = false

        /** False while the recogniser loads and after it has given up. Sound from then would only pile up. */
        @Volatile
        private var isListening = false

        /** Length of the silence up to now, in samples. */
        private var silence = 0

        // These belong to the thread.
        private var phrase = ""
        private val timesBehind = ArrayDeque<Long>()

        private val thread = Thread(::listen, "speech").apply {
            isDaemon = true
            start()
        }

        override fun hear(samples: ShortArray) {
            // Silence is as much work as speech.
            silence = if (PauseFinder.rms(samples) < PauseFinder.SILENT) silence + samples.size else 0
            if (isListening && silence <= LONG_SILENCE) waiting += samples
        }

        override fun pause() {
            if (isListening) waiting += PAUSE
        }

        override fun close() {
            synchronized(lock) { isClosed = true }
            thread.interrupt()
        }

        /** Nothing is reported after [close], not even something that was understood just before. */
        private fun report(what: SpeechEvents.() -> Unit) = synchronized(lock) { if (!isClosed) events.what() }

        private fun listen() {
            report { stateChanged(SpeechState.CONNECTING) }
            try {
                load().use {
                    isListening = true
                    report { stateChanged(SpeechState.LISTENING) }
                    while (!synchronized(lock) { isClosed } && step(it)) continue
                }
            } catch (e: InterruptedException) {
                // Closed.
            } catch (e: Exception) {
                // Without a model, or with a broken one, there is nothing to be done here. The state says so.
            } catch (e: LinkageError) {
                // There is no version of the recogniser for this processor.
            }
            isListening = false
            waiting.clear()
            report { stateChanged(SpeechState.NOT_USABLE) }
        }

        /** Works through a little of the sound. False when this TV is too slow. */
        private fun step(recogniser: Recogniser): Boolean {
            val first = waiting.take()
            if (first === PAUSE) {
                end(recogniser.finish())
                return true
            }
            if (waiting.sumOf { it.size } > MOST_WAITING) {
                while (waiting.sumOf { it.size } > KEPT_WAITING) waiting.poll()
                end(recogniser.finish())
                val now = nowMs()
                timesBehind += now
                while (now - timesBehind.first() > MINUTE_MS) timesBehind.removeFirst()
                if (timesBehind.size >= OFTEN) return false
                report { stateChanged(SpeechState.BEHIND) }
                report { stateChanged(SpeechState.LISTENING) }
                return true
            }
            val pieces = mutableListOf(first)
            while (pieces.sumOf { it.size } < AT_ONCE) pieces += waiting.peek()?.takeIf { it !== PAUSE }?.also { waiting.poll() } ?: break
            val isComplete = recogniser.accept(pieces.reduce(ShortArray::plus))
            val words = recogniser.words()
            if (isComplete) {
                end(words)
            } else if (words != phrase && words.isNotBlank()) {
                phrase = words
                report { heard(words) }
            }
            return true
        }

        private fun end(words: String) {
            phrase = ""
            if (words.isNotBlank()) report { finished(words) }
        }
    }

    private companion object {
        val PAUSE = ShortArray(0)
        const val RATE = 16_000

        /** Enough at a time to be worth the effort, and little enough to show words soon. */
        const val AT_ONCE = RATE / 5
        const val MOST_WAITING = 2 * RATE
        const val KEPT_WAITING = RATE / 2
        const val LONG_SILENCE = 3 * RATE
        const val MINUTE_MS = 60_000L
        const val OFTEN = 4
    }
}
