package com.danielpetty.accessibilitv.connect

import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.time.Duration

/**
 * The way to one computer in the home.
 *
 * Servers for the home rarely offer encryption, and Android forbids unencrypted connections unless they are allowed by
 * name. So every request goes to the made-up name [NAME], the only one the app allows, and [host] decides where that
 * leads. It has to be an address inside the home: a token must never leave the house unencrypted, even when someone
 * enters the wrong address or a name starts to lead elsewhere.
 */
class HomeNetwork(private val host: String, private val names: Dns = Dns.SYSTEM) {
    private val dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            if (hostname != NAME) throw UnknownHostException("$hostname is not the home server")
            val found = names.lookup(host.trim().removeSurrounding("[", "]"))
            return found.filter { it.isInTheHome() }.ifEmpty { throw UnknownHostException("$host is not an address in this home") }
        }
    }

    /** Follows no redirects and uses no proxy, because both could lead out of the home. */
    val client: OkHttpClient = OkHttpClient.Builder()
        .dns(dns)
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(Duration.ofSeconds(3))
        .build()

    fun url(port: Int, path: String): HttpUrl =
        HttpUrl.Builder().scheme("http").host(NAME).port(port).build().resolve(path) ?: throw IllegalArgumentException("not a path: $path")

    companion object {
        /** Must match res/xml/network_security_config.xml of the app. */
        const val NAME = "hub.accessibilitv.internal"
    }
}

/** True for addresses that only exist inside a home, on this device, or in a private network such as Tailscale. */
internal fun InetAddress.isInTheHome(): Boolean {
    if (isLoopbackAddress || isLinkLocalAddress || isSiteLocalAddress) return true
    val bytes = address.map { it.toInt() and 0xff }
    return when (this) {
        is Inet4Address -> bytes[0] == 100 && bytes[1] in 64..127
        is Inet6Address -> bytes[0] and 0xfe == 0xfc
        else -> false
    }
}
