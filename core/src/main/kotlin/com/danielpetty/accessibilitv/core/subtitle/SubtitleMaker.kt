package com.danielpetty.accessibilitv.core.subtitle

import com.danielpetty.accessibilitv.core.settings.CaptionPace
import com.danielpetty.accessibilitv.core.settings.Subtitles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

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
        rules = CaptionRules(waitForRepairMs = care?.deadlineMs ?: 0),
        engineRevises = engine.revises,
        expectRepairs = care != null,
    )
    private val pauses = PauseFinder()
    private var phrase = ""
    private val ears = Ears()
    private val session = engine.open(if (calm) SentenceCutter(ears) else ears)

    private inner class Ears : SpeechEvents {
        override fun heard(phrase: String) = synchronized(composer) {
            if (phrase != this@SubtitleMaker.phrase) pauses.words(nowMs())
            this@SubtitleMaker.phrase = phrase
            composer.heard(phrase, nowMs())
        }

        override fun finished(phrase: String) {
            val id = synchronized(composer) {
                this@SubtitleMaker.phrase = ""
                pauses.phraseEnded()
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

    /** Shows for a moment what a sound was, if the person wants to know. */
    fun describe(sound: String) {
        if (style.describeSounds) synchronized(composer) { composer.sound(sound, nowMs()) }
    }

    /** What belongs on the screen now. */
    fun frame(): CaptionFrame = synchronized(composer) { composer.frame(nowMs()) }

    override fun close() = session.close()
}
