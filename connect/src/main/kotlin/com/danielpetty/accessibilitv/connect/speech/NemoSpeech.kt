package com.danielpetty.accessibilitv.connect.speech

import com.danielpetty.accessibilitv.connect.HomeNetwork
import com.danielpetty.accessibilitv.core.subtitle.SpeechEvents
import com.danielpetty.accessibilitv.core.subtitle.SpeechState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** NeMo-Speech.cpp 0.4.0. Its docs/api.md describes the messages. The language is a tag like "de-DE". */
class NemoSpeech(home: HomeNetwork, port: Int, token: String, private val language: String) :
    HomeSpeech(home, home.url(port, "/v1/audio/transcriptions/realtime"), token) {

    // Words arrive in pieces, so the last one may still grow from "fly" to "flying", and the server may send a whole line
    // again when it has changed its mind.
    override val revises = true

    override fun newConnection(events: SpeechEvents): SpeechConnection = NemoConnection(events, language)
}

private class NemoConnection(events: SpeechEvents, private val language: String) : SpeechConnection(events) {
    /** A request to finish the line, made after so many samples. The server counts the sound anew from there. */
    private class Commit(val after: Long) {
        val answered = CompletableDeferred<Unit>()
    }

    private val commits = ArrayDeque<Commit>()
    private var lastCommit = 0L
    private var countsFrom = 0L

    override fun received(message: JsonObject) {
        when (message.text("type")) {
            "session.created" -> send(settings())
            "session.updated" -> ready()
            "conversation.item.input_audio_transcription.delta" -> {
                val delta = message.text("delta")
                if (delta.isNotEmpty()) heard(phrase.continuedWith(delta))
                message.number("audio_processed")?.let { late(secondsSince(countsFrom) - it) }
            }
            "conversation.item.input_audio_transcription.completed" -> finished(message.text("transcript"))
            "input_audio_buffer.committed" -> commits.removeFirstOrNull()?.let { commit ->
                countsFrom = commit.after
                late(secondsSince(countsFrom))
                commit.answered.complete(Unit)
            }
            // The connection stays open after an error, but the server may have lost its place in the sound.
            "error" -> when ((message["error"] as? JsonObject)?.text("code")) {
                "streaming_unsupported", "invalid_argument" -> end(SpeechState.NOT_USABLE)
                else -> end(SpeechState.NOT_REACHABLE)
            }
        }
    }

    override suspend fun pause() = finish()

    override suspend fun finish() {
        commit()
        commits.lastOrNull()?.answered?.await()
    }

    /** A session that ends without a commit can slow the server down for the next one. */
    override fun goodbye() = commit()

    private fun commit() {
        if (sent == lastCommit) return
        send("""{"type":"input_audio_buffer.commit"}""")
        lastCommit = sent
        commits += Commit(sent)
    }

    private fun settings(): String = buildJsonObject {
        put("type", "session.update")
        putJsonObject("session") {
            put("sample_rate", SAMPLE_RATE)
            put("language", language)
        }
    }.toString()
}

/**
 * Adds the next piece of a line. The server does not say when it sends the whole line again instead. It shows only in the
 * piece starting with the first word of the line, where a piece that continues the line starts with a space or in the
 * middle of a word. Case counts, because the end of a word can look like a short first word: "sushi" ends like the "I" that
 * a line starts with.
 */
private fun String.continuedWith(delta: String): String = if (' ' in commonPrefixWith(delta)) delta else this + delta
