package com.danielpetty.accessibilitv.connect.speech

import com.danielpetty.accessibilitv.connect.HomeNetwork
import com.danielpetty.accessibilitv.core.subtitle.SpeechEvents
import com.danielpetty.accessibilitv.core.subtitle.SpeechState
import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okio.ByteString

/**
 * WhisperLiveKit 0.2.29, started with --pcm-input. The language is a tag like "de-DE".
 *
 * Its whisperlivekit/diff_protocol.py describes the messages. They come as differences, because otherwise each of them,
 * several a second, would repeat everything said so far.
 */
class WhisperLiveSpeech(home: HomeNetwork, port: Int, token: String, language: String) :
    HomeSpeech(home, home.url(port, "/asr?mode=diff&language=${whisperName(language)}"), token) {

    // The last words are a guess until a second look at the sound confirms them.
    override val revises = true

    override fun newConnection(events: SpeechEvents): SpeechConnection = WhisperLiveConnection(events)
}

private class WhisperLiveConnection(events: SpeechEvents) : SpeechConnection(events) {
    // What the server has sent: lines that only grow, and a guess at the words after them.
    private var lines = emptyList<String>()
    private var confirmed = ""
    private var guess = ""

    /** What was confirmed since the last pause. */
    private var fresh = ""

    /** The guess that a finished phrase ended with. The server still confirms these words when somebody speaks again. */
    private var alreadyFinished = ""

    /** Samples that had been sent when the last words came. */
    private var lastWords = 0L

    override fun received(message: JsonObject) {
        when (message.text("type")) {
            // Without --pcm-input the server waits for compressed sound.
            "config" -> if (message.text("useAudioWorklet") == "true") ready() else end(SpeechState.NOT_USABLE)
            "snapshot" -> update(message.lines("lines"), message)
            "diff" -> {
                val new = message.lines("new_lines")
                val unchanged = maxOf(message.count("n_lines") - new.size, 0)
                update(lines.drop(message.count("lines_pruned")).take(unchanged) + new, message)
            }
        }
    }

    private fun update(lines: List<String>, message: JsonObject) {
        this.lines = lines
        val text = lines.joinToString("")
        val guess = message.text("buffer_transcription")
        if (text == confirmed && guess == this.guess) return
        fresh += text.gainedSince(confirmed)
        confirmed = text
        this.guess = guess
        // Without a guess there is nothing left to confirm. After a long silence the server also drops one that it was not sure of.
        if (guess.isBlank()) {
            fresh = fresh.without(alreadyFinished)
            alreadyFinished = ""
        }
        // This repeats a phrase in which only a guess was confirmed. Two equal reports settle its words on the screen.
        heard(phraseSoFar())
        // The backlog also grows while nobody speaks, and after long silences the server counts it too high even when words
        // have just come. If it really is late, it also needs more than a second from one change to the next.
        val isSlow = secondsSince(lastWords) > 1
        lastWords = sent
        message.number("remaining_time_transcription_processing")?.let { late(if (isSlow) it else 0.0) }
    }

    /** The server has no way to be told about a pause, so the phrase ends with what it has understood by now. */
    override suspend fun pause() {
        finished(phraseSoFar())
        alreadyFinished = guess
        fresh = ""
    }

    /** An empty piece of sound marks the end. The server works through the rest and then closes the connection. */
    override suspend fun finish() {
        send(ByteString.EMPTY)
        awaitCancellation()
    }

    private fun phraseSoFar(): String {
        // The guess sometimes comes without the space before it. Confirmed words show whether the script has spaces at all.
        val space = if (' ' in confirmed && !guess.startsWith(' ')) " " else ""
        return (fresh + space + guess).without(alreadyFinished).trim()
    }
}

/** What was added at the end since [earlier]. The server forgets words after five minutes, so the start may be missing. */
private fun String.gainedSince(earlier: String): String {
    val forgotten = (0..earlier.length).first { startsWith(earlier.substring(it)) }
    return drop(earlier.length - forgotten)
}

/** Leaves out the words in [said] at the start. Case and punctuation do not count, but if a word has changed, all are kept. */
private fun String.without(said: String): String {
    if (said.isBlank()) return this
    var end = 0
    for (letter in said.filter { it.isLetterOrDigit() }) {
        while (end < length && !this[end].isLetterOrDigit()) end++
        if (end == length) return ""
        if (!this[end++].equals(letter, ignoreCase = true)) return this
    }
    val rest = drop(end)
    if (' ' !in this) return rest.trimStart { !it.isLetterOrDigit() }
    // "There" was not said after all when it turns out to be "therefore".
    val restOfWord = rest.takeWhile { !it.isWhitespace() }
    return if (restOfWord.any { it.isLetterOrDigit() }) this else rest.removePrefix(restOfWord)
}

private fun JsonObject.lines(name: String): List<String> =
    (this[name] as? JsonArray).orEmpty().map { (it as? JsonObject)?.text("text").orEmpty() }

private fun JsonObject.count(name: String): Int = number(name)?.toInt()?.coerceAtLeast(0) ?: 0

/** Whisper knows languages in small letters and without their region, and three of them by an older or wider name. */
private fun whisperName(language: String): String = when (val name = language.substringBefore('-').lowercase()) {
    "nb" -> "no"
    "fil" -> "tl"
    "jv" -> "jw"
    else -> name
}
