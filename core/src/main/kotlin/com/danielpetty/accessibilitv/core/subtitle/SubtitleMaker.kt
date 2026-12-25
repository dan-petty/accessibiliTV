package com.danielpetty.accessibilitv.core.subtitle

import com.danielpetty.accessibilitv.core.settings.CaptionPace
import com.danielpetty.accessibilitv.core.settings.Subtitles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** How many characters go on a line: fewer when the text is large, and half as many where they are twice as wide. */
fun Subtitles.charsPerLine(): Int {
    val width = if ((translateTo ?: speechLanguage).substringBefore('-').lowercase() in WIDE_WRITING) 2 else 1
    return minOf(CaptionRules().maxChars, (WIDEST_LINE / textScale).toInt()) / width
}

/** What fits on nine tenths of a wide screen in the standard size, with some room for wide letters. */
private const val WIDEST_LINE = 56
private val WIDE_WRITING = setOf("zh", "yue", "ja", "ko")

/** Makes the lines on the screen out of sound. Safe to use from any thread. */
class SubtitleMaker(
    engine: SpeechEngine,
    private val style: Subtitles,
    /** Repairs or translates phrases. Null when nobody can. */
    private val care: PhraseCare?,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long,
    private val onState: (SpeechState) -> Unit = {},
) : AutoCloseable {
    /** Words that are on the screen already are never changed, so only whole phrases can wait to be repaired. */
    private val calm = style.pace == CaptionPace.CALM || care?.translates == true
    private val composer = CaptionComposer(
        pace = if (calm) CaptionPace.CALM else CaptionPace.LIVE,
        rules = CaptionRules(maxChars = style.charsPerLine(), waitForRepairMs = care?.deadlineMs ?: 0),
        engineRevises = engine.revises,
        expectRepairs = care != null,
    )
    private val pauses = PauseFinder()
    private var phrase = ""
    private var lastFrameMs: Long? = null

    /** Until then, the engine may still be busy with a phrase that began before the TV slept. */
    private var oldUntilMs = 0L
    private val ears = Ears()
    private val session = engine.open(WholePhrases(if (calm) SentenceCutter(ears) else ears))

    /** Notices when the engine has finished a phrase, however many pieces a [SentenceCutter] makes of it. */
    private inner class WholePhrases(private val next: SpeechEvents) : SpeechEvents by next {
        override fun finished(phrase: String) {
            next.finished(phrase)
            synchronized(composer) {
                this@SubtitleMaker.phrase = ""
                oldUntilMs = 0
            }
        }
    }

    private inner class Ears : SpeechEvents {
        override fun heard(phrase: String) = synchronized(composer) {
            if (phrase != this@SubtitleMaker.phrase) pauses.words(nowMs())
            this@SubtitleMaker.phrase = phrase
            if (nowMs() >= oldUntilMs) composer.heard(phrase, nowMs())
        }

        override fun finished(phrase: String) {
            val id = synchronized(composer) {
                this@SubtitleMaker.phrase = ""
                pauses.phraseEnded()
                if (nowMs() < oldUntilMs) return
                composer.finished(phrase, nowMs())
            }
            if (calm && care != null && phrase.isNotBlank()) scope.launch {
                val better = care.improve(phrase) ?: phrase
                synchronized(composer) { composer.repaired(id, better) }
            }
        }

        override fun stateChanged(state: SpeechState) = onState(state)
    }

    /** Takes the next piece of sound: 16 000 samples a second, one channel. */
    fun hear(samples: ShortArray) {
        session.hear(samples)
        if (synchronized(composer) { pauses.sound(samples, nowMs()) }) session.pause()
    }

    /** No sound follows for a while, so what was said up to now is complete. */
    fun pause() = session.pause()

    /** Shows for a moment what a sound was, if the person wants to know. That can wait for a pause in what is said for [canWaitMs]. */
    fun describe(sound: String, canWaitMs: Long = 0) {
        if (style.describeSounds) synchronized(composer) { composer.sound(sound, nowMs(), showBy = nowMs() + canWaitMs) }
    }

    /** What belongs on the screen now. Whoever draws it asks several times a second. */
    fun frame(): CaptionFrame = synchronized(composer) {
        val now = nowMs()
        // Nobody has asked for a while, so the TV has slept, and what is left in here was said before that.
        if (now - (lastFrameMs ?: now) > SLEPT_MS) {
            composer.clear()
            if (phrase.isNotEmpty()) oldUntilMs = now + END_COMES_MS
        }
        lastFrameMs = now
        composer.frame(now)
    }

    override fun close() = session.close()

    private companion object {
        const val SLEPT_MS = 5_000L

        /** A computer that does not answer is given up earlier than that. */
        const val END_COMES_MS = 8_000L
    }
}
