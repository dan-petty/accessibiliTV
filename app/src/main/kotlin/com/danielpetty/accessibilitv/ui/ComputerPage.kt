package com.danielpetty.accessibilitv.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import com.danielpetty.accessibilitv.connect.speech.SpeechCheck
import com.danielpetty.accessibilitv.connect.speech.homeHeadline
import com.danielpetty.accessibilitv.connect.speech.speed
import com.danielpetty.accessibilitv.core.learn.SoundCheck
import com.danielpetty.accessibilitv.core.settings.Hub
import com.danielpetty.accessibilitv.core.settings.Settings
import com.danielpetty.accessibilitv.core.settings.SpeechServer
import com.danielpetty.accessibilitv.core.subtitle.SpeechState
import com.danielpetty.accessibilitv.core.subtitle.languageName
import com.danielpetty.accessibilitv.core.subtitle.tvUnderstands

/** The computer in the home that helps the TV: where it is, how well it does, and what it may do. */
@Composable
fun ComputerPage(
    settings: Settings,
    /** This TV has the key that lets it ask what a sound is. */
    isPaired: Boolean,
    /** How the computer does while it makes subtitles, or null while it does not. */
    now: SpeechState?,
    /** What came out when it was last tried. */
    speech: SpeechCheck?,
    sounds: SoundCheck?,
    surroundOff: Boolean,
    /** The TV was asked to forget the computer and could not. */
    keyStays: Boolean,
    onOpen: (String) -> Unit,
    onSurround: () -> Unit,
    onCheck: () -> Unit,
    onForget: () -> Unit,
    change: ((Settings) -> Settings) -> Unit,
) {
    val hub = settings.hub
    val leftAt = rememberSaveable { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    var forgets by remember { mutableStateOf(false) }
    // Most rows go away together with the computer, and one of them had the focus.
    LaunchedEffect(hub.configured) { if (forgets) first.requestFocus() }
    fun connect() {
        leftAt.value = Extra.PHONE_COMPUTER
        onOpen(Extra.PHONE_COMPUTER)
    }

    val headline = homeHeadline(hub, now, speech)
    Page("Home computer", pinned = { StatusCard(headline, speech?.speed()?.takeIf { hub.configured && now == null }) }) {
        item {
            ActionRow(
                if (hub.configured) "Change the connection" else "Connect a computer",
                "You type its address and password on your phone.",
                hub.host.ifEmpty { null },
                modifier = Modifier.focusRequester(first).wayBack(leftAt, Extra.PHONE_COMPUTER),
                onClick = ::connect,
            )
        }
        if (!hub.configured) {
            item { WhatItTakes() }
            return@Page
        }
        item {
            val servers = SpeechServer.entries.map { Choice(it, it.label) }
            // Like the TV itself, the smaller model knows only English.
            val about = if (hub.speechServer == SpeechServer.NEMO_SPEECH && !settings.subtitles.tvUnderstands()) {
                "Nemotron needs its larger model for ${languageName(settings.subtitles.speechLanguage)}. The instructions for the computer say how to choose it."
            } else {
                "The set-up of this project installs Nemotron. Whisper stands for WhisperLiveKit."
            }
            ChoiceRow("What makes the subtitles", about, servers, hub.speechServer) { server ->
                // Whoever chooses the same one again keeps a port that is not the usual one.
                if (server != hub.speechServer) change { it.copy(hub = it.hub.copy(speechServer = server, speechPort = server.usualPort)) }
            }
        }
        item {
            if (isPaired) {
                SwitchRow("Say what loud sounds were", (sounds ?: SoundCheck()).inWords(), settings.learning.nameSounds) { on ->
                    change { it.copy(learning = it.learning.copy(nameSounds = on)) }
                }
            } else {
                ActionRow("Let it say what loud sounds were", "This takes a code. On the computer, hub/pair.sh makes one.", onClick = ::connect)
            }
        }
        if (settings.learning.nameSounds && !surroundOff) item { SurroundRow(onSurround) }
        item { ActionRow("Try it again", "Plays eleven seconds of a speech to it. You will not hear anything.", onClick = onCheck) }
        item {
            ActionRow("Forget this computer", if (keyStays) KEY_STAYS else null) {
                forgets = true
                onForget()
            }
        }
    }
}

@Composable
private fun WhatItTakes() {
    Row(Modifier.padding(top = 8.dp).focusable(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Remark(
            "A computer at home understands speech far better than the TV does, and in more languages. It can say what a loud sound was, " +
                "and it can be the assistant. The protection never needs it.\n\n" +
                "It has to run Linux, and be switched on while you watch. The camera of your phone finds the instructions here.",
            Modifier.weight(1f),
        )
        CodePicture(INSTRUCTIONS, "Code for the camera of a phone, with instructions", size = 168.dp)
    }
}

private val SpeechServer.label: String
    get() = when (this) {
        SpeechServer.NEMO_SPEECH -> "Nemotron"
        SpeechServer.WHISPER_LIVE_KIT -> "Whisper"
    }

private const val INSTRUCTIONS = "https://github.com/dan-petty/accessibiliTV/tree/main/hub"
