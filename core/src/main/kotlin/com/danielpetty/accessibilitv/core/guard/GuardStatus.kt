package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.settings.Strength
import kotlinx.serialization.Serializable

/** What the guard can say about itself, for the screen. */
@Serializable
data class GuardStatus(
    val enabled: Boolean = true,
    val coverage: Coverage = Coverage.NOT_WORKING,
    val playing: Boolean = false,
    /** Package name of the app that is playing or in front. */
    val app: String? = null,
    val output: String = "",
    val traits: OutputTraits? = null,
    /** The result of the sound check for this app on this output, or null when there was none. */
    val soundCheckPassed: Boolean? = null,
    val strength: Strength = Strength.STANDARD,
    val isAd: Boolean = false,
    val meterWorks: Boolean = false,
    /** Loudness ahead of the guard over the last three seconds, in dB relative to normal speech. */
    val loudnessDb: Double? = null,
    /** What the leveller, softening and learned sounds add up to right now, in dB. */
    val gainDb: Double = 0.0,
    /** The guard holds the volume of the TV lower than the person chose, because it cannot protect this app. */
    val volumeLowered: Boolean = false,
    val check: CheckStep? = null,
)
