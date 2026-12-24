package com.danielpetty.accessibilitv.core.subtitle

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class BackupSpeechTest {
    private class FakeEngine(private val stateAtOnce: SpeechState? = null) : SpeechEngine {
        override val revises = true
        var ears: SpeechEvents? = null
        var isOpen = false
        var heard = 0
        var pauses = 0

        override fun open(events: SpeechEvents): SpeechSession {
            ears = events
            isOpen = true
            stateAtOnce?.let(events::stateChanged)
            return object : SpeechSession {
                override fun hear(samples: ShortArray) {
                    heard++
                }

                override fun pause() {
                    pauses++
                }

                override fun close() {
                    isOpen = false
                }
            }
        }
    }

    private val notes = mutableListOf<String>()
    private val events = object : SpeechEvents {
        override fun heard(phrase: String) {
            notes += phrase
        }

        override fun finished(phrase: String) {
            notes += "$phrase."
        }

        override fun stateChanged(state: SpeechState) = Unit
    }
    private val server = FakeEngine()
    private val spare = FakeEngine()
    private val changes = mutableListOf<Pair<Boolean, SpeechState>>()

    private fun TestScope.engine(first: SpeechEngine = server) = BackupSpeech(first, spare, backgroundScope) { listens, state -> changes += listens to state }
    private fun TestScope.wait(ms: Long) {
        advanceTimeBy(ms)
        testScheduler.runCurrent()
    }

    @Test
    fun `the TV does not load anything while the server listens`() = runTest {
        val session = engine().open(events)
        wait(1_000)
        server.ears!!.stateChanged(SpeechState.LISTENING)
        wait(60_000)
        session.hear(ShortArray(320))
        session.pause()
        assertNull(spare.ears)
        assertEquals(1 to 1, server.heard to server.pauses)
    }

    @Test
    fun `a server that answers at once keeps the TV out of it`() = runTest {
        engine(FakeEngine(stateAtOnce = SpeechState.LISTENING)).open(events)
        wait(60_000)
        assertNull(spare.ears)
    }

    @Test
    fun `the TV takes over after a while and steps back when the server returns`() = runTest {
        val session = engine().open(events)
        val first = server.ears!!
        first.stateChanged(SpeechState.LISTENING)
        first.heard("I never said")
        first.stateChanged(SpeechState.NOT_REACHABLE)
        wait(5_000)
        assertNull(spare.ears, "a short gap is no reason to load a model")
        first.stateChanged(SpeechState.NOT_REACHABLE)
        wait(1_500)
        assertTrue(spare.isOpen)
        assertEquals(listOf("I never said", "I never said."), notes, "the open phrase ends, because nobody will go on with it")

        session.hear(ShortArray(320))
        session.pause()
        assertEquals(1 to 1, spare.heard to spare.pauses)
        spare.ears!!.heard("she stole")
        first.stateChanged(SpeechState.LISTENING)
        assertFalse(spare.isOpen)
        spare.ears!!.heard("she stole my money")
        first.heard("my money")
        assertEquals(listOf("she stole", "she stole.", "my money"), notes.drop(2))
        assertEquals(listOf(true to SpeechState.NOT_REACHABLE, false to SpeechState.LISTENING), changes)
    }

    @Test
    fun `nobody waits for a server that refuses`() = runTest {
        engine().open(events)
        server.ears!!.stateChanged(SpeechState.KEY_REFUSED)
        assertTrue(spare.isOpen)
        assertEquals(listOf(true to SpeechState.KEY_REFUSED), changes)
    }

    @Test
    fun `a server that comes back and refuses says so`() = runTest {
        engine().open(events)
        wait(10_000)
        server.ears!!.stateChanged(SpeechState.KEY_REFUSED)
        assertTrue(spare.isOpen)
        assertEquals(listOf(true to SpeechState.CONNECTING, true to SpeechState.KEY_REFUSED), changes)
    }

    @Test
    fun `closing ends both`() = runTest {
        val session = engine().open(events)
        wait(10_000)
        assertTrue(server.isOpen && spare.isOpen)
        session.close()
        assertFalse(server.isOpen || spare.isOpen)
        spare.ears!!.heard("too late")
        assertEquals(emptyList(), notes)

        val brief = engine().open(events)
        brief.close()
        spare.ears = null
        wait(10_000)
        assertNull(spare.ears, "nothing opens after the end")
    }
}
