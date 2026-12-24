package com.danielpetty.accessibilitv.ui

import androidx.compose.foundation.focusable
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Says plainly what this app cannot do. Each part takes the focus, because a TV only scrolls to things that do. */
@Composable
fun AboutPage() {
    Page("What to expect") {
        PARTS.forEach { (title, text) ->
            item { Heading(title) }
            item { Remark(text, Modifier.focusable()) }
        }
    }
}

private val PARTS = listOf(
    "It holds loud sounds down, but it is no hearing protection" to
        "Loudness is compared with the speech in the same programme. How loud that is in your room depends on the volume of the TV, and the app cannot measure it. The first instant of a sudden sound still stands out a little.",
    "Some sound goes past it" to
        "Android lets apps hand sound straight to the TV or soundbar. Surround sound does that, some films in Netflix do, and so do the TV's own channels and anything on another HDMI input. The app says so when it notices, and turns the TV itself down for as long.",
    "On some TVs the volume is not Android's business" to
        "When the remote control changes the volume of a soundbar or receiver directly, this app cannot turn that down.",
    "Advertisements are recognised by a sign, not by listening" to
        "Some apps do not let you wind forward during advertisements, and that is what gives them away. Netflix, Pluto TV and Tubi show no such sign.",
    "What leaves the TV" to
        "Nothing, unless you set up an assistant or a computer in your home.",
)
