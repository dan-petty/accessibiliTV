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
    /** The TV shows a channel or an HDMI input of its own, and [app] is only the one that it does that with. */
    val isInput: Boolean = false,
    val output: String = "",
    val traits: OutputTraits? = null,
    val strength: Strength = Strength.STANDARD,
    val isAd: Boolean = false,
    val meterWorks: Boolean = false,
    /** Loudness ahead of the guard over the last three seconds, in dB relative to normal speech. */
    val loudnessDb: Double? = null,
    /** What the leveller, softening and learned sounds add up to right now, in dB. */
    val gainDb: Double = 0.0,
    /** The guard holds the volume of the TV lower than the person chose, because it cannot protect this app. */
    val volumeLowered: Boolean = false,
    /** Whether that has made anything quieter, nobody can tell. Some soundbars take no orders from an app, and surround sound may not follow. */
    val isLoweringDoubtful: Boolean = false,
    /** Android itself says that the sound of this app goes through the guard, or the sound check has shown it. */
    val isConfirmed: Boolean = false,
    /** Nothing is heard from an app whose sound came through before. It may go past the guard, or just be silent. */
    val isDoubtful: Boolean = false,
    val check: CheckStep? = null,
    /**
     * Null while the guard does not learn: the person does not want it, its meter sits behind the effect, it can only guess
     * how loud everything is, or it has failed.
     */
    val learned: Learned? = null,
) {
    /** Something plays that the guard cannot hold down. */
    val isUnprotected get() = enabled && playing && check == null && (coverage == Coverage.BYPASSED || coverage == Coverage.NOT_WORKING)
}

/** What the guard has learned about sounds that come again, such as advertisements. */
@Serializable
data class Learned(
    /** How many of them it knows. */
    val sounds: Int = 0,
    /** How often a loud moment was expected lately. Only the latest twenty count. */
    val expected: Int = 0,
    /** How often it came, and was about as loud as expected. */
    val came: Int = 0,
    /** Of how many of the sounds the guard is sure enough to turn the TV down before they are loud. With the others it only watches. */
    val trusted: Int = 0,
)
