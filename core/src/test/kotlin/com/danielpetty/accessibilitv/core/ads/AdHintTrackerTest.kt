package com.danielpetty.accessibilitv.core.ads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdHintTrackerTest {
    private val prime = "com.amazon.amazonvideo.livingroom"
    private val youtube = "com.google.android.youtube.tv"
    private val other = "com.example"
    private val film = 5_400_000L

    private fun playing(app: String, canSeek: Boolean, durationMs: Long? = film, speed: Float = 1f, marked: Boolean = false) =
        SessionSnapshot(app, PlayState.PLAYING, canSeek, speed, durationMs, marked)

    @Test
    fun `Prime Video is recognised before the first advert starts`() {
        val tracker = AdHintTracker()
        val waiting = SessionSnapshot(prime, PlayState.PAUSED, canSeek = false, speed = 0f, durationMs = film, markedAsAd = false)
        assertTrue(tracker.onSession(waiting, 0).isAd, "seeking goes away about a second before the advert is heard")
        assertTrue(tracker.onSession(playing(prime, canSeek = false, speed = 0f), 1_300).isAd)
        assertEquals(AdBelief.PROGRAMME, tracker.onSession(playing(prime, canSeek = true), 96_800).belief)
    }

    @Test
    fun `an app that marks its adverts is believed at once`() {
        val tracker = AdHintTracker()
        assertEquals(AdHint(AdBelief.AD, other, AdSign.MARKED), tracker.onSession(playing(other, canSeek = true, marked = true), 0))
    }

    @Test
    fun `YouTube is recognised even when it starts with an advert`() {
        val tracker = AdHintTracker()
        assertTrue(tracker.onSession(playing(youtube, canSeek = false, durationMs = 15_000), 0).isAd)
        assertEquals(AdBelief.PROGRAMME, tracker.onSession(playing(youtube, canSeek = true), 15_000).belief)
    }

    @Test
    fun `the seek rule stays off for an unproven app and switches on after two breaks on this TV`() {
        val learned = mutableListOf<AdPattern>()
        val tracker = AdHintTracker { _, pattern -> learned += pattern }
        tracker.onSession(playing(other, canSeek = true), 0)
        assertEquals(AdBelief.UNKNOWN, tracker.onSession(playing(other, canSeek = false), 60_000).belief)
        tracker.onSession(playing(other, canSeek = true), 75_000)
        assertEquals(AdBelief.UNKNOWN, tracker.onSession(playing(other, canSeek = false), 300_000).belief)
        tracker.onSession(playing(other, canSeek = true), 330_000)
        assertEquals(listOf(1, 2), learned.map { it.breaksSeen })
        assertTrue(tracker.onSession(playing(other, canSeek = false), 600_000).isAd)
    }

    @Test
    fun `a live stream is never taken for an advert`() {
        val tracker = AdHintTracker(mapOf(other to AdPattern(confirmed = true)))
        for (app in listOf(youtube, other)) assertFalse(tracker.onSession(playing(app, canSeek = false, durationMs = null), 0).isAd)
    }

    @Test
    fun `switching to another video does not count as a break`() {
        val tracker = AdHintTracker()
        tracker.onSession(playing(youtube, canSeek = true, durationMs = 100_000), 0)
        tracker.onSession(playing(youtube, canSeek = false, durationMs = null), 10_000)
        tracker.onSession(playing(youtube, canSeek = true, durationMs = 200_000), 30_000)
        assertEquals(0, tracker.patternOf(youtube).breaksSeen)
    }

    @Test
    fun `the person's answer wins over what was observed`() {
        val tracker = AdHintTracker(mapOf(youtube to AdPattern(breaksSeen = 9)))
        tracker.confirm(youtube, hasAdBreaks = false)
        tracker.onSession(playing(youtube, canSeek = true), 0)
        assertFalse(tracker.onSession(playing(youtube, canSeek = false), 1_000).isAd)
    }

    @Test
    fun `a gap between two adverts does not end the break`() {
        val tracker = AdHintTracker()
        tracker.onSession(playing(prime, canSeek = false), 0)
        val buffering = SessionSnapshot(prime, PlayState.BUFFERING, canSeek = true, speed = 0f, durationMs = null, markedAsAd = false)
        assertTrue(tracker.onSession(buffering, 15_000).isAd)
        assertTrue(tracker.onSessionGone(prime, 15_500).isAd)
        assertTrue(tracker.hint(15_500 + AdHintTracker.LINGER_MS).isAd)
        assertFalse(tracker.hint(15_501 + AdHintTracker.LINGER_MS).isAd)
    }

    @Test
    fun `no hint lasts longer than the longest plausible break`() {
        val tracker = AdHintTracker()
        tracker.onSession(playing(prime, canSeek = false), 0)
        assertTrue(tracker.hint(AdHintTracker.LONGEST_BREAK_MS).isAd)
        assertFalse(tracker.hint(AdHintTracker.LONGEST_BREAK_MS + 1).isAd)
        assertFalse(tracker.onSession(playing(prime, canSeek = false), AdHintTracker.LONGEST_BREAK_MS + 2).isAd)
    }

    @Test
    fun `apps that show nothing stay unknown`() {
        val tracker = AdHintTracker()
        for (app in listOf("com.netflix.ninja", "com.tubitv", "tv.pluto.android")) {
            tracker.onSession(playing(app, canSeek = true), 0)
            assertEquals(AdBelief.UNKNOWN, tracker.onSession(playing(app, canSeek = false, speed = 0f), 1_000).belief)
        }
    }

    @Test
    fun `the hint follows the app that is playing`() {
        val tracker = AdHintTracker()
        tracker.onSession(playing(prime, canSeek = false), 0)
        val paused = SessionSnapshot(youtube, PlayState.PAUSED, true, 0f, film, false)
        assertEquals(prime, tracker.onSession(paused, 10).app)
        assertEquals(youtube, tracker.onSession(playing(youtube, canSeek = true), 20).app)
    }
}
