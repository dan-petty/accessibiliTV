package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.ads.AdPattern
import kotlinx.serialization.Serializable

/** What the guard has found out about this TV and its apps. It holds no sound and nothing that was said. */
@Serializable
data class GuardMemory(
    /** The gain that suited each app last time, in dB, by package name. */
    val gains: Map<String, Double> = emptyMap(),
    /** Apps for which that gain comes from somebody who has set the volume by ear, see [Leveller.isByEar]. */
    val setByEar: Set<String> = emptySet(),
    /** How each output behaves, by [TvState.output]. */
    val outputs: Map<String, OutputTraits> = emptyMap(),
    /** Outputs that have set their volume themselves at one time, and left it to Android at another. They may do either next time. */
    val changing: Set<String> = emptySet(),
    /** Results of the sound check: true when the sound of an app, or of an input that it shows, went off on an output. See [checkKey]. */
    val soundChecks: Map<String, Boolean> = emptyMap(),
    /** What Android says about the same: false when sound of the app went past the guard. */
    val paths: Map<String, Boolean> = emptyMap(),
    val adPatterns: Map<String, AdPattern> = emptyMap(),
    /** Where the guard holds the volume of the TV down right now, by [TvState.device], so that a restart can bring it back. */
    val loweredVolumes: Map<String, LoweredVolume> = emptyMap(),
    /** Where the volume is higher than it has to be, and the guard makes up for that right now, by [TvState.device]. */
    val held: Map<String, HeldVolume> = emptyMap(),
    /**
     * Where it could not do that, so that the volume still makes up for the low gain of an app, or has done so when somebody has
     * set it by ear. By [checkKey] of the app and [TvState.device]. On other outputs, the app goes by its own of the [gains].
     */
    val madeUp: Map<String, HeldVolume> = emptyMap(),
    val quietVoices: QuietVoices = QuietVoices(),
    /**
     * Outputs that somebody has set by ear, or has listened to for a while, when the guard could only guess where their volume
     * is applied, by [TvState.output]. If the guess is wrong, everything was turned down twice.
     */
    val chosenByEar: Set<String> = emptySet(),
    /**
     * By how many dB the guard still turns outputs down for nothing, by [TvState.output], where that has to come back slowly.
     * Otherwise all of it would come back at once with the next film, once the guard has started again.
     */
    val comesBack: Map<String, Double> = emptyMap(),
) {
    /**
     * Whether the sound of [app] goes through the guard on [output], or that of the channels and HDMI inputs that it shows. Null
     * when nobody knows. One bad sign is enough for a no.
     */
    fun goesThrough(app: String, output: String, isInput: Boolean = false): Boolean? {
        val signs = checkKey(app, output, isInput).let { listOfNotNull(soundChecks[it], paths[it]) }
        return if (signs.isEmpty()) null else signs.all { it }
    }

    fun without(app: String) = copy(
        gains = gains - app,
        setByEar = setByEar - app,
        madeUp = madeUp.filterKeys { !it.startsWith("$app@") },
        // The TV may still be turned up for them.
        quietVoices = if (quietVoices.app == app) quietVoices.copy(app = null) else quietVoices,
        soundChecks = soundChecks.filterKeys { !it.startsWith("$app@") },
        paths = paths.filterKeys { !it.startsWith("$app@") },
        adPatterns = adPatterns - app,
    )

    /** The numbers of the volume on this [device] no longer say how loud it is. So all apps stay there as somebody has set them, whatever the number. */
    fun withoutNumbers(device: String) = copy(madeUp = madeUp.mapValues { (key, note) -> if (key.endsWith("@$device")) note.copy(step = 1) else note })

    companion object {
        /** The channels and HDMI inputs of the TV have a name of their own. Their sound takes another way than what the app that shows them plays itself. */
        fun checkKey(app: String?, output: String, isInput: Boolean = false) = if (isInput) "$app@input@$output" else "$app@$output"
    }
}
