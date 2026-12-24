package com.danielpetty.accessibilitv.core.subtitle

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Listens with [first], a computer in the home, and with [spare], the TV itself, for as long as the first is out of reach.
 * The first keeps looking for its way back by itself.
 */
class BackupSpeech(
    private val first: SpeechEngine,
    private val spare: SpeechEngine,
    private val scope: CoroutineScope,
    /**
     * Called when the spare takes over or steps back, and when the first says something else about itself in between. It must
     * not wait for anything.
     */
    private val onChange: (spareListens: Boolean, first: SpeechState) -> Unit = { _, _ -> },
) : SpeechEngine {
    override val revises = first.revises || spare.revises

    override fun open(events: SpeechEvents): SpeechSession = Session(events)

    private inner class Session(private val events: SpeechEvents) : SpeechSession {
        private val lock = Any()
        private var isClosed = false
        private var firstState = SpeechState.CONNECTING
        private val firstListens get() = firstState == SpeechState.LISTENING || firstState == SpeechState.BEHIND
        private var spareSession: SpeechSession? = null
        private var isSpareNeeded = false
        private var takingOver: Job? = null

        /** The phrase in progress, which has to end when somebody else goes on. */
        private var phrase = ""
        private val firstSession = first.open(Ears(isSpare = false))

        init {
            synchronized(lock) { if (!firstListens) takeOverSoon() }
        }

        private inner class Ears(private val isSpare: Boolean) : SpeechEvents {
            override fun heard(phrase: String) = pass {
                this@Session.phrase = phrase
                events.heard(phrase)
            }

            override fun finished(phrase: String) = pass {
                this@Session.phrase = ""
                events.finished(phrase)
            }

            override fun stateChanged(state: SpeechState) {
                if (!isSpare) firstChanged(state)
                pass { events.stateChanged(state) }
            }

            private fun pass(report: () -> Unit) = synchronized(lock) { if (!isClosed && isSpare == isSpareNeeded) report() }
        }

        private fun firstChanged(state: SpeechState) {
            val dismissed = synchronized(lock) {
                if (isClosed) return
                firstState = state
                if (firstListens) return@synchronized stepBack()
                when {
                    isSpareNeeded -> onChange(true, state)
                    state == SpeechState.KEY_REFUSED || state == SpeechState.NOT_USABLE -> takeOver()
                    else -> takeOverSoon()
                }
                null
            }
            dismissed?.close()
        }

        private fun takeOverSoon() {
            if (takingOver?.isActive == true) return
            takingOver = scope.launch {
                delay(PATIENCE_MS)
                synchronized(lock) { if (!firstListens) takeOver() }
            }
        }

        private fun takeOver() {
            if (isClosed || isSpareNeeded) return
            endPhrase()
            isSpareNeeded = true
            spareSession = spare.open(Ears(isSpare = true))
            onChange(true, firstState)
        }

        /** Returns the session to close. That has to happen outside of the lock, because it may wait for a report. */
        private fun stepBack(): SpeechSession? {
            takingOver?.cancel()
            takingOver = null
            if (!isSpareNeeded) return null
            endPhrase()
            isSpareNeeded = false
            onChange(false, firstState)
            return spareSession.also { spareSession = null }
        }

        private fun endPhrase() {
            if (phrase.isNotEmpty()) events.finished(phrase)
            phrase = ""
        }

        override fun hear(samples: ShortArray) {
            firstSession.hear(samples)
            synchronized(lock) { spareSession }?.hear(samples)
        }

        override fun pause() = (synchronized(lock) { spareSession } ?: firstSession).pause()

        override fun close() {
            val spare = synchronized(lock) {
                isClosed = true
                takingOver?.cancel()
                spareSession
            }
            firstSession.close()
            spare?.close()
        }
    }

    private companion object {
        /** A short hiccup of the network is not worth loading a model of 300 megabytes. */
        const val PATIENCE_MS = 6_000L
    }
}
