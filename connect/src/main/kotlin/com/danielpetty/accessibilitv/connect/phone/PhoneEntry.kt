package com.danielpetty.accessibilitv.connect.phone

import com.danielpetty.accessibilitv.connect.parseObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import java.net.InetAddress
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** One line to fill in on the phone. What was typed comes back under [name]. */
@Serializable
data class PhoneField(
    val name: String,
    val label: String,
    val hint: String = "",
    /** Shown only on request. */
    val secret: Boolean = false,
    val optional: Boolean = false,
    /** A sentence, for which the phone may offer words and corrections. */
    val prose: Boolean = false,
    /** What is there already. Every device in the home network can read it. */
    val value: String = "",
)

/**
 * Lets somebody type long secrets on a phone instead of with the TV's remote control.
 *
 * The TV shows [url] as a QR code. The phone opens the page that is served there, encrypts on it what was typed and
 * sends it back. The key is new every time. It stands behind the # of the address, the part that browsers never send,
 * so it goes from the screen to the camera and not through the network. The first message that fits the key ends
 * everything. Without one, the TV stops listening after [waitsFor].
 *
 * Other devices in the home network can open the page and send whatever they like. Without the key they can neither read
 * what was typed nor make the TV believe anything, and the TV takes only a few tries a second from each address.
 *
 * Three things this does not protect against:
 * - Somebody who can change the traffic in the home network, for example through a hacked router, can put a page of their
 *   own in place of this one and read what is typed there. Only HTTPS could prevent that, and phones do not trust a
 *   certificate that a TV made for itself.
 * - Whoever sees the TV can scan the code too.
 * - The address stays in the phone's history. Together with a recording of the traffic it reveals what was typed.
 *
 * [address] is the TV's own address in the home network, but not an IPv6 address that starts with fe80, because browsers
 * cannot open those. The constructor throws an IOException when the TV cannot listen there, for example because the network
 * is gone.
 */
class PhoneEntry(
    private val fields: List<PhoneField>,
    address: InetAddress,
    waitsFor: Duration = 10.minutes,
) : AutoCloseable {
    private val server = SmallWebServer(address)
    private val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private val page by lazy { phonePage(fields) }
    private val typed = AtomicReference<Map<String, String>?>()
    private val result = CompletableDeferred<Map<String, String>?>()

    /** Contains the key. It belongs on the screen of the TV and nowhere else, above all not in a log. */
    val url: String = "http://${server.authority}/#${Base64.getUrlEncoder().withoutPadding().encodeToString(key)}"

    init {
        thread(name = "phone-entry", isDaemon = true) {
            server.serve(waitsFor, ::answer)
            result.complete(typed.get())
        }
    }

    /**
     * Waits for the phone and returns what was typed, by the names of the fields. An optional field may be blank.
     * Null means that nothing came: the time was up, the entry was closed, or the TV lost its network.
     */
    suspend fun await(): Map<String, String>? = result.await()

    override fun close() = server.close()

    private fun answer(request: Request): Response = when ("${request.method} ${request.path}") {
        "GET /" -> page
        "POST /secret" -> take(request.body)
        else -> Response("404 Not Found")
    }

    private fun take(message: ByteArray): Response {
        val values = read(message) ?: return Response("403 Forbidden")
        return if (typed.compareAndSet(null, values)) Response("200 OK", isLast = true) else Response("410 Gone")
    }

    /** Null unless the message comes from the page of this entry. */
    private fun read(message: ByteArray): Map<String, String>? {
        val values = decrypt(message)?.let { parseObject(it.decodeToString()) } ?: return null
        return fields.associate { it.name to ((values[it.name] as? JsonPrimitive)?.content ?: return null) }
    }

    /** A message is the nonce, then the text encrypted with AES-256-GCM, bound to the address and port of this entry. */
    private fun decrypt(message: ByteArray): ByteArray? {
        if (message.size < NONCE_BYTES + TAG_BYTES) return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, message, 0, NONCE_BYTES))
            cipher.updateAAD("accessibiliTV phone entry ${server.authority}".toByteArray())
            cipher.doFinal(message, NONCE_BYTES, message.size - NONCE_BYTES)
        } catch (e: GeneralSecurityException) {
            null
        }
    }

    private companion object {
        const val NONCE_BYTES = 12
        const val TAG_BYTES = 16
    }
}
