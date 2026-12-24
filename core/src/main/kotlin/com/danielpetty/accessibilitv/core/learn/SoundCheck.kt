package com.danielpetty.accessibilitv.core.learn

import com.danielpetty.accessibilitv.core.assistant.Trouble

/** What came out when the computer in the home was asked, as a test, what a sound is. */
data class SoundCheck(val trouble: Trouble? = null) {
    /** For the switch that lets it name loud sounds. */
    fun inWords(): String = when (trouble) {
        null -> "The computer gets a few seconds of sound around each loud moment. The name then stands in the list, and between subtitles as [siren]."
        Trouble.KEY_REFUSED -> "The computer does not know this TV any more. Enter a new code with your phone."
        Trouble.NOT_REACHABLE -> "The program for this does not answer. Is the port right?"
        Trouble.TOO_SLOW -> "The computer takes too long to answer."
        Trouble.LIMIT_REACHED, Trouble.REQUEST_REFUSED -> "The computer did not accept the question. Perhaps it does not have the model for sounds."
    }
}
