package com.danielpetty.accessibilitv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielpetty.accessibilitv.connect.phone.PhoneField
import com.danielpetty.accessibilitv.core.settings.Hub
import com.danielpetty.accessibilitv.home.Home

/** A wish, written on the phone. */
@Composable
fun PhoneWish(home: Home, onWish: (String) -> Unit) {
    val field = PhoneField(WISH, "What should be different on the TV?", "For example: Advertisements are too loud", prose = true)
    PhonePage("Write it on your phone", "Say in your own words what should be different, in any language.", listOf(field), home::address) { typed ->
        val wish = typed.getValue(WISH).trim()
        if (wish.isEmpty()) return@PhonePage "There was nothing in it."
        onWish(wish)
        null
    }
}

/** The key for Claude. */
@Composable
fun PhoneKey(home: Home, onDone: () -> Unit) {
    val field = PhoneField(KEY, "Key for Claude", "sk-ant-...", secret = true)
    PhonePage("A key for Claude", "You can make a key at platform.claude.com, under \"API keys\".", listOf(field), home::address) { typed ->
        if (!home.changeKeys { it.with(claude = typed.getValue(KEY).trim()) }) return@PhonePage NOT_KEPT
        onDone()
        null
    }
}

/** Where the language model on the home computer listens, and its password. */
@Composable
fun PhoneModelPlace(home: Home, onDone: () -> Unit) {
    val fields = remember {
        listOf(
            PhoneField(PORT, "Port of the language model", "LocalAI has 8081, Ollama has 11434.", value = "${home.settings.value.hub.modelPort}"),
            PhoneField(PASSWORD, "Its password", "LocalAI needs none, once the TV has been connected to it.", secret = true, optional = true),
        )
    }
    PhonePage("The language model at home", "It runs on the computer in your home. Say here at which port it answers.", fields, home::address) { typed ->
        val port = portIn(typed.getValue(PORT)) ?: return@PhonePage NO_PORT
        if (!home.changeKeys { it.with(model = typed.getValue(PASSWORD).trim()) }) return@PhonePage NOT_KEPT
        home.change { it.copy(hub = it.hub.copy(modelPort = port)) }
        onDone()
        null
    }
}

/** The computer in the home. hub/pair.sh shows the same things in the same order. */
@Composable
fun PhoneComputer(home: Home, onDone: () -> Unit) {
    // The address is kept even when the code was wrong, so the next attempt begins with it.
    val settings by home.settings.collectAsStateWithLifecycle()
    val hub = settings.hub
    val fields = remember(hub) {
        listOf(
            PhoneField(ADDRESS, "Address", "For example 192.168.1.20", value = hub.host),
            PhoneField(PORT, "Subtitles: port", value = "${hub.speechPort}"),
            PhoneField(PASSWORD, "Subtitles: password", if (hub.configured) "Leave it empty to keep the one from before." else "", secret = true, optional = true),
            PhoneField(SOUNDS_PORT, "Sounds: port", value = "${hub.analysisPort}"),
            PhoneField(CODE, "Sounds: code", "It looks like 7KQ3M-X9PTD.", optional = true),
        )
    }
    PhonePage("A computer in your home", "On the computer, hub/setup.sh and hub/pair.sh show what to type.", fields, home::address) { typed ->
        home.connect(typed).also { if (it == null) onDone() }
    }
}

/** Returns what is wrong with it, or null. */
internal suspend fun Home.connect(typed: Map<String, String>): String? {
    val speechPort = portIn(typed.getValue(PORT)) ?: return NO_PORT
    val analysisPort = portIn(typed.getValue(SOUNDS_PORT)) ?: return NO_PORT
    val hub = settings.value.hub.copy(host = typed.getValue(ADDRESS), speechPort = speechPort, analysisPort = analysisPort).sane()
    if (!hub.configured) return "This address cannot be right."
    return connect(hub, typed.getValue(PASSWORD).trim(), typed.getValue(CODE).trim())
}

/** Null when it cannot be a port. */
private fun portIn(typed: String): Int? = typed.trim().toIntOrNull()?.takeIf { it in Hub.PORTS }

private const val WISH = "wish"
private const val KEY = "key"
private const val ADDRESS = "address"
private const val PORT = "port"
private const val PASSWORD = "password"
private const val SOUNDS_PORT = "sounds-port"
private const val CODE = "code"
private const val NO_PORT = "A port is a number from 1 to 65535."
private const val NOT_KEPT = "This TV cannot keep keys and passwords safe right now, so nothing was saved."

/** For the row that was to take a key away. */
internal const val KEY_STAYS = "That did not work, so nothing was forgotten. Perhaps the storage of this TV is full. Try it again later."
