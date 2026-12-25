package com.danielpetty.accessibilitv.core.subtitle

import com.danielpetty.accessibilitv.core.settings.CaptionPace
import kotlinx.serialization.Serializable

/** One line on the screen. [tentative] words may still change and are drawn fainter. */
@Serializable
data class CaptionLine(val text: String, val tentative: String = "", val isSound: Boolean = false)

@Serializable
data class CaptionFrame(val lines: List<CaptionLine>) {
    val isEmpty: Boolean get() = lines.isEmpty()

    companion object {
        val EMPTY = CaptionFrame(emptyList())
    }
}

/**
 * Limits for subtitles that are comfortable to read. The defaults sit inside the ranges that the BBC, Netflix and DCMP
 * guidelines share.
 */
data class CaptionRules(
    val maxChars: Int = 37,
    val maxLines: Int = 2,
    /** The screen is cleared this long after the last change. */
    val lingerMs: Long = 4_000,
    /** Reading speed that the time on screen is planned for, in characters a second. */
    val charsPerSecond: Double = 15.0,
    val shortestMs: Long = 833,
    val longestMs: Long = 7_000,
    /** How long a finished phrase waits for its repaired version before it is shown as it was heard. */
    val waitForRepairMs: Long = 1_500,
    /** A pause this long starts a new line. */
    val newLinePauseMs: Long = 1_500,
)

/**
 * Turns what a recogniser hears into lines on a screen.
 *
 * With [CaptionPace.LIVE] words appear as they are spoken and roll upwards. A word that has been shown firmly is never
 * changed or moved again, because readers find changing text harder than text with a mistake in it. With
 * [CaptionPace.CALM] whole phrases appear at once, with time in between to repair them.
 *
 * The caller supplies the time in milliseconds and asks for a [frame] whenever it wants to draw.
 */
