package com.danielpetty.accessibilitv.home

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Where a phone in the home finds this TV, or null when the TV is in no network. A VPN does not count, because no phone gets
 * through to it. Phones handle IPv4 best, and every home has that.
 */
@Suppress("DEPRECATION") // The new way only tells of networks later, one after another.
fun Context.homeAddress(): InetAddress? {
    val connectivity = getSystemService(ConnectivityManager::class.java)
    return connectivity.allNetworks
        .filter { network ->
            val can = try {
                connectivity.getNetworkCapabilities(network) ?: return@filter false
            } catch (e: SecurityException) {
                // Android 11 sometimes mistakes this app for another one, until it starts again.
                return@filter connectivity.getLinkProperties(network)?.interfaceName.orEmpty().let { it.startsWith("wlan") || it.startsWith("eth") }
            }
            val isAtHome = can.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || can.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            isAtHome && can.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
        .flatMap { connectivity.getLinkProperties(it)?.linkAddresses.orEmpty() }
        .map { it.address }
        .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
}
