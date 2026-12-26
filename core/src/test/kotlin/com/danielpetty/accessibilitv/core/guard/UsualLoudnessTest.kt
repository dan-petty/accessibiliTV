package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.audio.powerToDb
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UsualLoudnessTest {
    private val usual = UsualLoudness()
    private var nowMs = 0L

    /** How far the guard turns down what plays. */
    private var gainDb = 0.0

    /** Plays something for that long. Its loudness, relative to normal speech, may change with the seconds. */
    private fun play(seconds: Int, db: (Int) -> Double) = repeat(seconds * 20) { hear(db(it / 20)) }

    private fun hear(db: Double) {
        nowMs += 50
        usual.hear(nowMs, db, gainDb)
    }

    /** Something begins after silence. The loudness of three seconds takes as long to get there. */
    private fun begin(app: String?, db: Double, turnUpAfter: Int? = null) {
        usual.newProgramme(app)
        play(10) { -60.0 }
        for (seconds in 0..3) {
            if (seconds == turnUpAfter) usual.turnedUp(4.0)
            play(1) { db + powerToDb(minOf(1.0, (seconds + 0.5) / 3)) }
        }
    }

    private fun quietFilm() {
        usual.newProgramme("film")
        play(420) { -8.0 }
        assertEquals(UsualLoudness.LOWEST_DB, usual.db)
    }

    @Test
    fun `a film with quiet voices is followed down within minutes, and a normal one after it back up`() {
        play(60) { -4.0 }
        assertEquals(-1.2, usual.db, 0.1)
        play(240) { -4.0 }
        assertEquals(-4.0, usual.db, 0.01)
        play(60) { 0.0 }
        assertEquals(-2.2, usual.db, 0.1)
        play(120) { 0.0 }
        assertEquals(0.0, usual.db, 0.01)
    }

    /** The TV may still be turned up. Whoever starts something else has to notice that soon. */
    @Test
    fun `in another app, normal voices are back within a minute`() {
        usual.newProgramme("film")
        play(420) { -6.0 }
        usual.newProgramme("news")
        play(20) { 0.0 }
        assertEquals(-3.0, usual.db, 0.1)
        play(25) { 0.0 }
        assertEquals(0.0, usual.db, 0.01)
    }

    @Test
    fun `a look at the home screen or other headphones do not change what is known about the film`() {
        usual.newProgramme("film")
        play(420) { -6.0 }
        usual.newProgramme("home")
        play(10) { -60.0 }
        usual.newProgramme("film")
        usual.newProgramme("film")
        play(20) { 0.0 }
        assertEquals(-5.4, usual.db, 0.1)
    }

    @Test
    fun `whoever turns the TV up for the next film with quiet voices is not in a hurry`() {
        usual.newProgramme("film")
        play(420) { -6.0 }
        usual.newProgramme("other film")
        play(10) { 0.0 }
        play(20) { -6.0 }
        usual.turnedUp(4.0)
        assertTrue(usual.db < -5, "${usual.db}")
        val before = usual.db
        play(10) { 0.0 }
        assertEquals(before + 0.3, usual.db, 0.1)
    }

    @Test
    fun `whoever turns the TV up for normal voices still waits for them`() {
        quietFilm()
        usual.newProgramme("news")
        play(5) { 0.0 }
        usual.turnedUp(2.0)
        play(40) { 0.0 }
        assertEquals(0.0, usual.db, 0.1)
    }

    @Test
    fun `also when the limits are down as far as they go already`() {
        quietFilm()
        usual.newProgramme("other film")
        play(20) { -8.0 }
        usual.turnedUp(4.0)
        play(30) { 5.0 }
        assertEquals(-5.1, usual.db, 0.1)
    }

    @Test
    fun `whoever turns the TV up in the first seconds of a film with quiet voices does not have to do it again`() {
        for (app in listOf("news", "film")) for (seconds in 0..3) {
            usual.startOver()
            begin("news", 0.0)
            play(60) { 0.0 }
            begin(app, -8.0, turnUpAfter = seconds)
            play(1) { -8.0 }
            assertEquals(-4.0, usual.db, 0.3, "$app after $seconds seconds")
        }
    }

    @Test
    fun `turning the TV up in the first seconds of normal voices changes nothing`() {
        for (seconds in 0..3) {
            usual.startOver()
            begin("news", 0.0, turnUpAfter = seconds)
            play(5) { 0.0 }
            assertEquals(0.0, usual.db, 0.2, "after $seconds seconds")
        }
    }

    @Test
    fun `mute does not make quiet voices look loud`() {
        play(30) { -8.0 }
        // For a moment, what was heard before the mute counts at the volume after it.
        play(1) { 30.0 }
        play(2) { -8.0 }
        usual.turnedUp(6.0)
        assertEquals(UsualLoudness.LOWEST_DB, usual.db, 0.1)
    }

    /** The guard hears nothing at all then, not even silence. */
    @Test
    fun `whoever turns the TV up right after a pause means the voices after it`() {
        for ((before, after) in listOf(0.0 to -8.0, -8.0 to 0.0)) for (pauseMs in listOf(2_000L, 60_000L)) {
            usual.startOver()
            play(20) { before }
            nowMs += pauseMs
            play(1) { after + powerToDb(0.5 / 3) }
            usual.turnedUp(4.0)
            play(2) { after + powerToDb((it + 1.5) / 3) }
            play(1) { after }
            assertEquals(if (after < 0) -4.0 else 0.0, usual.db, 0.5, "from $before to $after, $pauseMs ms")
        }
    }

    /** Steps in the dark are silence and sound by turns, and so soft that people turn them up. */
    @Test
    fun `turning the TV up in a scene that is almost silent counts like in any other soft scene`() {
        for (second in 4..19) {
            usual.startOver()
            play(120) { 0.0 }
            play(second) { if (it % 4 == 3) -60.0 else -20.0 }
            usual.turnedUp(4.0)
            play(20) { 0.0 }
            assertEquals(-3.7, usual.db, 0.4, "after $second seconds")
        }
    }

    /** Nobody asks how loud an advertisement is, so that is like a pause. */
    @Test
    fun `turning the TV up in the menu or in an advertisement says nothing about the voices of the next film`() {
        for (before in listOf("nothing", "silence", "another film")) {
            usual.startOver()
            if (before == "another film") play(60) { 0.0 }
            usual.newProgramme("film")
            if (before == "silence") play(2) { -60.0 }
            nowMs += 10_000
            usual.turnedUp(6.0)
            nowMs += 5_000
            // Many films open softly.
            play(20) { -15.0 }
            assertEquals(-0.4, usual.db, 0.1, "after $before")
            usual.turnedUp(4.0)
            assertEquals(-4.4, usual.db, 0.1, "in a pause of that film it does")
        }
    }

    @Test
    fun `whoever only looks at something else for a while goes on with the same film`() {
        quietFilm()
        for ((app, seconds) in listOf("home" to 1, "clips" to 60, "home" to 10)) {
            usual.newProgramme(app)
            play(seconds) { 0.0 }
            // Perhaps only on the next evening. The TV is still turned up then.
            nowMs += 20 * 3_600_000
        }
        assertTrue(usual.db > -1, "${usual.db}")
        usual.newProgramme("film")
        play(5) { -8.0 }
        assertEquals(UsualLoudness.LOWEST_DB, usual.db, 0.1)
        play(30) { 5.0 }
        assertEquals(-5.1, usual.db, 0.1, "a loud scene")
    }

    @Test
    fun `when everything was louder than it seemed, nothing that was known counts any more`() {
        quietFilm()
        usual.newProgramme("news")
        play(20) { 0.0 }
        usual.startOver()
        for (app in listOf("news", "film")) {
            usual.newProgramme(app)
            play(5) { 0.0 }
            assertEquals(0.0, usual.db, 0.1, app)
        }
    }

    @Test
    fun `whoever only looks at a quiet film for a while goes on with normal voices`() {
        usual.newProgramme("news")
        play(300) { 0.0 }
        usual.newProgramme("film")
        play(20) { -8.0 }
        usual.turnedUp(8.0)
        assertEquals(UsualLoudness.LOWEST_DB, usual.db, 0.1)
        usual.newProgramme("news")
        play(45) { 0.0 }
        assertEquals(0.0, usual.db, 0.1)
    }

    @Test
    fun `an app without a name is no other app`() {
        quietFilm()
        for (app in listOf(null, "film")) {
            usual.newProgramme(app)
            play(20) { 0.0 }
        }
        assertEquals(-4.8, usual.db, 0.1)
    }

    @Test
    fun `after a soft opening, normal voices are still back within a minute`() {
        quietFilm()
        usual.newProgramme("series")
        play(240) { -20.0 }
        play(45) { 0.0 }
        assertEquals(0.0, usual.db, 0.1)
    }

    @Test
    fun `very quiet voices are no soft opening for ever`() {
        quietFilm()
        usual.newProgramme("other film")
        play(420) { -12.0 }
        play(30) { 5.0 }
        assertEquals(-5.1, usual.db, 0.1)
    }

    @Test
    fun `whoever has watched something else for longer may well be back for another film`() {
        quietFilm()
        usual.newProgramme("news")
        play(150) { 0.0 }
        usual.newProgramme("film")
        play(5) { -8.0 }
        assertEquals(0.0, usual.db, 0.2)
    }

    @Test
    fun `after two minutes, another app is like any other programme`() {
        usual.newProgramme("film")
        play(420) { -6.0 }
        usual.newProgramme("other film")
        play(120) { -6.0 }
        play(20) { 0.0 }
        assertEquals(-5.4, usual.db, 0.1)
    }

    @Test
    fun `quiet scenes in a film with normal voices hardly matter`() {
        play(3_600) { if (it / 30 % 2 == 0) 0.0 else -15.0 }
        assertTrue(usual.db > -1, "${usual.db}")
    }

    @Test
    fun `silence says nothing`() {
        play(300) { -4.0 }
        play(3_600) { -40.0 }
        assertEquals(-4.0, usual.db, 0.01)
    }

    @Test
    fun `turning the TV up for quiet voices counts at once, as far as they are quiet`() {
        play(20) { -4.0 }
        usual.turnedUp(2.0)
        assertEquals(-2.4, usual.db, 0.1)
        usual.turnedUp(2.0)
        usual.turnedUp(2.0)
        assertEquals(-4.0, usual.db, 0.1)
    }

    /** That is when most people do it. */
    @Test
    fun `turning the TV up right after a loud scene counts as well`() {
        for (seconds in listOf(0, 1, 3, 5, 10, 25)) for (app in listOf("film", "news")) {
            usual.startOver()
            usual.newProgramme("news")
            play(60) { 0.0 }
            usual.newProgramme(app)
            play(30) { 10.0 }
            play(seconds) { -8.0 }
            repeat(2) { usual.turnedUp(2.0) }
            play(20) { -8.0 }
            val quiet = usual.db
            assertEquals(-4.4 - seconds / 50.0, quiet, 0.4, "$app, $seconds s after it")
            // Nor is anybody waiting for normal voices then.
            play(20) { 10.0 }
            assertEquals(quiet + 0.6, usual.db, 0.1, "$app, $seconds s after it")
        }
    }

    /** When two of the last three seconds were a pause, everybody seems to speak 5 dB more quietly. And no voice is a loud scene, however far it is turned down. */
    @Test
    fun `turning the TV up in a pause between two sentences does not make normal voices quiet ones`() {
        val conversation = listOf(1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, -1.0, -4.0, -1.0)
        for (guardDb in listOf(0.0, -6.0)) for (second in conversation.indices) {
            usual.startOver()
            gainDb = guardDb
            play(310 + second) { conversation[it % 10] }
            repeat(3) { usual.turnedUp(2.0) }
            play(5) { conversation[(second + it) % 10] }
            gainDb = 0.0
            hear(conversation[(second + 5) % 10])
            assertEquals(0.0, usual.db, 1.6, "in second $second, turned down by $guardDb dB")
        }
    }

    @Test
    fun `whoever turns the TV up in a loud app has no quiet voices there`() {
        gainDb = -8.0
        play(60) { 8.0 }
        usual.turnedUp(4.0)
        play(5) { 8.0 }
        assertEquals(0.0, usual.db, 0.1)
    }

    /** While the last sound dies away, the last three seconds seem quieter and quieter. */
    @Test
    fun `turning the TV up in a silent moment says nothing about the voices`() {
        for (isOver in listOf(false, true)) {
            usual.startOver()
            play(60) { 0.0 }
            for (db in listOf(-5.0, -10.0, -20.0, -40.0)) hear(db)
            usual.turnedUp(4.0)
            if (isOver) play(1) { -40.0 }
            for (db in listOf(-10.0, -5.0, -3.0, -1.0)) hear(db)
            play(10) { 0.0 }
            assertEquals(0.0, usual.db, 0.2)
        }
    }

    @Test
    fun `turning the TV up before a quiet scene has nothing to do with that`() {
        for (seconds in listOf(0, 3, 21)) {
            usual.startOver()
            play(60) { 0.0 }
            usual.turnedUp(6.0)
            play(seconds) { 0.0 }
            play(10) { -8.0 }
            assertEquals(-0.2, usual.db, 0.1, "$seconds s before it")
        }
    }

    /** After a loud scene, only the last three seconds count, and part of those may be silence. */
    @Test
    fun `turning the TV up in a moment of silence after a loud scene does not make normal voices quiet ones either`() {
        for (second in 0..6) {
            usual.startOver()
            play(60) { 0.0 }
            play(10) { 10.0 }
            play(5) { 0.0 }
            for (now in 0..15) {
                if (now == second) usual.turnedUp(4.0)
                play(1) { if (now < 3) -60.0 else powerToDb(minOf(1.0, (now - 2.5) / 3)) }
            }
            assertEquals(0.0, usual.db, 0.3, "in second $second")
        }
    }

    @Test
    fun `whoever turns the TV up after a loud scene and straight back down waits for nothing`() {
        play(60) { 0.0 }
        play(30) { 10.0 }
        usual.turnedUp(4.0)
        usual.takenBack(4.0, 0.0)
        play(10) { -8.0 }
        assertEquals(-0.2, usual.db, 0.1)
    }

    @Test
    fun `turning the TV up for something else changes nothing`() {
        usual.turnedUp(4.0)
        assertEquals(0.0, usual.db, "nothing was heard yet")
        play(20) { 2.0 }
        usual.turnedUp(4.0)
        play(21) { 2.0 }
        assertEquals(0.0, usual.db, "it is no quieter than usual")
        play(20) { -4.0 }
        usual.newProgramme("other")
        usual.turnedUp(4.0)
        assertEquals(-0.4, usual.db, 0.1, "what was quiet is over")
        play(20) { 10.0 }
        usual.turnedUp(4.0)
        usual.newProgramme("third")
        play(5) { -8.0 }
        assertEquals(0.0, usual.db, 0.2, "what was loud is over")
    }

    /** The TV may be turned up for a film that the guard has turned down, and nothing else is. */
    @Test
    fun `whoever leaves something that was turned down has the same limits at first`() {
        usual.newProgramme("film")
        gainDb = -6.0
        play(310) { 0.0 }
        assertEquals(-6.0, usual.db, 0.1)
        usual.newProgramme("news")
        gainDb = 0.0
        play(1) { 0.0 }
        assertEquals(-6.0, usual.db, 0.2)
        play(45) { 0.0 }
        assertEquals(0.0, usual.db, 0.1)
        usual.newProgramme("film")
        hear(0.0)
        assertEquals(-6.0, usual.db, 0.1, "back in the film, also before it is turned down again")
        assertEquals(0.0, usual.latelyDb, 0.1, "but its voices are normal ones then")
    }

    /** Whether the volume keys have brought that back, or the guard has done so by itself. */
    @Test
    fun `normal voices that are no longer turned down are normal at once`() {
        gainDb = -6.0
        play(300) { 0.0 }
        assertEquals(-6.0, usual.db, 0.1)
        gainDb = -2.0
        hear(0.0)
        assertEquals(-2.0, usual.db, 0.1)
        gainDb = 0.0
        hear(0.0)
        assertEquals(0.0, usual.db, 0.1)
    }

    /** Somebody turns the TV up for something that the guard still turns down, and goes straight back down. */
    @Test
    fun `whatever is given back and then taken back leaves everything as it was`() {
        gainDb = -6.0
        play(100) { 0.0 }
        val before = usual.db
        assertEquals(-2.0, before, 0.1)
        repeat(2) {
            gainDb = 0.0
            hear(0.0)
            assertEquals(0.0, usual.db, 0.1)
            gainDb = -1.0
            usual.takenBack(1.0, before)
            hear(0.0)
            assertEquals(-1.0, usual.db, 0.1)
            gainDb = -6.0
            usual.takenBack(5.0, before)
            hear(0.0)
            assertEquals(before, usual.db, 0.1)
        }
        usual.turnedUp(2.0)
        assertEquals(before - 2, usual.db, 0.1, "and with the TV louder, these voices are still quiet")
        gainDb = -7.0
        usual.takenBack(1.0, before)
        assertEquals(before - 2, usual.db, 0.1, "nobody has asked for less protection")
    }

    /** The guard turns it down further, and lets that come back afterwards. Then the voices are as loud as they were before it. */
    @Test
    fun `a loud scene leaves the limits where they were`() {
        gainDb = -4.0
        play(300) { 0.0 }
        assertEquals(-4.0, usual.db, 0.1)
        repeat(3) {
            gainDb = -12.0
            play(10) { 10.0 }
            gainDb = -4.0
            play(20) { 0.0 }
            assertEquals(-4.0, usual.db, 0.1)
        }
    }

    /** Until some seconds after it, nobody can tell that they are quiet. */
    @Test
    fun `whoever turns the TV up right after such a scene has quiet voices, also when that has come back`() {
        gainDb = -2.0
        play(200) { 0.0 }
        assertEquals(-2.0, usual.db, 0.1)
        gainDb = -10.0
        play(30) { 10.0 }
        repeat(2) { usual.turnedUp(2.0) }
        play(10) { -8.0 }
        assertEquals(-5.3, usual.db, 0.2)
        gainDb = -2.0
        play(1) { -8.0 }
        assertEquals(-5.3, usual.db, 0.2)
    }

    /** After a loud scene, the guard still turns the film down. Whoever turns the TV up then has quiet voices all the same. */
    @Test
    fun `quiet voices are still quiet when they are no longer turned down`() {
        play(200) { -6.0 }
        assertEquals(-4.0, usual.db, 0.1)
        gainDb = -8.0
        play(30) { 12.0 }
        play(20) { -6.0 }
        val before = usual.db
        assertEquals(-3.5, before, 0.1)
        gainDb = 0.0
        hear(-6.0)
        assertEquals(before, usual.db, 0.1, "they were quiet before that")
        usual.turnedUp(2.0)
        assertEquals(before - 2, usual.db, 0.1)
    }

    /** On a soundbar, the volume has to make up for the gain. The gain comes back later, when they turn the TV back down. */
    @Test
    fun `the TV was turned up for voices that the guard has turned down, and not for quiet ones`() {
        gainDb = -10.0
        play(60) { 12.0 }
        play(4) { 0.0 }
        repeat(5) {
            usual.turnedUp(2.0)
            play(1) { 0.0 }
        }
        assertEquals(UsualLoudness.LOWEST_DB, usual.db, 0.1, "until then, nothing gets louder than that")
        gainDb = 0.0
        hear(0.0)
        assertEquals(0.0, usual.db, 0.1)
    }

    /** Somebody has set it by ear another time. So it is that much louder from the start, and so would be all that is loud. */
    @Test
    fun `where the volume makes up for the gain, the limits are lower at once`() {
        gainDb = -8.0
        nowMs += 50
        usual.hear(nowMs, 0.0, gainDb, madeUpDb = 4.0)
        assertEquals(-4.0, usual.db, 0.1)
        nowMs += 50
        usual.hear(nowMs, 0.0, gainDb, madeUpDb = 4.0)
        assertEquals(-4.0, usual.db, 0.1, "and no further than that")
        nowMs += 50
        usual.hear(nowMs, 0.0, gainDb, madeUpDb = 8.0)
        assertEquals(UsualLoudness.LOWEST_DB, usual.db, 0.1)
        // They turn it down again, and then the voices come back up.
        gainDb = 0.0
        hear(0.0)
        assertEquals(0.0, usual.db, 0.1)
        // After some minutes of turning it down, the limits are as low as that already.
        gainDb = -4.0
        play(310) { 0.0 }
        nowMs += 50
        usual.hear(nowMs, 0.0, gainDb, madeUpDb = 4.0)
        assertEquals(-4.0, usual.db, 0.1)
        // These voices were loud enough to bring the limits back up. With the next app, it may make up for just as much.
        for (next in listOf({ usual.newProgramme("next") }, { usual.startOver() })) {
            repeat(6_000) {
                nowMs += 50
                usual.hear(nowMs, 4.0, gainDb, madeUpDb = 4.0)
            }
            assertEquals(0.0, usual.db, 0.1)
            next()
            nowMs += 50
            usual.hear(nowMs, 0.0, gainDb, madeUpDb = 4.0)
            assertEquals(-4.0, usual.db, 0.1)
        }
    }

    /** While it is turned down, a loud scene does not make them seem normal, and a new guard knows as much. */
    @Test
    fun `a guard that starts in the middle of a film knows all of that`() {
        usual.newProgramme("film")
        play(100) { -3.0 }
        gainDb = -8.0
        play(100) { -3.0 }
        assertEquals(-4.0, usual.db, 0.1)
        // A little more than that does not make it any louder.
        val known = usual.quietVoices
        assertTrue(known.db in usual.db - 0.5..usual.db)
        assertEquals(QuietVoices("film", known.db, -3.0), known)
        val next = UsualLoudness(known)
        assertEquals(known, next.quietVoices)
        next.newProgramme("film")
        next.hear(0, -3.0, gainDb)
        next.hear(50, -3.0, 0.0)
        assertEquals(-3.0, next.db, 0.1)
    }

    /** Whenever voices are quieter than what a new guard knows, that is written at once. */
    @Test
    fun `what a new guard has to know only changes in steps`() {
        val known = mutableSetOf<QuietVoices>()
        repeat(420 * 20) {
            hear(-6.0)
            known += usual.quietVoices
        }
        assertEquals(13, known.size)
    }

    /** The TV may still be turned up for it, so nothing else gets louder because of that. */
    @Test
    fun `of an app that is forgotten, only the limits are left`() {
        quietFilm()
        usual.forget("film")
        assertEquals(QuietVoices(null, UsualLoudness.LOWEST_DB), usual.quietVoices)
        usual.newProgramme("news")
        play(20) { 0.0 }
        assertEquals(-5.4, usual.db, 0.1)

        usual.startOver()
        quietFilm()
        usual.newProgramme("news")
        play(60) { 0.0 }
        usual.forget("film")
        assertEquals("news", usual.quietVoices.app)
        usual.newProgramme("film")
        play(5) { -8.0 }
        assertEquals(0.0, usual.db, 0.2)
    }

    @Test
    fun `it knows within seconds when normal voices are back, although it follows slowly`() {
        play(420) { -9.0 }
        assertEquals(UsualLoudness.LOWEST_DB, usual.latelyDb)
        play(30) { 0.0 }
        assertEquals(0.0, usual.latelyDb, 0.5)
        assertEquals(-5.1, usual.db, 0.1)
        play(60) { -15.0 }
        assertEquals(usual.db, usual.latelyDb, "a quiet scene")
        play(30) { 10.0 }
        assertEquals(0.0, usual.latelyDb, "loud sounds are no voices")
    }

    @Test
    fun `voices that are turned down are no normal ones`() {
        quietFilm()
        gainDb = -3.0
        play(30) { 0.0 }
        assertEquals(-3.4, usual.latelyDb, 0.2)
    }

    @Test
    fun `silence does not make it forget that normal voices are back`() {
        quietFilm()
        begin("film", 0.0)
        play(15) { 0.0 }
        assertEquals(0.0, usual.latelyDb, 0.5)
        play(5) { -60.0 }
        play(1) { -5.0 }
        assertEquals(0.0, usual.latelyDb, 0.5)
    }

    @Test
    fun `in another app, voices count as normal until it is known how loud they are`() {
        quietFilm()
        begin("news", 0.0)
        assertEquals(0.0, usual.latelyDb, 0.1)
        usual.newProgramme("film")
        play(1) { -8.0 }
        assertEquals(usual.db, usual.latelyDb, "that one is known")
        usual.newProgramme("other film")
        play(2) { -8.0 }
        assertEquals(0.0, usual.latelyDb)
        play(3) { -8.0 }
        assertEquals(usual.db, usual.latelyDb)
    }

    @Test
    fun `nothing happens when Android does not know how much louder the TV is now`() {
        play(20) { -4.0 }
        usual.turnedUp(Double.NaN)
        assertEquals(-0.4, usual.db, 0.01)
    }

    @Test
    fun `it never leaves its few decibels, whatever comes`() {
        val random = Random(1)
        repeat(100_000) {
            nowMs += random.nextLong(-1_000, 5_000)
            when (random.nextInt(20)) {
                0 -> usual.turnedUp(listOf(random.nextDouble(0.0, 60.0), Double.NaN, Double.POSITIVE_INFINITY).random(random))
                1 -> usual.newProgramme(listOf(null, "film", "news").random(random))
                2 -> usual.takenBack(random.nextDouble(0.0, 24.0), beforeDb = random.nextDouble(UsualLoudness.LOWEST_DB, 0.0))
                3 -> gainDb = listOf(0.0, random.nextDouble(-24.0, 0.0)).random(random)
                else -> usual.hear(nowMs, listOf(Double.NEGATIVE_INFINITY, -200.0, -27.9, -10.0, 0.0, 30.0).random(random), gainDb, listOf(0.0, 3.0, 24.0).random(random))
            }
            assertTrue(usual.db in UsualLoudness.LOWEST_DB..0.0, "${usual.db}")
            assertTrue(usual.latelyDb in usual.db..0.0, "${usual.latelyDb}")
        }
    }
}
