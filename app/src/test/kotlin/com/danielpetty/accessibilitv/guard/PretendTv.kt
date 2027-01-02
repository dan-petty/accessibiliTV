package com.danielpetty.accessibilitv.guard

import com.danielpetty.accessibilitv.core.guard.EffectSetting
import com.danielpetty.accessibilitv.core.guard.OpenInput
import com.danielpetty.accessibilitv.core.guard.PathWatch
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * Stand-ins for a TV on which the protection works, but nothing comes through it. Robolectric knows no such effect, and on real
 * TVs only Android can say what they show. To use them, a test needs `instrumentedPackages` with the package of the guard.
 */
@Implements(AndroidEffect::class)
class WorkingEffect {
    @Implementation
    fun build(setting: EffectSetting) = true

    @Implementation
    fun apply(setting: EffectSetting) = true

    @Implementation
    fun answers() = true
}

@Implements(AndroidMeter::class)
class SilentMeter {
    @Implementation
    fun build() = true

    @Implementation
    fun levelDb(): Double? = PathWatch.ZERO_DB

    @Implementation
    fun getPeakDb() = PathWatch.ZERO_DB

    @Implementation
    fun snapshot(samples: ByteArray): Double? = null
}

@Implements(AndroidInputReport::class)
class PretendInputs {
    @Implementation
    fun ask(answer: (List<OpenInput>?) -> Unit) = answer(open)

    companion object {
        /** What the TV shows. */
        var open = emptyList<OpenInput>()
    }
}
