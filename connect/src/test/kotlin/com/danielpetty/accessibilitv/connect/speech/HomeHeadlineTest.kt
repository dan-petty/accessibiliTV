package com.danielpetty.accessibilitv.connect.speech

import com.danielpetty.accessibilitv.core.guard.Mood
import com.danielpetty.accessibilitv.core.settings.Hub
import com.danielpetty.accessibilitv.core.settings.SpeechServer
import com.danielpetty.accessibilitv.core.subtitle.SpeechState
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HomeHeadlineTest {
    private val hub = Hub(host = "192.168.1.20", speechPort = 8090)
    private val good = SpeechCheck(SpeechState.LISTENING, "Ask not", timesLive = 14.2)

    @Test
    fun `nothing is tried before a computer is connected`() {
        assertEquals(Mood.OFF, homeHeadline(Hub(), now = null, check = null).mood)
        assertEquals("One moment", homeHeadline(hub, now = null, check = null).title)
    }

    @Test
    fun `it is ready only when it understands and is fast enough`() {
        val ready = homeHeadline(hub, now = null, good)
        assertEquals(Mood.GOOD, ready.mood)
        assertContains(ready.detail, "Ask not")
        assertEquals("It is about 14 times as fast as people speak.", good.speed())
        assertEquals(Mood.BAD, homeHeadline(hub, now = null, good.copy(words = " ")).mood)

        val quick = good.copy(timesLive = 3.5)
        assertEquals(Mood.GOOD, homeHeadline(hub, now = null, quick).mood)
        assertEquals(Mood.CARE, homeHeadline(hub.copy(speechServer = SpeechServer.WHISPER_LIVE_KIT), now = null, quick).mood)
        assertEquals(Mood.CARE, homeHeadline(hub, now = null, good.copy(timesLive = 1.2)).mood)
    }

    @Test
    fun `what is wrong can be put right`() {
        fun detail(state: SpeechState) = homeHeadline(hub, now = null, SpeechCheck(state, "", 0.0)).also { assertEquals(Mood.BAD, it.mood) }.detail
        assertContains(detail(SpeechState.NOT_REACHABLE), "192.168.1.20, port 8090")
        assertContains(detail(SpeechState.NOT_USABLE), "port 8090")
        assertContains(detail(SpeechState.KEY_REFUSED), "enter it again")
        assertNull(SpeechCheck(SpeechState.NOT_REACHABLE, "", 0.0).speed())
    }

    @Test
    fun `while it makes subtitles, that counts and not an earlier test`() {
        assertEquals("The computer is listening", homeHeadline(hub, SpeechState.LISTENING, SpeechCheck(SpeechState.NOT_REACHABLE, "", 0.0)).title)
        assertEquals("The computer does not answer", homeHeadline(hub, SpeechState.NOT_REACHABLE, good).title)
        assertEquals(Mood.CARE, homeHeadline(hub, SpeechState.BEHIND, good).mood)
    }
}
