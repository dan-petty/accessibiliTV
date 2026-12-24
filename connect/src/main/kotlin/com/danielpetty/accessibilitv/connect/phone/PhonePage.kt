package com.danielpetty.accessibilitv.connect.phone

import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.util.Base64

/**
 * The page that the phone opens: page.html with the encryption and the fields put in.
 *
 * Its policy allows the script and the style that are in the page, by their hashes, and messages back to the TV.
 * Everything else is forbidden, so the page loads nothing from anywhere, and a script hidden in a label would not run.
 */
internal fun phonePage(fields: List<PhoneField>): Response {
    val html = resource("page.html")
        .replace("{{encryption}}", resource("aes-gcm.js"))
        // Without this, a label could end the block that holds the fields.
        .replace("{{fields}}", Json.encodeToString(fields).replace("<", "\\u003c"))
    val policy = "default-src 'none'; script-src ${hashes("script", html)}; style-src ${hashes("style", html)}; " +
        "connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"
    return Response(
        status = "200 OK",
        headers = mapOf("Content-Type" to "text/html; charset=utf-8", "Content-Security-Policy" to policy),
        body = html.toByteArray(),
    )
}

private fun hashes(tag: String, html: String): String =
    html.split("<$tag>").drop(1).joinToString(" ") {
        val hash = MessageDigest.getInstance("SHA-256").digest(it.substringBefore("</$tag>").toByteArray())
        "'sha256-${Base64.getEncoder().encodeToString(hash)}'"
    }

private fun resource(name: String): String {
    // A full path still works when the classes of the app have been renamed to make it smaller.
    val stream = PhoneEntry::class.java.getResourceAsStream("/com/danielpetty/accessibilitv/connect/phone/$name")
    // Browsers compute the hashes with plain line ends, and Git on Windows may have changed those.
    return checkNotNull(stream) { "$name is missing" }.use { it.readBytes().decodeToString() }.replace("\r\n", "\n")
}
