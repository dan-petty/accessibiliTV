package com.danielpetty.accessibilitv.core.guard

import kotlin.math.abs
import kotlin.math.roundToInt

enum class Mood { GOOD, CARE, BAD, OFF }

/** The state of the protection in words, for the first thing on the screen. */
data class Headline(val mood: Mood, val title: String, val detail: String)

/**
 * Says what the guard is doing. It only claims protection while the guard itself says that it works. [status] is null
 * when the guard is silent, [switchedOn] is the switch in the settings of the TV, and [app] is the name that people know.
 */
fun headline(status: GuardStatus?, switchedOn: Boolean, app: String): Headline {
    if (!switchedOn) return Headline(Mood.BAD, "The protection is not switched on", "Open \"Set-up\" to switch it on.")
    if (status == null) return Headline(Mood.CARE, "The protection is starting", "If it does not start within a minute, switch it off and on again in the accessibility settings of the TV.")
    if (!status.enabled) return Headline(Mood.OFF, "The protection is off", "Loud sounds are not held down.")
    val lowered = if (status.volumeLowered) " The TV is turned down for now." else ""
    val place = if (status.playing) "$app on ${status.output}." else "Nothing is playing right now."
    return when (status.coverage) {
        Coverage.PROTECTED -> Headline(Mood.GOOD, "Sudden loud sounds are held down", place)
        Coverage.LIMITER_ONLY -> Headline(Mood.GOOD, "Sudden loud sounds are held down", "$place The loudness cannot be measured, so programmes that are loud all the time stay loud.")
        Coverage.READY -> if (status.playing) {
            Headline(Mood.GOOD, "The protection is ready", "$app is playing, but there is nothing to hear yet.")
        } else {
            Headline(Mood.GOOD, "The protection is ready", place)
        }
        Coverage.BYPASSED -> Headline(Mood.CARE, "$app sends its sound past the protection", "Loud sounds in this app are not held down.$lowered")
        Coverage.NOT_WORKING -> Headline(Mood.BAD, "The protection is not working right now", "The TV does not accept the sound effect. This app keeps trying.$lowered")
    }
}

/** What the protection makes of the sound right now, or null when it does not get hold of it. */
fun GuardStatus.loudnessInWords(): String? {
    val loudness = loudnessDb ?: return null
    if (!playing || !enabled || coverage != Coverage.PROTECTED) return null
    val level = loudness.roundToInt()
    val now = when {
        level > 1 -> "$level dB louder than normal speech"
        level < -20 -> "Almost silent"
        level < -1 -> "${-level} dB quieter than normal speech"
        else -> "As loud as normal speech"
    }
    val gain = gainDb.roundToInt()
    return when {
        abs(gain) < 1 -> now
        gain < 0 -> "$now, turned down by ${-gain} dB"
        else -> "$now, turned up by $gain dB"
    }
}
