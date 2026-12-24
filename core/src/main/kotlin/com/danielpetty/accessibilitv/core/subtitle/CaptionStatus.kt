package com.danielpetty.accessibilitv.core.subtitle

import com.danielpetty.accessibilitv.core.assistant.Trouble
import com.danielpetty.accessibilitv.core.guard.Headline
import com.danielpetty.accessibilitv.core.guard.Mood
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.Subtitles

/** Who turns speech into words. */
enum class Listener { TV, HOME }

/** What the subtitles are doing. */
data class CaptionStatus(
    /** The app hears what other apps play. */
    val isRunning: Boolean = false,
    /** Android was asked for the sound of other apps and has said no. */
    val wasRefused: Boolean = false,
    /** Android has said yes, and yet no sound came or it stopped for good. */
    val isWithoutSound: Boolean = false,
    val listener: Listener = Listener.TV,
    /** What [listener] says about itself. */
    val speech: SpeechState = SpeechState.CONNECTING,
    /** Why the computer in the home does not listen, while the TV does it instead. */
    val homeTrouble: SpeechState? = null,
    /** Package name of the app that keeps its sound to itself. */
    val blockedApp: String? = null,
    /** Why nobody repairs or translates at the moment. */
    val careTrouble: Trouble? = null,
)

/** What the computer in the home says about itself, or null while nobody has asked it to listen. */
val CaptionStatus.homeSpeech: SpeechState? get() = if (listener == Listener.HOME) speech else homeTrouble

/** The TV itself understands only this language. */
fun Subtitles.tvUnderstands(): Boolean = speechLanguage.substringBefore('-').lowercase() == "en"

/** The state of the subtitles in words. [app] gives the name that people know for a package. */
fun captionHeadline(status: CaptionStatus, subtitles: Subtitles, guardRuns: Boolean, app: (String) -> String): Headline {
    if (!subtitles.enabled) {
        return if (status.wasRefused) {
            Headline(Mood.CARE, "The TV did not allow subtitles", "They need the sound of other apps. If the TV did not ask you, a computer can allow it: see \"Set-up\".")
        } else {
            Headline(Mood.OFF, "Subtitles are off", "Switched on, they show what is said in other apps.")
        }
    }
    if (!guardRuns) return Headline(Mood.BAD, "Subtitles need the protection", "It draws them on the screen. Open \"Set-up\" to switch it on.")
    if (status.isWithoutSound) return Headline(Mood.BAD, "This TV does not hand out any sound", "Android has agreed, but the sound of other apps does not arrive. Restarting the TV may help.")
    if (!status.isRunning) return Headline(Mood.CARE, "Subtitles need your permission again", "Android asks for it each time after a restart of the TV.")
    status.blockedApp?.let {
        return Headline(Mood.CARE, "${app(it)} keeps its sound to itself", "Android hands out silence instead, so there are no subtitles for this app.")
    }
    val home = status.listener == Listener.HOME
    return when (status.speech) {
        SpeechState.CONNECTING ->
            if (home) Headline(Mood.CARE, "Connecting", "To the computer in your home.") else Headline(Mood.CARE, "Getting ready", "The TV loads what it needs to understand speech.")
        SpeechState.LISTENING -> when {
            home -> Headline(Mood.GOOD, "Subtitles are on", "The computer in your home listens.")
            status.homeTrouble != null -> Headline(Mood.CARE, "Subtitles come from the TV itself", "${status.homeTrouble.inWords()} The TV misses more words.")
            else -> Headline(Mood.GOOD, "Subtitles are on", "The TV itself listens. It gives the gist and misses words, above all under music and noise.")
        }
        SpeechState.BEHIND -> Headline(Mood.CARE, "Falling behind", if (home) "The computer in your home is too slow right now." else "The TV is too slow right now, so some words are missing.")
        SpeechState.NOT_REACHABLE, SpeechState.KEY_REFUSED -> Headline(Mood.BAD, "Nobody is listening", status.speech.inWords())
        SpeechState.NOT_USABLE -> when {
            home -> Headline(Mood.BAD, "Nobody is listening", status.speech.inWords())
            !subtitles.tvUnderstands() -> Headline(Mood.BAD, "The TV only understands English", "A computer in your home can listen to other languages. See \"Home computer\".")
            else -> Headline(Mood.BAD, "The TV cannot do this right now", "It is too slow or too busy, or it lacks room for the 75 MB that this takes. It tries again now and then. A computer in your home can listen instead.")
        }
    }
}

private fun SpeechState.inWords() = when (this) {
    SpeechState.KEY_REFUSED -> "The computer in your home did not accept the password."
    SpeechState.NOT_USABLE -> "The computer in your home cannot listen the way it is set up."
    else -> "The computer in your home cannot be reached."
}

/** What keeps lines from being repaired or translated, or null when nothing does. */
fun careInWords(status: CaptionStatus, subtitles: Subtitles, hasAssistant: Boolean): String? {
    val translates = subtitles.translateTo != null
    val without = if (translates) "Lines are not translated" else "Misheard words are not repaired"
    if (!hasAssistant) return if (translates) "$without: that takes an assistant, and none is set up yet." else null
    return when (status.careTrouble) {
        null -> null
        Trouble.NOT_REACHABLE -> "$without: the assistant cannot be reached."
        Trouble.KEY_REFUSED -> "$without: the assistant did not accept the key."
        Trouble.LIMIT_REACHED -> "$without: the limit of your account is reached."
        Trouble.REQUEST_REFUSED -> "$without: the assistant did not accept the request."
        Trouble.TOO_SLOW -> "$without: the assistant answers too slowly."
    }
}

/** Something needs the sound of other apps. */
val Settings.needsSound: Boolean get() = subtitles.enabled || learning.nameSounds
