package com.danielpetty.accessibilitv.ui

import androidx.compose.runtime.Composable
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
    val fields = listOf(
        PhoneField(PORT, "Port of the language model", "${Hub().modelPort}", optional = true),
        PhoneField(PASSWORD, "Its password, if it has one", secret = true, optional = true),
    )
    PhonePage("The language model at home", "Leave both empty for LocalAI, the way this project sets it up.", fields, home::address) { typed ->
        val port = portIn(typed.getValue(PORT), Hub().modelPort) ?: return@PhonePage NO_PORT
        if (!home.changeKeys { it.with(model = typed.getValue(PASSWORD).trim()) }) return@PhonePage NOT_KEPT
        home.change { it.copy(hub = it.hub.copy(modelPort = port)) }
        onDone()
        null
    }
}

/** The usual port when nothing was typed, and null when it cannot be one. */
internal fun portIn(typed: String, usual: Int): Int? = if (typed.isBlank()) usual else typed.trim().toIntOrNull()?.takeIf { it in Hub.PORTS }

private const val WISH = "wish"
private const val KEY = "key"
private const val PORT = "port"
private const val PASSWORD = "password"
private const val NO_PORT = "A port is a number from 1 to 65535."
private const val NOT_KEPT = "This TV has no safe place for keys and passwords, so nothing was saved."
