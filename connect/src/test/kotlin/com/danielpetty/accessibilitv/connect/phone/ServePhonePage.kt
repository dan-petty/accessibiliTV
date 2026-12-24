package com.danielpetty.accessibilitv.connect.phone

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import java.net.InetAddress

/**
 * Plays the TV for connect/src/test/js/check-phone-page.js, on the address given as argument: prints where the page is,
 * waits, prints what was typed, and starts over.
 */
fun main(args: Array<String>): Unit = runBlocking {
    val fields = listOf(
        PhoneField("server", "Address of the home server", hint = "For example http://192.168.1.20:8080", value = "192.168.1.20"),
        PhoneField("token", "Token of the home server", secret = true, optional = true),
        PhoneField("key", "API key", hint = "It starts with sk-ant-", secret = true),
        PhoneField("wish", "What should be different?", prose = true),
    )
    while (true) {
        PhoneEntry(fields, InetAddress.getByName(args.single())).use { entry ->
            println(entry.url)
            println(Json.encodeToString(entry.await()))
        }
    }
}
