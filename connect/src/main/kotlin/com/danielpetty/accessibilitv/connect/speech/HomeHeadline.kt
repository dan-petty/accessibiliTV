package com.danielpetty.accessibilitv.connect.speech

import com.danielpetty.accessibilitv.core.guard.Headline
import com.danielpetty.accessibilitv.core.guard.Mood
import com.danielpetty.accessibilitv.core.settings.Hub
import com.danielpetty.accessibilitv.core.settings.SpeechServer
import com.danielpetty.accessibilitv.core.subtitle.SpeechState
import kotlin.math.roundToInt

/**
 * Says how the computer in the home does as a listener. [now] is what it says about itself while it makes subtitles, and
 * [check] is what came out when it was last tried. Null stands for nothing yet.
 */
fun homeHeadline(hub: Hub, now: SpeechState?, check: SpeechCheck?): Headline = when {
    !hub.configured -> Headline(Mood.OFF, "No computer is connected", "Subtitles come from the TV itself, and nobody says what a loud sound was.")
    now != null -> when (now) {
        SpeechState.CONNECTING -> Headline(Mood.CARE, "Connecting", "To ${hub.host}.")
        SpeechState.LISTENING -> Headline(Mood.GOOD, "The computer is listening", "It makes the subtitles right now.")
        SpeechState.BEHIND -> Headline(Mood.CARE, "The computer falls behind", "It is too slow right now, so some words are missing.")
        else -> now.asTrouble(hub)
    }
    check == null -> Headline(Mood.CARE, "One moment", "The TV plays a recorded speech to the computer, to see what it understands.")
    check.state != SpeechState.LISTENING -> check.state.asTrouble(hub)
    check.words.isBlank() -> Headline(Mood.BAD, "The computer understands nothing", "It answers, but no word of a recorded speech came back.")
    check.timesLive < hub.speechServer.fastEnough ->
        Headline(Mood.CARE, "The computer is too slow", "Subtitles would fall behind. A smaller model or a graphics card helps.")
    else -> Headline(Mood.GOOD, "The computer is ready", "Of a recorded speech it understood: \u201C${check.words}\u201D")
}

private fun SpeechState.asTrouble(hub: Hub): Headline = when (this) {
    SpeechState.KEY_REFUSED -> Headline(Mood.BAD, "The computer does not accept the password", "Change the connection to enter it again.")
    SpeechState.NOT_USABLE -> Headline(Mood.BAD, "The computer cannot make subtitles", "At port ${hub.speechPort}, something else answers than what is chosen below.")
    else -> Headline(Mood.BAD, "The computer does not answer", "Is it switched on? The TV looks for it at ${hub.host}, port ${hub.speechPort}.")
}

/** How fast the computer was, in words. Null when it has not understood anything. */
fun SpeechCheck.speed(): String? {
    if (state != SpeechState.LISTENING || words.isBlank()) return null
    return if (timesLive < 2) "It is about as fast as people speak." else "It is about ${timesLive.roundToInt()} times as fast as people speak."
}

/** A computer that is only just faster than live never catches up after a busy moment. Whisper looks faster in this test than it is. */
private val SpeechServer.fastEnough: Double
    get() = when (this) {
        SpeechServer.NEMO_SPEECH -> 1.5
        SpeechServer.WHISPER_LIVE_KIT -> 3.0
    }
