package com.danielpetty.accessibilitv.listening

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModelTest {
    @Test
    fun `the app brings the model that understands speech`() {
        // Some published versions of it are empty, and nothing but this would tell.
        val assets = RuntimeEnvironment.getApplication().assets
        assertTrue(assets.open("${VoskRecogniser.MODEL}/uuid").use { it.read() } >= 0)
        assertTrue(assets.open("${VoskRecogniser.MODEL}/am/final.mdl").use { it.readBytes().size } > 5_000_000)
    }
}
