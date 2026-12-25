package com.danielpetty.accessibilitv.storage

import com.danielpetty.accessibilitv.core.guard.GuardLoss
import com.danielpetty.accessibilitv.core.guard.LoweredVolume
import com.danielpetty.accessibilitv.core.subtitle.CaptionRevival
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeptNoteTest {
    private val file = AppFiles(RuntimeEnvironment.getApplication()).keeperNote

    @Test
    fun `what was tried and asked no longer counts once the TV has started again`() {
        val lasting = KeeperNote(guardWanted = true, turnedDown = mapOf("HDMI" to LoweredVolume(from = 10, to = 6)), start = 7)
        val before = lasting.copy(loss = GuardLoss(tries = 3, triedAtMs = 80_000, timesTold = 1), askedForSound = CaptionRevival.Asked(times = 2))
        file.write(before)
        assertEquals(before, KeptNote(file, start = 7).read())
        assertEquals(lasting.copy(start = 8), KeptNote(file, start = 8).read())
    }
}
