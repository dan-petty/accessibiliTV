package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.learn.Broadcasts
import com.danielpetty.accessibilitv.core.learn.KnownSound
import com.danielpetty.accessibilitv.core.learn.KnownSounds
import com.danielpetty.accessibilitv.core.learn.LearnedResponse
import com.danielpetty.accessibilitv.core.learn.Listener
import com.danielpetty.accessibilitv.core.settings.Protection
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.Strength
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the guard does when a sound comes that it knows. */
class ExpectedSoundTest {
    @TempDir
    lateinit var folder: File
    private val outputs = mapOf("HDMI" to OutputTraits(heard = true))
    private val broadcast = Broadcasts.broadcast(7)

    private fun oneThatKnows() = Listener(Broadcasts.knownIn(folder)).learned

    /** The settings of the effect at each step while the broadcast is on. The guard may use what was [learned] from that second on. */
    private fun FakeTv.play(learned: LearnedResponse?, from: Double = 0.0): List<EffectSetting> {
        val meter = SoundMeter(broadcast)
        val settings = mutableListOf<EffectSetting>()
        run(20.0) {
            setting?.let(settings::add)
            meter.atMs = nowMs
            soundDb = meter.levelDb()
            meter.snapshot(snapshot)
            if (nowMs >= from * 1_000) {
                engine.learned = learned
            } else {
                learned?.hear(nowMs, meter.levelDb() + LoudnessWindows.aboveMeterDb(2) - GuardController.SPEECH_LUFS, meter)
            }
            learned?.work()
        }
        return settings
    }

    private fun List<EffectSetting>.at(second: Double) = this[(second * 1_000 / GuardController.TICK_MS).toInt()]

    @Test
    fun `the TV is turned down before a loud moment that is expected, and the log says so`() {
        val tv = FakeTv(GuardMemory(outputs = outputs))
        val settings = tv.play(oneThatKnows())
        for (loud in Broadcasts.loud) assertTrue(settings.at(loud.start - 0.1).trimDb < -4, "${settings.at(loud.start - 0.1).trimDb} dB")
        assertEquals(0.0, settings.at(13.0).trimDb, 0.1)
        assertEquals(setOf(true), tv.loudMoments.map { it.expected }.toSet())
        assertEquals(1, assertNotNull(tv.status.learned).sounds)
    }

    @Test
    fun `the log claims nothing when a sound was only recognised after it had become loud`() {
        val tv = FakeTv(GuardMemory(outputs = outputs))
        val start = Broadcasts.loud.first().start
        val settings = tv.play(oneThatKnows(), from = start)
        assertTrue(settings.at(start + 0.2).trimDb < -4, "it helps with the rest of it")
        assertEquals(listOf(false), tv.loudMoments.map { it.expected })
    }

    @Test
    fun `the log claims nothing when the limiter alone was enough`() {
        val tv = FakeTv(GuardMemory(outputs = outputs)).apply { settings = Settings(Protection(extraCareDb = 12.0)) }
        val settings = tv.play(oneThatKnows())
        for (loud in Broadcasts.loud) assertEquals(0.0, settings.at(loud.start - 0.1).trimDb, 0.1)
        assertEquals(setOf(false), tv.loudMoments.map { it.expected }.toSet())
    }

    @Test
    fun `what is expected ends up where it would have without learning`() {
        for (strength in Strength.entries) {
            val (knowing, other) = listOf(oneThatKnows(), null).map { learned ->
                FakeTv(GuardMemory(outputs = outputs)).apply { settings = Settings(Protection(strength = strength)) }.play(learned)
            }
            for (loud in Broadcasts.loud) assertEquals(other.at(loud.endInclusive).trimDb, knowing.at(loud.endInclusive).trimDb, 1.0, "$strength")
        }
    }

    @Test
    fun `apart from that, everything stays as it is without learning`() {
        val knowing = FakeTv(GuardMemory(outputs = outputs)).play(oneThatKnows())
        val other = FakeTv(GuardMemory(outputs = outputs)).play(null)
        assertEquals(other, knowing.mapIndexed { i, it -> it.copy(trimDb = other[i].trimDb) })
        assertTrue(knowing.indices.all { knowing[it].trimDb <= other[it].trimDb })
    }

