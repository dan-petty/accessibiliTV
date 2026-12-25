package com.danielpetty.accessibilitv.core.link

import com.danielpetty.accessibilitv.core.guard.CheckStep
import com.danielpetty.accessibilitv.core.guard.Coverage
import com.danielpetty.accessibilitv.core.guard.GuardStatus
import com.danielpetty.accessibilitv.core.guard.Learned
import com.danielpetty.accessibilitv.core.guard.LoudMoment
import com.danielpetty.accessibilitv.core.guard.LoweredVolume
import com.danielpetty.accessibilitv.core.guard.OutputTraits
import com.danielpetty.accessibilitv.core.settings.Subtitles
import com.danielpetty.accessibilitv.core.subtitle.CaptionFrame
import com.danielpetty.accessibilitv.core.subtitle.CaptionLine
import kotlin.test.Test
import kotlin.test.assertEquals

class MessagesTest {
    @Test
    fun `messages arrive as they were sent`() {
        val toGuard = listOf(
            ToGuard.CheckSound("com.example"),
            ToGuard.ShowSubtitles(CaptionFrame(listOf(CaptionLine("Where is", "she"), CaptionLine("[door slams]", isSound = true))), Subtitles(atTop = true)),
            ToGuard.ShowNotice("Subtitles are waiting."),
            ToGuard.HasAdBreaks("com.example", null),
            ToGuard.ForgetApp("com.example"),
            ToGuard.TakeOver(mapOf("HDMI" to LoweredVolume(15, 12))),
        )
        assertEquals(toGuard, toGuard.map { ToGuard.decode(it.encode()) })
        val status = GuardStatus(coverage = Coverage.PROTECTED, app = "com.example", traits = OutputTraits(heard = true), loudnessDb = -3.5, check = CheckStep.ASK, learned = Learned(7, 5, 4, 3))
        val fromGuard = listOf(FromGuard.Status(status), FromGuard.Loud(LoudMoment(12, "com.example", true, 14.0, 2.5, 800, "siren", expected = true)), FromGuard.TookOver, FromGuard.Goodbye)
        assertEquals(fromGuard, fromGuard.map { FromGuard.decode(it.encode()) })
    }
}
