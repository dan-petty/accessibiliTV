package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.settings.Strength
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Plays sounds through the controller and a model of Android's own effect, and checks what comes out. All levels are
 * relative to normal speech.
 */
class GuardLoopTest {
    private val speechLevel = GuardController.SPEECH_LUFS
    private val speech = TestSounds.speech(12.0, speechLevel, seed = 1)
    private val advert = TestSounds.speech(12.0, speechLevel, seed = 2, pitch = 200.0)

    private fun loudest(track: LoudnessTrack, from: Double, to: Double) = track.maxMomentary(from, to) - speechLevel
    private fun average(track: LoudnessTrack, from: Double, to: Double) = track.average(from, to) - speechLevel

    @Test
    fun `an explosion comes out close to the level of speech`() {
        val sound = speech.lasting(5.0) + TestSounds.explosion(4.0, speechLevel + 20, seed = 6) + speech.lasting(5.0)
        val allowed = mapOf(Strength.GENTLE to 3.0, Strength.STANDARD to 1.0, Strength.STRONG to 0.0)
        for ((strength, limit) in allowed) {
            val run = runGuard(sound, fixed = protection(strength))
            assertTrue(loudest(run.before, 5.0, 9.0) > 18, "the test sound is loud")
            assertTrue(loudest(run.after, 5.0, 9.0) <= limit, "$strength lets ${loudest(run.after, 5.0, 9.0)} dB through")
        }
    }

    /** Twenty decibels above speech is a hundred times its power. These are the sounds that hurt most. */
    @Test
    fun `no sudden sound of any kind stands far above speech`() {
        val loud = speechLevel + 20
        val sounds = mapOf(
            "low hum" to TestSounds.tone(2.0, 100.0, loud),
            "beep" to TestSounds.tone(2.0, 1_000.0, loud),
            "whistle" to TestSounds.tone(2.0, 3_000.0, loud),
            "siren" to TestSounds.siren(2.0, loud),
            "scream" to TestSounds.scream(2.0, loud, seed = 7),
            "cry" to TestSounds.cry(2.0, loud),
            "roar" to TestSounds.pink(2.0, loud, seed = 3),
            "hiss" to TestSounds.hiss(2.0, loud, seed = 4),
            "rumble" to TestSounds.rumble(2.0, loud, seed = 4),
        )
        val allowed = mapOf(Strength.GENTLE to 7.5, Strength.STANDARD to 4.5, Strength.STRONG to 3.5)
        for ((strength, limit) in allowed) for ((name, sound) in sounds) {
            val run = runGuard(speech.lasting(2.0) + sound, fixed = protection(strength))
            assertTrue(loudest(run.after, 2.0, 4.0) <= limit, "$strength lets ${loudest(run.after, 2.0, 4.0)} dB of a $name through")
        }
    }

    /** People turn the TV up for such a film, and its loud sounds come up as well. */
    @Test
    fun `a film with quiet voices is held down as much as any other`() {
        for (strength in Strength.entries) for (quieter in listOf(3.0, 6.0)) {
            fun leftOf(sound: Sound, usual: UsualLoudness): Double {
                val run = runGuard(speech.gain(-quieter).lasting(6.0) + sound.gain(-quieter), GuardController(usual = usual), protection(strength))
                return loudest(run.after, 6.0, 8.0) + quieter
            }
            for (sound in listOf(TestSounds.tone(2.0, 1_000.0, speechLevel + 20), TestSounds.cry(2.0, speechLevel + 20), TestSounds.pink(2.0, speechLevel + 20, seed = 3))) {
                val usual = loudest(runGuard(speech.lasting(6.0) + sound, fixed = protection(strength)).after, 6.0, 8.0)
                assertEquals(usual, leftOf(sound, UsualLoudness(QuietVoices(db = -quieter))), 0.3, "$strength, $quieter dB quieter")
                assertTrue(leftOf(sound, UsualLoudness()) > usual + 1, "$strength, $quieter dB quieter: that is what it would be otherwise")
            }
        }
    }

    /** The leveller hardly takes this for an event, so the effect has to do it alone. */
    @Test
    fun `a cry only ten decibels above speech is held down as well`() {
        val allowed = mapOf(Strength.GENTLE to 7.5, Strength.STANDARD to 5.0, Strength.STRONG to 3.0)
        for ((strength, limit) in allowed) {
            val run = runGuard(speech.lasting(2.0) + TestSounds.cry(2.0, speechLevel + 10), fixed = protection(strength))
            assertTrue(loudest(run.after, 2.0, 4.0) <= limit, "$strength lets ${loudest(run.after, 2.0, 4.0)} dB through")
        }
    }