class CaptionComposer(
    private val pace: CaptionPace,
    private val rules: CaptionRules = CaptionRules(),
    /** True for engines that may change words they already reported. Those words wait until two reports agree. */
    private val engineRevises: Boolean = true,
    /** True when finished phrases should wait for [repaired]. Only matters for [CaptionPace.CALM]. */
    private val expectRepairs: Boolean = false,
) {
    private class Phrase(val id: Long, var text: String, val showBy: Long, var ready: Boolean)
    private class Block(val lines: List<String>, val planned: Long)
    private class Sound(val text: String, val showBy: Long, var shownSince: Long? = null)

    private val breaker = PhraseBreaker(rules.maxChars, rules.maxLines)

    // What has been heard of the phrase that is being spoken.
    private var lastHeard: List<String> = emptyList()
    private val firm = mutableListOf<String>()
    private var phraseId = 0L

    // LIVE: lines whose words and breaks no longer change, and the words that still may.
    private val lines = ArrayDeque<StringBuilder>()
    private var tentative: List<String> = emptyList()
    private var lastChange = NEVER

    // CALM: phrases waiting for their repair, and blocks waiting for the screen.
    private val waiting = ArrayDeque<Phrase>()
    private val blocks = ArrayDeque<Block>()
    private var onScreen: Block? = null
    private var since = 0L

    private var sound: Sound? = null

    /** The phrase so far. Each call replaces the one before. */
    fun heard(text: String, nowMs: Long) {
        val words = wordsOf(text)
        if (words.isEmpty()) return
        val agreed = if (engineRevises) sharedStart(words, lastHeard) else words.size
        lastHeard = words
        val already = endOfShown(firm, words)
        val fresh = if (agreed > already) words.subList(already, agreed) else emptyList()
        advance(fresh, words.drop(maxOf(agreed, already)), nowMs)
    }

    /** The phrase is finished. Returns its number, for [repaired]. */
    fun finished(text: String, nowMs: Long): Long {
        val words = wordsOf(text)
        val id = phraseId++
        advance(words.drop(endOfShown(firm, words)), emptyList(), nowMs)
        if (pace == CaptionPace.CALM && words.isNotEmpty()) {
            waiting += Phrase(id, words.joinToString(" "), nowMs + if (expectRepairs) rules.waitForRepairMs else 0, ready = !expectRepairs)
        }
        firm.clear()
        lastHeard = emptyList()
        return id
    }

    /**
     * A better version of a finished phrase has arrived. Calm subtitles use it if the phrase is not on screen yet. Live
     * subtitles leave what was shown alone, so there it only serves the transcript.
     */
    fun repaired(id: Long, text: String) {
        waiting.firstOrNull { it.id == id }?.let {
            it.text = wordsOf(text).joinToString(" ").ifEmpty { it.text }
            it.ready = true
        }
    }

    /** Describes a sound for a moment, for example "explosion, softened". If speech needs all lines, it waits for a pause until [showBy]. */
    fun sound(description: String, nowMs: Long, showBy: Long = nowMs) {
        val text = description.trim().lowercase().take(rules.maxChars - 2)
        if (text.isEmpty() || nowMs < (sound?.shownSince ?: NEVER) + SOUND_MS) return
        sound = Sound("[$text]", showBy)
    }

    fun clear() {
        firm.clear(); lines.clear(); waiting.clear(); blocks.clear()
        lastHeard = emptyList(); tentative = emptyList()
        onScreen = null; sound = null; lastChange = NEVER
    }

    fun frame(nowMs: Long): CaptionFrame {
        val speech = if (pace == CaptionPace.LIVE) liveLines(nowMs) else calmLines(nowMs)
        val sound = sound ?: return CaptionFrame(speech)
        // Speech comes first. A description takes a line that speech leaves free, or the older one once there was time to read it.
        if (speech.size == rules.maxLines && !isRead(nowMs)) {
            // Whoever had time to read it would take it for another sound when it comes back.
            if (nowMs - (sound.shownSince ?: nowMs) >= READABLE_MS) this.sound = null
            sound.shownSince = null
        } else if (sound.shownSince == null && nowMs <= sound.showBy) {
            sound.shownSince = nowMs
        }
        val endsAt = sound.shownSince?.plus(SOUND_MS)
        if (endsAt != null && nowMs < endsAt) return CaptionFrame(speech.takeLast(rules.maxLines - 1) + CaptionLine(sound.text, isSound = true))
        if (endsAt != null || nowMs > sound.showBy) this.sound = null
        return CaptionFrame(speech)
    }

    /** Whether there was time to read what is on the screen, and nothing else waits for its place. */
    private fun isRead(nowMs: Long) = if (pace == CaptionPace.LIVE) nowMs - lastChange >= rules.newLinePauseMs else nowMs - since >= (onScreen?.planned ?: 0)

    private fun advance(fresh: List<String>, uncertain: List<String>, nowMs: Long) {
        if (pace == CaptionPace.LIVE) {
            val pause = nowMs - lastChange
            if (pause > rules.lingerMs) lines.clear()
            val startsPhrase = firm.isEmpty() && tentative.isEmpty()
            if (startsPhrase && pause > rules.newLinePauseMs && (fresh.isNotEmpty() || uncertain.isNotEmpty())) lines += StringBuilder()
            if (fresh.isNotEmpty() || uncertain != tentative) lastChange = nowMs
            fresh.forEach { place(it, lines) }
            while (lines.size > rules.maxLines + 1) lines.removeFirst()
            tentative = uncertain
        }
        firm += fresh
    }

    /** Adds a word to the last line, or starts a new line when it does not fit. Earlier breaks stay where they are. */
    private fun place(word: String, target: ArrayDeque<StringBuilder>) {
        for (piece in if (word.length <= rules.maxChars) listOf(word) else word.chunked(rules.maxChars)) {
            val last = target.lastOrNull()
            when {
                last == null -> target += StringBuilder(piece)
                last.isEmpty() -> last.append(piece)
                last.length + 1 + piece.length <= rules.maxChars -> last.append(' ').append(piece)
                else -> target += StringBuilder(piece)
            }
        }
    }

    private fun liveLines(nowMs: Long): List<CaptionLine> {
        if (lastChange == NEVER || nowMs - lastChange > rules.lingerMs) return emptyList()
        val laidOut = ArrayDeque(lines.map { StringBuilder(it) })
        val firmLines = laidOut.size
        val firmLength = laidOut.lastOrNull()?.length ?: 0
        tentative.forEach { place(it, laidOut) }
        return laidOut.mapIndexed { i, line ->
            when {
                i < firmLines - 1 -> CaptionLine(line.toString())
                i == firmLines - 1 -> CaptionLine(line.substring(0, firmLength), line.substring(firmLength).trimStart())
                else -> CaptionLine("", line.toString())
            }
        }.filter { it.text.isNotEmpty() || it.tentative.isNotEmpty() }.takeLast(rules.maxLines)
    }

    private fun calmLines(nowMs: Long): List<CaptionLine> {
        while (waiting.isNotEmpty() && (waiting.first().ready || nowMs >= waiting.first().showBy)) {
            breaker.blocks(waiting.removeFirst().text).forEach { blocks += Block(it, readingTime(it)) }
        }
        // When speech runs ahead of reading, blocks give way sooner, but never before they could be read at all.
        val hurried = blocks.sumOf { it.planned } > rules.lingerMs
        while (true) {
            val current = onScreen
            val shownFor = nowMs - since
            if (current != null && shownFor < (if (hurried) maxOf(rules.shortestMs, current.planned / 2) else current.planned)) break
            val next = blocks.removeFirstOrNull()
            if (next == null) {
                if (current != null && shownFor >= maxOf(current.planned, rules.lingerMs)) onScreen = null
                break
            }
            onScreen = next
            since = nowMs
        }
        return onScreen?.lines.orEmpty().map { CaptionLine(it) }
    }

    private fun readingTime(lines: List<String>): Long =
        (lines.sumOf { it.length } / rules.charsPerSecond * 1000).toLong().coerceIn(rules.shortestMs, rules.longestMs)

    private companion object {
        const val NEVER = Long.MIN_VALUE / 2
        const val SOUND_MS = 2_500L
        const val READABLE_MS = 1_000L
    }
}