    @Test
    fun `a guard that is switched off does not claim to have turned anything down`() {
        val tv = FakeTv(GuardMemory(outputs = outputs)).apply { settings = Settings(Protection(enabled = false)) }
        assertTrue(tv.play(oneThatKnows()).all { it.trimDb == 0.0 })
        assertEquals(setOf(false), tv.loudMoments.map { it.expected }.toSet())
    }

    @Test
    fun `nothing is listened to while learning is switched off, when the meter hears what the guard does, or without knowing how loud it is`() {
        val off = FakeTv(GuardMemory(outputs = outputs)).apply { play(null) }
        assertEquals(0, off.snapshotsTaken)
        assertNull(off.status.learned)
        val behind = FakeTv(GuardMemory(outputs = mapOf("HDMI" to OutputTraits(heard = true, meterAfterEffect = true))))
        behind.meterAfterEffect = true
        behind.play(oneThatKnows())
        assertEquals(0, behind.snapshotsTaken)
        assertNull(behind.status.learned)
        // The volume is not at its highest, and nobody knows yet where this TV applies it.
        val guessing = FakeTv(chosenStep = 8).apply { play(oneThatKnows()) }
        assertEquals(0, guessing.snapshotsTaken)
        assertNull(guessing.status.learned)
    }

    /** They have to show again each time what they do with the volume. Until then, it counts what they did the last time. */
    @Test
    fun `with headphones that the guard knows, it is ready in time from the first minute on`() {
        val tv = FakeTv(GuardMemory(outputs = mapOf("Bluetooth" to OutputTraits(heard = true))), chosenStep = 12).apply { output = "Bluetooth" }
        val settings = tv.play(oneThatKnows())
        for (loud in Broadcasts.loud) assertTrue(settings.at(loud.start - 0.1).trimDb < -4, "${settings.at(loud.start - 0.1).trimDb} dB")
    }

    @Test
    fun `the guard does not learn from the tone that it plays itself`() {
        val tv = FakeTv().apply { engine.learned = oneThatKnows() }
        tv.run(60.0)
        assertTrue(tv.saved.outputs.getValue("HDMI").heard)
        assertEquals(0, tv.snapshotsTaken)
    }

