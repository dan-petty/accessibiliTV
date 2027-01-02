package com.danielpetty.accessibilitv.core.guard

import kotlin.math.abs
import kotlin.math.roundToInt

enum class Mood { GOOD, CARE, BAD, OFF }

/** The state of the protection in words, for the first thing on the screen. */
data class Headline(val mood: Mood, val title: String, val detail: String)

/**
 * What plays, by a name that people know. [label] has those of the apps. The one that shows a channel or an HDMI input is a part
 * of the TV, and its name would not tell anybody what this is about.
 */
fun GuardStatus?.source(label: (String?) -> String): String = if (this?.isInput == true) "A channel or HDMI input" else label(this?.app)

/**
 * Says what the guard is doing. It only claims protection while the guard itself says that it works. [status] is null
 * when the guard is silent, [switchedOn] is the switch in the settings of the TV, and [app] is the name of its [source].
 * The guard only learns of a change once it has been saved, so [isSaved] is false when that did not work.
 */
fun headline(status: GuardStatus?, switchedOn: Boolean, app: String, isSaved: Boolean = true): Headline {
    if (!switchedOn) return Headline(Mood.BAD, "The protection is not switched on", "Open \"Set-up\" to switch it on.")
    if (status == null) return Headline(Mood.CARE, "The protection is starting", "If it does not start within a minute, switch it off and on again in the accessibility settings of the TV, or restart the TV.")
    if (!isSaved && status.coverage != Coverage.NOT_WORKING) {
        return Headline(Mood.CARE, "Your last change does not count yet", "This TV cannot save it right now, perhaps because its storage is full. Removing an app that you do not need helps. This app keeps trying.")
    }
    if (!status.enabled) return Headline(Mood.OFF, "The protection is off", "Loud sounds are not held down.")
    val lowered = status.loweredInWords()?.let { " $it" }.orEmpty()
    val place = if (status.playing) "$app on ${status.output}." else "Nothing is playing right now."
    return when (status.coverage) {
        Coverage.PROTECTED -> Headline(Mood.GOOD, "Sudden loud sounds are held down", place)
        Coverage.LIMITER_ONLY -> if (status.isConfirmed) {
            Headline(Mood.GOOD, "Sudden loud sounds are held down", "$place It cannot see how loud the TV is, so what is loud all the time stays loud.")
        } else {
            Headline(
                Mood.CARE, "The protection cannot check itself",
                "It cannot see how loud the TV is. So it may miss that an app goes past it, and what is loud all the time stays loud. See step 2 in \"Set-up\".",
            )
        }
        Coverage.READY -> if (status.playing) {
            Headline(Mood.GOOD, "The protection is ready", "$app is playing, but there is nothing to hear yet.")
        } else {
            Headline(Mood.GOOD, "The protection is ready", place)
        }
        Coverage.BYPASSED -> when {
            status.isInput -> Headline(
                Mood.CARE, "Channels and HDMI inputs go past the protection",
                "On most TVs, no app can hold down the sound of channels and HDMI inputs. Look for an automatic volume in the sound settings of the TV, or for a night mode of the soundbar.$lowered",
            )
            status.isDoubtful -> Headline(Mood.CARE, "Nothing can be heard from $app", "Perhaps it is silent. Or it sends this sound past the protection, as some apps do with films.$lowered")
            else -> Headline(Mood.CARE, "$app sends its sound past the protection", "Loud sounds in this app are not held down.$lowered")
        }
        Coverage.NOT_WORKING -> Headline(Mood.BAD, "The protection is not working right now", "The TV does not accept the sound effect. This app keeps trying.$lowered")
    }
}

/**
 * Why loud sounds may get through in the app that played last, or null when nothing speaks for that. Whoever wants something
 * changed has just left that app, and by then the guard only says that nothing plays. So [last] is what it said while
 * something did, and [now] is null when it does not say anything. [app] is the name of the [source] in [last].
 */
fun troubleWithProtection(now: GuardStatus?, last: GuardStatus?, memory: GuardMemory, switchedOn: Boolean, app: String, isSaved: Boolean = true): String? {
    val status = if (now == null || last == null || now.coverage == Coverage.NOT_WORKING) {
        now
    } else {
        // The previews in the menu of an app may go through the guard when its films do not. That says nothing about an input.
        val goesPast = !last.isInput && last.app?.let { memory.goesThrough(it, last.output) } == false
        val known = if (goesPast) last.copy(coverage = Coverage.BYPASSED, isDoubtful = false) else last
        known.copy(enabled = now.enabled, volumeLowered = now.volumeLowered, isLoweringDoubtful = now.isLoweringDoubtful)
    }
    val headline = headline(status, switchedOn, app, isSaved)
    return "${headline.title}. ${headline.detail}".takeIf { headline.mood == Mood.CARE || headline.mood == Mood.BAD }
}

/** What the guard does about sound that it cannot hold down, or null when it does nothing. */
private fun GuardStatus.loweredInWords() = when {
    !volumeLowered -> null
    isLoweringDoubtful -> "The TV or soundbar was asked to turn down, but it may not do that. If it stays loud, turn it down yourself."
    else -> "The TV is turned down for now."
}

/** What to put on top of [app], the name of the [source], while it [GuardStatus.isUnprotected]. */
fun GuardStatus.warning(app: String): String {
    val what = when {
        coverage == Coverage.NOT_WORKING -> "The sound protection is not working right now."
        isInput -> "The sound of the TV's own channels and HDMI inputs goes past the protection."
        isDoubtful -> "Nothing can be heard from $app. Perhaps it sends its sound past the protection."
        else -> "$app sends its sound past the protection."
    }
    val then = loweredInWords() ?: if (isDoubtful) "Then sudden loud sounds are not held down." else "Sudden loud sounds are not held down."
    return "$what $then"
}

/** How well the guard knows the sounds that come again. It says nothing about them while it cannot learn. */
fun Learned?.inWords(): String {
    if (this == null) return "Right now it cannot learn any."
    if (sounds == 0) return "It knows none so far."
    val known = "It knows $sounds so far"
    return when {
        trusted == sounds -> "$known, and was right $came of the last $expected times."
        trusted > 0 -> "$known, and was right $came of the last $expected times. For now it only acts on $trusted of them, where it was right three times in a row."
        expected == 0 -> "$known, and does nothing before it has been right a few times."
        else -> "$known, and was right $came of $expected times. It does nothing before it is right more often."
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