    @Test
    fun `a sudden sound is held down even when nothing steers the effect any more`() {
        val sound = speech.lasting(4.0) + TestSounds.explosion(3.0, speechLevel + 20, seed = 6)
        val run = runGuard(sound, controller = null, fixed = protection())
        assertTrue(loudest(run.after, 4.0, 7.0) <= 4.5, "${loudest(run.after, 4.0, 7.0)} dB")
    }

    @Test
    fun `a scream is held down harder than its loudness alone would ask for`() {
        val sound = speech.lasting(4.0) + TestSounds.scream(1.5, speechLevel + 12, seed = 7)
        val run = runGuard(sound)
        assertTrue(loudest(run.after, 4.0, 5.5) <= 3.5, "${loudest(run.after, 4.0, 5.5)} dB")
    }

    @Test
    fun `a loud advertisement settles at the level of speech within two seconds`() {
        val undisturbed = runGuard(speech.lasting(6.0)).after
        for (louder in listOf(6.0, 13.0)) {
            val run = runGuard(speech.lasting(5.0) + advert.gain(louder) + speech.lasting(6.0))
            assertTrue(average(run.after, 5.0, 7.0) <= 2.5, "+$louder: first two seconds ${average(run.after, 5.0, 7.0)} dB")
            assertEquals(0.5, average(run.after, 8.0, 17.0), 1.0, "+$louder: the rest")
            assertEquals(average(undisturbed, 2.0, 5.0), average(run.after, 19.0, 22.0), 1.5, "+$louder: speech is back afterwards")
        }
    }

    @Test
    fun `the words after a loud advertisement are back within a second and a half`() {
        for (strength in Strength.entries) {
            val run = runGuard(speech.lasting(5.0) + advert.gain(10.0) + speech.lasting(4.0), fixed = protection(strength))
            val lost = average(run.before, 18.5, 19.5) - average(run.after, 18.5, 19.5)
            assertTrue(lost <= 1.5, "$strength makes them $lost dB too quiet")
        }
    }

    @Test
    fun `an advertisement that keeps stopping cannot jump out each time`() {
        val bursts = (0 until 4).map { advert.part(it * 2.0, it * 2 + 2.0).gain(13.0) + TestSounds.silence(1.0) }.reduce(Sound::plus)
        val run = runGuard(speech.lasting(4.0) + bursts)
        for (burst in 0 until 4) {
            val level = loudest(run.after, 4.0 + 3 * burst, 6.0 + 3 * burst)
            assertTrue(level <= 6.5, "burst $burst reaches $level dB")
        }
    }

    @Test
    fun `a quiet scene in a loud programme is no reason to turn up`() {
        val loud = speech.gain(12.0)
        val quietScene = TestSounds.pink(15.0, speechLevel - 8, seed = 9)
        val run = runGuard(loud.lasting(30.0) + quietScene + loud.lasting(4.0))
        assertTrue(run.settings.last { true }.inputGainDb < -8, "the programme stays turned down")
        assertTrue(loudest(run.after, 45.0, 49.0) <= 5.0, "${loudest(run.after, 45.0, 49.0)} dB when it gets loud again")
    }

    @Test
    fun `dialogue is back soon after an explosion`() {
        for (pause in listOf(0.0, 1.5)) {
            val run = runGuard(speech.lasting(4.0) + TestSounds.explosion(2.0, speechLevel + 20, seed = 6).part(0.0, 1.0) + TestSounds.silence(pause) + speech.lasting(6.0))
            val back = 5 + pause
            assertEquals(average(run.before, back + 2, back + 6), average(run.after, back + 2, back + 6), 2.0, "after a pause of $pause s")
        }
    }

    @Test
    fun `the words right after a blast are not lost`() {
        val blast = TestSounds.explosion(2.0, speechLevel + 20, seed = 6).part(0.0, 1.0)
        for (strength in Strength.entries) {
            val run = runGuard(speech.lasting(4.0) + blast + speech.lasting(3.0), fixed = protection(strength))
            val lost = average(run.before, 5.5, 6.5) - average(run.after, 5.5, 6.5)
            assertTrue(lost <= 5, "$strength makes them $lost dB too quiet")
        }
    }

