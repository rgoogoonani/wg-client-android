package io.github.rgoogoonani.wgclient.core

import io.github.rgoogoonani.wgclient.core.net.IpAddress
import io.github.rgoogoonani.wgclient.core.net.IpNetwork
import io.github.rgoogoonani.wgclient.core.net.Routes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NetTest {

    @Test
    fun parsesAndFormatsIpv4() {
        assertEquals("10.0.0.1", IpAddress.parse(" 10.0.0.1 ").toString())
        for (bad in listOf("256.1.1.1", "1.2.3", "1.2.3.4.5", "01.2.3.4", "a.b.c.d", "", "1..2.3")) {
            assertNull(IpAddress.parse(bad), bad)
        }
    }

    @Test
    fun parsesAndFormatsIpv6() {
        val cases = mapOf(
            "2001:0db8:0000:0000:0000:ff00:0042:8329" to "2001:db8::ff00:42:8329",
            "::" to "::",
            "::1" to "::1",
            "fe80::1%wlan0" to "fe80::1",
            "[2001:db8::1]" to "2001:db8::1",
            "::ffff:192.0.2.1" to "::ffff:c000:201",
            "2001:db8:0:1:0:0:0:1" to "2001:db8:0:1::1",
        )
        for ((input, expected) in cases) assertEquals(expected, IpAddress.parse(input).toString(), input)
        for (bad in listOf(":::", "1::2::3", "12345::", "g::1", "1:2:3:4:5:6:7:8:9")) {
            assertNull(IpAddress.parse(bad), bad)
        }
    }

    @Test
    fun networks() {
        val n = IpNetwork.parseOrThrow("192.168.1.77/24")
        assertEquals("192.168.1.0/24", n.canonical().toString())
        assertEquals("255.255.255.0", n.netmaskV4())
        assertTrue(n.contains(IpAddress.parseOrThrow("192.168.1.200")))
        assertFalse(n.contains(IpAddress.parseOrThrow("192.168.2.1")))
        assertEquals("10.1.2.3/32", IpNetwork.parseOrThrow("10.1.2.3").toString())
        assertEquals(24, IpNetwork.fromNetmask("10.8.0.0", "255.255.255.0")?.prefix)
        assertNull(IpNetwork.fromNetmask("10.8.0.0", "255.0.255.0"))
        assertNull(IpNetwork.parse("10.0.0.0/33"))
        assertNotNull(IpNetwork.parse("::/0"))
    }

    @Test
    fun excludingLanFromDefaultRouteMatchesKnownList() {
        val routes = Routes.subtract(
            listOf(Routes.DEFAULT_V4),
            listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16").map(IpNetwork::parseOrThrow),
        ).map { it.toString() }
        // Same set WireGuard's "exclude private IPs" produces (without DNS).
        val expected = listOf(
            "0.0.0.0/5", "8.0.0.0/7", "11.0.0.0/8", "12.0.0.0/6", "16.0.0.0/4", "32.0.0.0/3", "64.0.0.0/2",
            "128.0.0.0/3", "160.0.0.0/5", "168.0.0.0/6", "172.0.0.0/12", "172.32.0.0/11", "172.64.0.0/10",
            "172.128.0.0/9", "173.0.0.0/8", "174.0.0.0/7", "176.0.0.0/4", "192.0.0.0/9", "192.128.0.0/11",
            "192.160.0.0/13", "192.169.0.0/16", "192.170.0.0/15", "192.172.0.0/14", "192.176.0.0/12",
            "192.192.0.0/10", "193.0.0.0/8", "194.0.0.0/7", "196.0.0.0/6", "200.0.0.0/5", "208.0.0.0/4",
            "224.0.0.0/3",
        )
        assertEquals(expected, routes)
    }

    @Test
    fun computeKeepsTunnelDnsInside() {
        val routes = Routes.compute(
            allowed = listOf(Routes.DEFAULT_V4, Routes.DEFAULT_V6),
            bypassLan = true,
            mustInclude = listOf(IpAddress.parseOrThrow("10.8.0.1")),
        )
        assertTrue(routes.any { it.toString() == "10.8.0.1/32" })
        assertTrue(routes.none { it.contains(IpAddress.parseOrThrow("192.168.1.10")) })
        assertTrue(routes.any { it.contains(IpAddress.parseOrThrow("8.8.8.8")) })
        assertTrue(routes.any { it.contains(IpAddress.parseOrThrow("2606:4700::1111")) })
        assertTrue(routes.none { it.contains(IpAddress.parseOrThrow("fe80::1")) })
    }

    @Test
    fun normalizeMergesDuplicatesAndContained() {
        val r = Routes.normalize(listOf("10.0.0.0/8", "10.1.0.0/16", "10.0.0.0/8", "11.0.0.0/8").map(IpNetwork::parseOrThrow))
        assertEquals(listOf("10.0.0.0/7"), r.map { it.toString() })
    }
}