    /** Two equal TVs go through the same evening. Only one has a guard that learns, and that is wrong about when it will be loud. */
    @Test
    fun `whatever happens, a guard that learns only ever turns the sound down further, and only for a moment`() {
        val meter = SoundMeter(broadcast)
        val heard = List((broadcast.seconds * 1_000 / GuardController.TICK_MS).toInt() - 1) { tick ->
            meter.atMs = tick * GuardController.TICK_MS
            meter.levelDb() to ByteArray(Meter.SNAPSHOT).also(meter::snapshot)
        }
        var timesQuieter = 0
        for (seed in 0 until 40) {
            val random = Random(seed)
            val folder = Broadcasts.knownIn(File(folder, "$seed"))
            val trouble = { what: String, e: Throwable -> throw AssertionError(what, e) }
            KnownSounds(folder, 60, { 20_000 }, trouble).run {
                val sound = all.single()
                forget(sound)
                keep(KnownSound(sound.opening, sound.signs, anyLoudness(random, sound.loudness.size), sound.heardOn))
            }
            fun guardStarts() = LearnedResponse(folder, 60, { 20_000 }, trouble)
            var learned = guardStarts()
            val memory = GuardMemory(outputs = outputs.takeIf { random.nextInt(3) > 0 }.orEmpty())
            val tvs = random.nextInt(1, 21).let { step -> List(2) { FakeTv(memory, step) } }
            val (knowing, other) = tvs
            var at = 0
            var plays = true
            var hangs = 0
            var expectedMs = Long.MIN_VALUE / 2
            repeat(1_000) { tick ->
                if (random.nextInt(50) == 0) when (random.nextInt(15)) {
                    0 -> plays = !plays
                    1 -> at = random.nextInt(heard.size)
                    2 -> random.nextInt(21).let { step -> tvs.forEach { it.choose(step) } }
                    3 -> tvs.forEach { it.killEffect() }
                    4 -> tvs.forEach { it.killMeter() }
                    5 -> listOf("film", "clips", null).random(random).let { app -> tvs.forEach { it.app = app } }
                    6 -> tvs.forEach { it.bypasses = !it.bypasses }
                    7 -> listOf("HDMI", "Bluetooth").random(random).let { output -> tvs.forEach { it.output = output } }
                    8 -> tvs.forEach { it.mixer++ }
                    9 -> tvs.forEach { it.refusesEffect = !it.refusesEffect }
                    10 -> tvs.forEach { it.refusesMeter = !it.refusesMeter }
                    11 -> tvs.forEach { it.restartGuard() }
                    12 -> hangs = random.nextInt(100)
                    13 -> Settings(Protection(enabled = random.nextInt(4) > 0, strength = Strength.entries.random(random)))
                        .let { settings -> tvs.forEach { it.settings = settings } }
                    14 -> learned = guardStarts()
                }
                if (plays) at = (at + 1) % heard.size
                knowing.engine.learned = learned
                if (learned.expectedDb(knowing.nowMs + GuardController.TICK_MS) != null) expectedMs = knowing.nowMs
                for (tv in tvs) {
                    tv.soundDb = heard[at].first.takeIf { plays }
                    tv.snapshot = heard[at].second
                    tv.run(GuardController.TICK_MS / 1_000.0)
                }
                if (hangs > 0) hangs-- else learned.work()

                val mine = knowing.setting ?: return@repeat assertNull(other.setting)
                val theirs = assertNotNull(other.setting)
                assertEquals(theirs, mine.copy(trimDb = theirs.trimDb))
                val further = theirs.trimDb - mine.trimDb
                assertTrue(further >= -1e-9, "${-further} dB louder in tick $tick of evening $seed")
                if (further > 1) timesQuieter++
                val isOver = knowing.effectInPlace && knowing.nowMs - expectedMs > 3_000
                if (isOver) assertEquals(0.0, further, 1e-9, "still quieter in tick $tick of evening $seed")
                assertEquals(other.status, knowing.status.copy(learned = null, gainDb = other.status.gainDb))
                val (did, didOther) = tvs.map { listOf(it.builds, it.meterBuilds, it.step, it.timesMuted) }
                assertEquals(didOther, did)
            }
        }
        assertTrue(timesQuieter > 500, "it made a difference only $timesQuieter times")
    }

    private fun anyLoudness(random: Random, steps: Int): ByteArray {
        val loudness = mutableListOf<Byte>()
        while (loudness.size < steps) {
            val db = random.nextInt(-100, 101).toByte()
            loudness += List(random.nextInt(1, 200)) { db }
        }
        return loudness.take(steps).toByteArray()
    }

    /** The same with a model of Android's effect, to hear what comes out. */
    @Test
    fun `what is expected comes out quieter from its first moment on, and nothing comes out louder`() {
        val sound = broadcast.part(4.0, 12.0)
        val loudFrom = Broadcasts.loud.first().start - 4
        val learned = oneThatKnows()
        val meter = SoundMeter(sound)
        val listen = { controller: GuardController, ms: Long ->
            meter.atMs = ms
            controller.momentDb?.let { learned.hear(ms, it, meter) }
            learned.work()
        }
        val knowing = runGuard(sound, onTick = listen) { Scene(protection(), expectedDb = learned.expectedDb((it * 1_000).toLong())) }.after
        val alone = runGuard(sound).after
        for (length in listOf(0.05, 0.4, 1.0)) {
            val gained = alone.maxStep(loudFrom, loudFrom + length) - knowing.maxStep(loudFrom, loudFrom + length)
            assertTrue(gained > 3.5, "only $gained dB quieter in the first $length s")
        }
        assertTrue((0 until alone.size).all { knowing.step(it) <= alone.step(it) + 0.01 })
    }
}