    @Test
    fun `it also works on devices whose meter hears the sound after the effect`() {
        for (louder in listOf(0.0, 6.0, 13.0)) {
            val run = runGuard(speech.lasting(5.0) + advert.gain(louder) + speech.lasting(6.0), meterAfterEffect = true)
            assertTrue(average(run.after, 5.0, 7.0) <= 3.0, "+$louder: first two seconds ${average(run.after, 5.0, 7.0)} dB")
            assertEquals(0.0, average(run.after, 8.0, 17.0), 2.5, "+$louder: the rest")
            assertEquals(average(run.before, 19.0, 22.0), average(run.after, 19.0, 22.0), 3.0, "+$louder: speech is back afterwards")
        }
    }

    @Test
    fun `turning something down does not make it look louder to a meter behind the effect`() {
        for (louder in listOf(10.0, 12.0)) {
            var believed = -100.0
            val sound = speech.lasting(4.0) + advert.gain(louder).lasting(2.0) + speech.lasting(2.0)
            runGuard(sound, meterAfterEffect = true, onTick = { controller, _ -> believed = max(believed, controller.momentDb ?: believed) })
            assertTrue(believed <= louder, "+$louder dB is taken for $believed dB")
        }
    }

    @Test
    fun `ordinary speech keeps its level`() {
        for (strength in Strength.entries) {
            val run = runGuard(speech, fixed = protection(strength))
            assertEquals(average(run.before, 1.0, 12.0), average(run.after, 1.0, 12.0), 2.5, "$strength")
        }
    }

    @Test
    fun `quiet speech is lifted only as far as allowed and only while someone speaks`() {
        val quiet = speech.gain(-10.0).lasting(15.0)
        fun gain(lift: Double, speaking: Boolean) = runGuard(quiet) { Scene(protection(liftDb = lift), speech = speaking) }.settings.last().inputGainDb
        assertEquals(4.0, gain(lift = 4.0, speaking = true), 0.1)
        assertEquals(0.0, gain(lift = 4.0, speaking = false), 1e-9)
        assertEquals(0.0, gain(lift = 0.0, speaking = true), 1e-9)
    }

    @Test
    fun `a lift never makes a sudden sound louder than the limit`() {
        val sound = speech.gain(-10.0).lasting(10.0) + TestSounds.explosion(3.0, speechLevel + 20, seed = 6)
        val run = runGuard(sound) { Scene(protection(liftDb = 8.0), speech = it < 10) }
        assertTrue(run.settings[195].inputGainDb > 3, "the speech was lifted")
        assertTrue(loudest(run.after, 10.0, 13.0) <= 5.0, "${loudest(run.after, 10.0, 13.0)} dB")
    }

    @Test
    fun `protection is the same at every volume`() {
        val sound = speech.lasting(4.0) + TestSounds.explosion(3.0, speechLevel + 20, seed = 6)
        val full = runGuard(sound) { Scene(protection()) }
        for (volume in listOf(-12.0, -30.0)) {
            val lower = runGuard(sound) { Scene(protection(), volumeDb = volume) }
            assertEquals(loudest(full.after, 4.0, 7.0) + volume, loudest(lower.after, 4.0, 7.0), 0.3, "at $volume dB")
        }
    }

    @Test
    fun `softening turns everything down by exactly that much`() {
        val sound = speech.lasting(4.0) + TestSounds.explosion(3.0, speechLevel + 20, seed = 6)
        val plain = runGuard(sound)
        val softer = runGuard(sound) { Scene(protection(softenDb = 8.0)) }
        assertEquals(average(plain.after, 2.0, 4.0) - 8, average(softer.after, 2.0, 4.0), 0.3)
        assertEquals(loudest(plain.after, 4.0, 7.0) - 8, loudest(softer.after, 4.0, 7.0), 0.3)
    }

    @Test
    fun `muted sound cannot be heard`() {
        val run = runGuard(speech.lasting(6.0)) { Scene(protection(mute = it >= 2)) }
        assertTrue(run.after.maxMomentary(3.0, 6.0) < -95, "${run.after.maxMomentary(3.0, 6.0)} LUFS")
    }

    @Test
    fun `switched off means untouched`() {
        val run = runGuard(TestSounds.pink(4.0, speechLevel + 20, seed = 3)) { Scene(protection(enabled = false)) }
        assertEquals(run.before.average(1.0, 3.9), run.after.average(1.0, 3.9), 0.1)
    }
}
