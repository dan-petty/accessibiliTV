package com.danielpetty.accessibilitv.core.subtitle

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LocalSpeechTest {
    /** Understands one word for each piece of sound, whose first sample is a hundred times its number. Phrases end after five words. */
    private class FakeRecogniser(private val eachTakesMs: Long = 0) : Recogniser {
        val isClosed = AtomicBoolean()
        val samples = AtomicInteger()
        private var words = mutableListOf<String>()
        private var said = ""

        override fun accept(samples: ShortArray): Boolean {
            Thread.sleep(eachTakesMs)
            this.samples.addAndGet(samples.size)
            words += samples.toList().chunked(PIECE).map { "w${it.first() / 100}" }
            said = words.joinToString(" ")
            return (words.size >= 5).also { if (it) words = mutableListOf() }
        }

        override fun words() = said
        override fun finish() = words.joinToString(" ").also { words = mutableListOf() }
        override fun close() = isClosed.set(true)
    }

    private class Notes : SpeechEvents {
        val all = ConcurrentLinkedQueue<String>()
        override fun heard(phrase: String) {
            all += phrase
        }

        override fun finished(phrase: String) {
            all += "$phrase."
        }

        override fun stateChanged(state: SpeechState) {
            all += state.name
        }

        fun waitFor(what: String) = waitUntil { what in this }

        fun waitUntil(isThere: Collection<String>.() -> Boolean) {
            val end = System.nanoTime() + 5_000_000_000
            while (!all.isThere() && System.nanoTime() < end) Thread.sleep(2)
            assertTrue(all.isThere(), "waited in vain, there was only $all")
        }
    }

    private fun piece(number: Int) = ShortArray(PIECE) { (number * 100).toShort() }
    private fun nowMs() = System.nanoTime() / 1_000_000

    @Test
    fun `words come one by one, and a pause finishes the phrase`() {
        val notes = Notes()
        val recogniser = FakeRecogniser()
        LocalSpeech(::nowMs) { recogniser }.open(notes).use { session ->
            notes.waitFor("LISTENING")
            session.hear(piece(1))
            notes.waitFor("w1")
            session.hear(piece(2))
            notes.waitFor("w1 w2")
            session.pause()
            notes.waitFor("w1 w2.")
        }
        val end = nowMs() + 5_000
        while (!recogniser.isClosed.get() && nowMs() < end) Thread.sleep(2)
        assertTrue(recogniser.isClosed.get(), "the thread closes what it has opened")
    }

    @Test
    fun `words that the recogniser withdraws again are over as well`() {
        val notes = Notes()
        val unsure = object : Recogniser {
            override fun accept(samples: ShortArray) = false
            override fun words() = "the"
            override fun finish() = ""
            override fun close() = Unit
        }
        LocalSpeech(::nowMs) { unsure }.open(notes).use { session ->
            notes.waitFor("LISTENING")
            session.hear(piece(1))
            notes.waitFor("the")
            session.pause()
            notes.waitFor(".")
            session.pause()
        }
        assertEquals(1, notes.all.count { it == "." }, "nothing is finished that has not begun")
    }

    @Test
    fun `sound from before it was ready is not made up for`() {
        val ready = CountDownLatch(1)
        val notes = Notes()
        LocalSpeech(::nowMs) { ready.await(5, TimeUnit.SECONDS); FakeRecogniser() }.open(notes).use { session ->
            repeat(50) { session.hear(piece(9)) }
            ready.countDown()
            notes.waitFor("LISTENING")
            session.hear(piece(1))
            notes.waitFor("w1")
        }
    }

    @Test
    fun `without a recogniser it says so`() {
        for (fault in listOf(IllegalStateException("no model"), UnsatisfiedLinkError("no library"))) {
            val notes = Notes()
            LocalSpeech(::nowMs) { throw fault }.open(notes).use { notes.waitFor("NOT_USABLE") }
        }
    }

    @Test
    fun `a TV that is a little slow skips sound, and one that is far too slow gives up`() {
        val notes = Notes()
        val slow = FakeRecogniser(eachTakesMs = 20)
        var clock = 0L
        LocalSpeech({ clock }) { slow }.open(notes).use { session ->
            notes.waitFor("LISTENING")
            repeat(15) { session.hear(piece(it)) }
            notes.waitFor("BEHIND")
            assertTrue("NOT_USABLE" !in notes.all)
            // Once a minute is no reason to give up.
            repeat(4) {
                clock += 61_000
                val before = notes.all.count { it == "BEHIND" }
                repeat(15) { session.hear(piece(it)) }
                val end = nowMs() + 5_000
                while (notes.all.count { it == "BEHIND" } == before && nowMs() < end) Thread.sleep(2)
            }
            assertTrue("NOT_USABLE" !in notes.all, "${notes.all}")
            repeat(200) { session.hear(piece(it % 100)); Thread.sleep(1) }
            notes.waitFor("NOT_USABLE")
        }
    }

    @Test
    fun `a TV that was only busy for a while listens again later`() {
        val notes = Notes()
        val loaded = AtomicInteger()
        val opened = ConcurrentLinkedQueue<FakeRecogniser>()
        val speech = LocalSpeech(::nowMs, restsMs = listOf(20, 40)) {
            // Too slow the first time, broken the second time.
            when (loaded.incrementAndGet()) {
                1 -> FakeRecogniser(eachTakesMs = 20).also(opened::add)
                2 -> error("no room")
                else -> FakeRecogniser().also(opened::add)
            }
        }
        speech.open(notes).use { session ->
            notes.waitFor("LISTENING")
            for (number in 0 until 5_000) {
                if ("NOT_USABLE" in notes.all) break
                session.hear(piece(number % 50))
                Thread.sleep(1)
            }
            notes.waitFor("NOT_USABLE")
            assertTrue(opened.first().isClosed.get(), "the memory is free in the meantime")
            notes.waitUntil { count { it == "NOT_USABLE" } == 2 && last() == "LISTENING" }
            session.hear(piece(55))
            notes.waitUntil { any { "w55" in it } }
        }
        assertEquals(3, loaded.get())
        assertEquals(2, notes.all.count { it == "NOT_USABLE" })
    }

    @Test
    fun `what cannot work on this TV is not tried again`() {
        val notes = Notes()
        val loaded = AtomicInteger()
        LocalSpeech(::nowMs, restsMs = listOf(1)) { loaded.incrementAndGet(); throw UnsatisfiedLinkError("no library") }.open(notes).use {
            notes.waitFor("NOT_USABLE")
            Thread.sleep(30)
        }
        assertEquals(1, loaded.get())
    }

    @Test
    fun `nobody loads a recogniser for a session that is closed`() {
        val notes = Notes()
        val loaded = AtomicInteger()
        val session = LocalSpeech(::nowMs, restsMs = listOf(15)) { loaded.incrementAndGet(); error("no room") }.open(notes)
        notes.waitFor("NOT_USABLE")
        session.close()
        val before = loaded.get()
        Thread.sleep(60)
        assertEquals(before, loaded.get())
    }

    @Test
    fun `there is never more than one recogniser, however often somebody starts over`() {
        val loaded = AtomicInteger()
        val open = AtomicInteger()
        val most = AtomicInteger()
        val isLoading = CountDownLatch(1)
        val mayFinish = CountDownLatch(1)
        val speech = LocalSpeech(::nowMs) {
            loaded.incrementAndGet()
            most.accumulateAndGet(open.incrementAndGet(), ::maxOf)
            isLoading.countDown()
            mayFinish.awaitLikeNativeCode()
            val real = FakeRecogniser()
            object : Recogniser by real {
                override fun close() {
                    open.decrementAndGet()
                }
            }
        }
        speech.open(Notes()).use { assertTrue(isLoading.await(5, TimeUnit.SECONDS)) }
        repeat(20) { speech.open(Notes()).close() }
        val notes = Notes()
        speech.open(notes).use {
            mayFinish.countDown()
            notes.waitFor("LISTENING")
        }
        assertEquals(1, most.get())
        assertEquals(2, loaded.get(), "whoever was closed while waiting loads nothing")
    }

    /** Loading a model does not stop when somebody interrupts it. */
    private fun CountDownLatch.awaitLikeNativeCode() {
        var interrupted = false
        while (count > 0) {
            try {
                await()
            } catch (e: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    @Test
    fun `long silence is no work`() {
        val notes = Notes()
        val recogniser = FakeRecogniser()
        LocalSpeech(::nowMs) { recogniser }.open(notes).use { session ->
            notes.waitFor("LISTENING")
            repeat(60) {
                session.hear(piece(0))
                // Slowly enough that nothing is skipped for any other reason.
                notes.waitUntil { recogniser.samples.get() >= minOf(it + 1, 15) * PIECE }
            }
            session.hear(piece(7))
            val end = nowMs() + 5_000
            while (notes.all.none { "w7" in it } && nowMs() < end) Thread.sleep(2)
            assertTrue(notes.all.any { "w7" in it }, "${notes.all}")
        }
        assertEquals(16 * PIECE, recogniser.samples.get(), "three seconds of silence and what came after it")
    }

    @Test
    fun `nothing is reported after closing`() {
        repeat(50) {
            val notes = Notes()
            val session = LocalSpeech(::nowMs) { FakeRecogniser() }.open(notes)
            notes.waitFor("LISTENING")
            repeat(20) { session.hear(piece(it)) }
            session.close()
            val count = notes.all.size
            Thread.sleep(3)
            assertEquals(count, notes.all.size)
        }
    }

    private companion object {
        const val PIECE = 3_200
    }
}
