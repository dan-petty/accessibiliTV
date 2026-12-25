package com.danielpetty.accessibilitv.core.learn

import com.danielpetty.accessibilitv.core.guard.GuardController
import com.danielpetty.accessibilitv.core.guard.Learned
import com.danielpetty.accessibilitv.core.guard.LoudnessWindows
import com.danielpetty.accessibilitv.core.guard.RATE
import com.danielpetty.accessibilitv.core.guard.Sound
import com.danielpetty.accessibilitv.core.guard.SoundMeter
import com.danielpetty.accessibilitv.core.guard.TestSounds
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.random.Random

/** An advertisement that comes again and again, each time between other parts of a programme. */
object Broadcasts {
    private const val SPEECH = GuardController.SPEECH_LUFS

    /** When it is loud, in seconds from the start of a broadcast. */
    val loud = listOf(10.0..11.0, 14.0..15.5)
    private val calm = TestSounds.speech(12.0, SPEECH, seed = 1)
    private val advert = calm.mix(TestSounds.siren(1.0, SPEECH + 18), 5.0).mix(TestSounds.pink(1.5, SPEECH + 15, seed = 2), 9.0)

    fun broadcast(seed: Int) = around(advert, seed)

    /** The advertisement as it was, but the loud parts have been taken out. */
    fun calmBroadcast(seed: Int) = around(calm, seed)

    /** A [sound] between parts of a programme, which are different ones for each [seed]. */
    fun around(sound: Sound, seed: Int) =
        TestSounds.speech(5.0, SPEECH, seed = 10 + seed) + sound + TestSounds.speech(27.0, SPEECH, seed = 50 + seed)

    /** What a guard says and expects during the first broadcasts, and the files that it leaves behind. */
    class Beginning(
        val filesAfterFirst: List<String>,
        val status: List<Learned?>,
        val expected: List<Map<Double, Double>>,
        val files: Map<String, String>,
    )

    val beginning by lazy {
        val folder = createTempDirectory("sounds").toFile()
        val listener = Listener(folder)
        val expected = mutableListOf(listener.play(broadcast(0)))
        val filesAfterFirst = folder.list().orEmpty().toList()
        val status = mutableListOf(listener.learned.status)
        for (i in 1..4) {
            expected += listener.play(broadcast(i))
            status += listener.learned.status
        }
        val files = folder.listFiles().orEmpty().associate { it.name to it.readText() }
        folder.deleteRecursively()
        Beginning(filesAfterFirst, status, expected, files)
    }

    /** Puts everything into [folder] that a guard needs to know the advertisement and to act on it. */
    fun knownIn(folder: File): File {
        folder.mkdirs()
        beginning.files.forEach { (name, text) -> File(folder, name).writeText(text) }
        return folder
    }
}

/** A guard that only listens and learns, to one broadcast after the other. */
class Listener(folder: File, keepDays: Int = 60, today: () -> Long = { 20_000 }) {
    val troubles = mutableListOf<String>()
    val learned = LearnedResponse(folder, keepDays, today) { what, _ -> troubles += what }
    private val random = Random(3)
    private var nowMs = 0L

    /** Plays a [sound] after a pause. Returns how loud it was expected to get at each moment, by the seconds since its start. */
    fun play(
        sound: Sound,
        sampleRate: Int = RATE,
        pauseMs: Long = 1_000,
        hasTimeToLearn: (Double) -> Boolean = { true },
    ): Map<Double, Double> {
        val meter = SoundMeter(sound, sampleRate)
        val expected = mutableMapOf<Double, Double>()
        val startMs = nowMs + pauseMs
        nowMs = startMs
        while (nowMs - startMs < sound.seconds * 1_000) {
            meter.atMs = nowMs - startMs
            val seconds = meter.atMs / 1_000.0
            learned.expectedDb(nowMs)?.let { expected[seconds] = it }
            learned.hear(nowMs, meter.levelDb() + LoudnessWindows.aboveMeterDb(2) - GuardController.SPEECH_LUFS, meter)
            if (hasTimeToLearn(seconds)) learned.work()
            // No TV keeps time exactly, and now and then it has something else to do.
            nowMs += random.nextLong(46, 58) + if (random.nextInt(40) == 0) 60 else 0
        }
        return expected
    }
}
