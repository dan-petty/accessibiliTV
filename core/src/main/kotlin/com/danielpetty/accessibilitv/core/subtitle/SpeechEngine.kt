package com.danielpetty.accessibilitv.core.subtitle

/** Turns sound into words, on the TV itself or on a computer in the home. */
interface SpeechEngine {
    /** True when words that were already reported may still change. */
    val revises: Boolean

    /** Starts listening. The engine reports what it hears to [events] until the session is closed. */
    fun open(events: SpeechEvents): SpeechSession
}

interface SpeechSession : AutoCloseable {
    /**
     * Takes the next piece of sound: 16 000 samples a second, one channel, usually 320 samples at a time.
     * It returns at once. An engine that cannot keep up drops sound and reports [SpeechState.BEHIND].
     */
    fun hear(samples: ShortArray)

    /** Nobody has spoken for a moment, so the phrase in progress can be finished. */
    fun pause()

    /** Stops listening. Nothing is reported afterwards. */
    override fun close()
}

/** Calls may come from any thread, but always one at a time and in order. */
interface SpeechEvents {
    /** The phrase so far. Each call replaces the one before. */
    fun heard(phrase: String)

    /** The phrase is complete. The next words belong to a new one. */
    fun finished(phrase: String)

    fun stateChanged(state: SpeechState)
}

enum class SpeechState {
    CONNECTING,
    LISTENING,

    /** The engine is slower than the sound. Subtitles pause until it has caught up. */
    BEHIND,

    /** No connection. The engine keeps trying by itself. */
    NOT_REACHABLE,

    /** The server did not accept the token. Trying again makes no sense. */
    KEY_REFUSED,

    /** The engine cannot work with these settings, for example because the model is missing. Trying again makes no sense. */
    NOT_USABLE,
}

/** Stands in when nobody understands the language. */
object NoSpeech : SpeechEngine {
    override val revises = false

    override fun open(events: SpeechEvents): SpeechSession {
        events.stateChanged(SpeechState.NOT_USABLE)
        return object : SpeechSession {
            override fun hear(samples: ShortArray) = Unit
            override fun pause() = Unit
            override fun close() = Unit
        }
    }
}
