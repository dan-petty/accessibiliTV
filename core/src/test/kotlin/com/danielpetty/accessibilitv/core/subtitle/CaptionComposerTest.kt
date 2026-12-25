package com.danielpetty.accessibilitv.core.subtitle

import com.danielpetty.accessibilitv.core.settings.CaptionPace.CALM
import com.danielpetty.accessibilitv.core.settings.CaptionPace.LIVE
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CaptionComposerTest {
    private fun CaptionFrame.shown() = lines.map { listOf(it.text, it.tentative).filter(String::isNotEmpty).joinToString(" ~") }

    @Test
    fun `words are firm once two reports agree and faint until then`() {
        val composer = CaptionComposer(LIVE)
        composer.heard("where are", 0)
        assertEquals(listOf(CaptionLine("", tentative = "where are")), composer.frame(0).lines)
        composer.heard("where are you", 200)
        assertEquals(listOf("where are ~you"), composer.frame(200).shown())
        composer.finished("Where are you?", 400)
        assertEquals(listOf("where are you?"), composer.frame(400).shown(), "case is not worth redrawing")
    }

    @Test
    fun `an engine that only ever adds words is trusted at once`() {
        val composer = CaptionComposer(LIVE, engineRevises = false)
        composer.heard("Get down", 0)
        assertEquals(listOf(CaptionLine("Get down")), composer.frame(0).lines)
    }

    @Test
    fun `a full line rolls up and its breaks never move`() {
        val composer = CaptionComposer(LIVE, CaptionRules(maxChars = 20), engineRevises = false)
        composer.heard("one two three four five six", 0)
        assertEquals(listOf("one two three four", "five six"), composer.frame(0).shown())
        composer.heard("one two three four five six seven eight nine ten", 300)
        assertEquals(listOf("five six seven eight", "nine ten"), composer.frame(300).shown())
    }

    @Test
    fun `a recogniser that changes its mind does not repeat or drop words`() {
        val composer = CaptionComposer(LIVE)
        composer.heard("I need a boat", 0)
        composer.heard("I need a boat now", 100)
        composer.finished("I really need a boat now, please", 200)
        assertEquals(listOf("I need a boat now, please"), composer.frame(200).shown())
    }

    @Test
    fun `the screen is cleared after a pause and starts afresh`() {
        val composer = CaptionComposer(LIVE, engineRevises = false)
        composer.finished("Goodbye.", 0)
        assertEquals(listOf("Goodbye."), composer.frame(4_000).shown())
        assertTrue(composer.frame(4_001).isEmpty)
        composer.heard("Hello", 9_000)
        assertEquals(listOf("Hello"), composer.frame(9_000).shown())
    }

    /** The rule readers care about most: nothing that was shown firmly ever changes, whatever the recogniser does. */
    @Test
    fun `firm text only ever grows or scrolls away`() {
        val vocabulary = "the a door opened slowly and nobody was there except her brother who laughed Loudly, again.".split(" ")
        repeat(300) { seed ->
            val random = Random(seed)
            val composer = CaptionComposer(LIVE, CaptionRules(maxChars = 24))
            var before = emptyList<String>()
            var now = 0L
            repeat(4) {
                var heard = emptyList<String>()
                repeat(12) {
                    // Add words, and now and then change some that were already reported.
                    heard = heard.map { w -> if (random.nextInt(10) == 0) vocabulary.random(random) else w } + List(random.nextInt(3)) { vocabulary.random(random) }
                    now += random.nextLong(50, 400)
                    composer.heard(heard.joinToString(" "), now)
                    before = checkGrowth(before, composer.frame(now).lines.map { it.text }, seed)
                }
                now += random.nextLong(50, 400)
                composer.finished(heard.joinToString(" "), now)
                before = checkGrowth(before, composer.frame(now).lines.map { it.text }, seed)
            }
        }
    }

    private fun checkGrowth(before: List<String>, after: List<String>, seed: Int): List<String> {
        val firm = after.filter { it.isNotEmpty() }
        if (before.isEmpty()) return firm
        val whole = before.joinToString("\n")
        val candidates = before.indices.map { before.drop(it).joinToString("\n") } + ""
        assertTrue(candidates.any { firm.joinToString("\n").startsWith(it) }, "seed $seed\nbefore:\n$whole\nafter:\n${firm.joinToString("\n")}")
        firm.forEach { assertTrue(it.length <= 24, it) }
        return firm
    }

    @Test
    fun `calm subtitles show nothing until a phrase is complete, and then all of it`() {
        val composer = CaptionComposer(CALM)
        composer.heard("We have to leave", 0)
        composer.heard("We have to leave before the storm", 500)
        assertTrue(composer.frame(500).isEmpty)
        composer.finished("We have to leave before the storm gets here.", 1_000)
        assertEquals(listOf("We have to leave", "before the storm gets here."), composer.frame(1_000).shown())
    }

    @Test
    fun `calm subtitles use a repair that arrives in time and do not wait for a late one`() {
        val composer = CaptionComposer(CALM, expectRepairs = true)
        val first = composer.finished("Captain Pick card is here.", 0)
        assertTrue(composer.frame(100).isEmpty)
        composer.repaired(first, "Captain Picard is here.")
        assertEquals(listOf("Captain Picard is here."), composer.frame(600).shown())
        val second = composer.finished("Make it sew.", 5_000)
        assertEquals(listOf("Make it sew."), composer.frame(6_500).shown())
        composer.repaired(second, "Make it so.")
        assertEquals(listOf("Make it sew."), composer.frame(6_600).shown(), "text on screen stays as it is")
    }

    @Test
    fun `calm subtitles catch up when speech runs ahead, and still show every phrase`() {
        val composer = CaptionComposer(CALM)
        val phrases = List(12) { "This is phrase number ${it + 1} of a very fast speaker." }
        phrases.forEachIndexed { i, text -> composer.finished(text, i * 1_000L) }
        val seen = LinkedHashSet<String>()
        var shownSince = 0L
        var last = ""
        for (now in 0..60_000L step 50) {
            val text = composer.frame(now).shown().joinToString(" ")
            if (text != last) {
                if (last.isNotEmpty()) assertTrue(now - shownSince >= 833, "$last was shown for ${now - shownSince} ms")
                last = text
                shownSince = now
            }
            if (text.isNotEmpty()) seen += text
        }
        assertEquals(phrases, seen.toList())
    }

    @Test
    fun `a sound is described only where speech leaves room`() {
        val composer = CaptionComposer(LIVE, CaptionRules(maxChars = 20), engineRevises = false)
        composer.sound("Door slams", 0)
        assertEquals(listOf(CaptionLine("[door slams]", isSound = true)), composer.frame(0).lines)
        composer.heard("run", 100)
        assertEquals(2, composer.frame(100).lines.size)
        composer.heard("run run run run run run run", 200)
        assertTrue(composer.frame(200).lines.none { it.isSound })
        assertTrue(composer.frame(2_600).lines.none { it.isSound }, "a description goes away by itself")
    }

    @Test
    fun `a description waits for a pause, and then takes the place of the older line`() {
        val composer = CaptionComposer(LIVE, CaptionRules(maxChars = 20), engineRevises = false)
        val words = listOf("Somebody has to go", "out there and look")
        composer.heard(words.joinToString(" "), 0)
        composer.sound("siren", 500, showBy = 3_000)
        for (now in 500L until 1_500 step 100) assertEquals(words, composer.frame(now).shown(), "after $now ms")
        for (now in 1_500L until 4_000 step 100) assertEquals(listOf(words[1], "[siren]"), composer.frame(now).shown(), "after $now ms")
        assertEquals(words, composer.frame(4_000).shown())
        assertEquals(emptyList(), composer.frame(4_100).shown())
    }

    /** It would look as if there had been a second siren. */
    @Test
    fun `a description comes back after somebody has spoken, unless there was time to read it before`() {
        for ((spokenMs, comesBack) in listOf(2_400L to true, 2_500L to false)) {
            val composer = CaptionComposer(LIVE, CaptionRules(maxChars = 20), engineRevises = false)
            composer.heard("Somebody has to go out there and look", 0)
            composer.sound("siren", 500, showBy = 10_000)
            fun isDescribed(nowMs: Long) = composer.frame(nowMs).lines.any { it.isSound }
            assertEquals((0L until spokenMs step 100).associateWith { it >= 1_500 }, (0L until spokenMs step 100).associateWith(::isDescribed))
            composer.heard("Somebody has to go out there and look, right now", spokenMs)
            assertEquals(comesBack, (spokenMs..10_000 step 100).any(::isDescribed), "somebody speaks after $spokenMs ms")
        }
    }

    @Test
    fun `a description that comes too late for its sound is not shown`() {
        val composer = CaptionComposer(LIVE, CaptionRules(maxChars = 20), engineRevises = false)
        composer.heard("Somebody has to go out there and look", 0)
        composer.sound("siren", 100, showBy = 1_400)
        for (now in 100L..10_000 step 100) assertTrue(composer.frame(now).lines.none { it.isSound }, "after $now ms")
        composer.sound("applause", 10_100)
        assertEquals(listOf("[applause]"), composer.frame(10_100).shown())
    }

    @Test
    fun `calm subtitles can be read before a description takes a line of theirs`() {
        val composer = CaptionComposer(CALM, CaptionRules(maxChars = 20))
        // At fifteen characters a second, this takes 2.4 seconds.
        composer.finished("Somebody has to go out there and look", 0)
        composer.sound("siren", 0, showBy = 4_000)
        val sees = (0L..3_000 step 100).associateWith { composer.frame(it).shown() }
        assertEquals(listOf("Somebody has to go", "out there and look"), sees[2_300])
        assertEquals(listOf("out there and look", "[siren]"), sees[2_400])
    }
}
