package com.danielpetty.accessibilitv.connect

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.Request
import java.net.InetAddress
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class HomeNetworkTest {
    private fun leadsTo(vararg addresses: String) = Dns { addresses.map(InetAddress::getByName) }

    @Test
    fun `requests reach the computer behind the made-up name`() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse(body = "hello"))
            server.start()
            val home = HomeNetwork("127.0.0.1")
            val body = home.client.newCall(Request(home.url(server.port, "/v1/models"))).execute().use { it.body.string() }
            assertEquals("hello", body)
            assertEquals("${HomeNetwork.NAME}:${server.port}", server.takeRequest().headers["Host"])
        }
    }

    @Test
    fun `only addresses inside the home are used`() {
        for (inside in listOf("192.168.1.20", "10.0.0.5", "172.16.4.4", "127.0.0.1", "169.254.3.3", "100.101.102.103", "fd12:3456::1", "fe80::1", "::1")) {
            assertEquals(InetAddress.getByName(inside), HomeNetwork("server", leadsTo(inside)).client.dns.lookup(HomeNetwork.NAME).single(), inside)
        }
        for (outside in listOf("8.8.8.8", "172.32.0.1", "100.128.0.1", "2001:4860:4860::8888", "::ffff:8.8.8.8")) {
            assertFailsWith<UnknownHostException>(outside) { HomeNetwork("server", leadsTo(outside)).client.dns.lookup(HomeNetwork.NAME) }
        }
        assertEquals(1, HomeNetwork("server", leadsTo("8.8.8.8", "192.168.1.20")).client.dns.lookup(HomeNetwork.NAME).size)
    }

    @Test
    fun `no other name is looked up and no redirect is followed`() {
        assertFailsWith<UnknownHostException> { HomeNetwork("192.168.1.20").client.dns.lookup("example.com") }
        MockWebServer().use { server ->
            server.enqueue(MockResponse(code = 302, headers = okhttp3.Headers.headersOf("Location", "http://example.com/")))
            server.start()
            val home = HomeNetwork("127.0.0.1")
            assertEquals(302, home.client.newCall(Request(home.url(server.port, "/"))).execute().use { it.code })
        }
    }

    @Test
    fun `an address can be typed with brackets and spaces`() {
        assertEquals(InetAddress.getByName("fd12::1"), HomeNetwork(" [fd12::1] ").client.dns.lookup(HomeNetwork.NAME).single())
    }
}
