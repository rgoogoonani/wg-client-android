package io.github.rgoogoonani.wgclient.core

import io.github.rgoogoonani.wgclient.core.net.IpAddress
import io.github.rgoogoonani.wgclient.core.net.IpNetwork
import io.github.rgoogoonani.wgclient.core.net.IranRanges
import io.github.rgoogoonani.wgclient.core.net.Routes
import io.github.rgoogoonani.wgclient.core.vpn.AppFilter
import io.github.rgoogoonani.wgclient.core.vpn.TunOptions
import io.github.rgoogoonani.wgclient.core.vpn.TunPlanner
import io.github.rgoogoonani.wgclient.core.vpn.TunSpec
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TunPlannerTest {
    private fun ip(s: String) = IpAddress.parse(s)!!
    private fun net(s: String) = IpNetwork.parse(s)!!
    private val iran = IranRanges.parse(File(System.getProperty("dataDir"), "iran-ips.txt").readText())

    private val full = TunSpec(
        addresses = listOf(net("10.8.0.2/24"), net("fd00::2/64")),
        dns = listOf(ip("10.8.0.1")),
        searchDomains = emptyList(),
        mtu = 1420,
        routes = listOf(net("0.0.0.0/0"), net("::/0")),
    )

    private fun covers(routes: List<IpNetwork>, s: String) = routes.any { it.contains(ip(s)) }

    @Test
    fun everydayModeSendsIranDirectButKeepsDnsAndGatewayInside() {
        val p = TunPlanner.plan(full, TunOptions(bypassLan = true, directRanges = iran))
        assertTrue(covers(p.routes, "8.8.8.8"))
        assertFalse(covers(p.routes, "2.176.10.1"), "Iranian IP must be direct")
        assertFalse(covers(p.routes, "192.168.1.10"), "LAN must be direct")
        assertTrue(covers(p.routes, "10.8.0.1"), "tunnel DNS/gateway stays inside")
        assertTrue(p.excludedRoutes.isEmpty())
        assertTrue(p.routes.size > 1000)
        assertEquals(listOf(ip("10.8.0.1")), p.dns)
    }

    @Test
    fun olderAndroidsLeaveOutTheLargeIranianNetworksOnly() {
        for (max in listOf(500, TunPlanner.MAX_ROUTES)) {
            val p = TunPlanner.plan(full, TunOptions(bypassLan = true, directRanges = iran, maxRoutes = max))
            assertTrue(p.routes.size <= max, "${p.routes.size} routes")
            assertFalse(covers(p.routes, "2.176.10.1"), "a large Iranian network stays direct")
            assertFalse(covers(p.routes, "192.168.1.10"), "LAN stays direct")
            // Nothing else may leave the VPN: what is missing from the routes is Iranian or local.
            val outside = Routes.subtract(listOf(net("0.0.0.0/0"), net("::/0")), p.routes)
            assertEquals(emptyList(), Routes.subtract(outside, iran + Routes.LAN_V4 + Routes.LAN_V6))
            val size = { l: List<IpNetwork> -> l.filter { it.isV4 }.sumOf { 1L shl (32 - it.prefix) } }
            val direct = size(Routes.subtract(outside, Routes.LAN_V4 + Routes.LAN_V6)).toDouble() / size(iran)
            assertTrue(direct > if (max == 500) 0.65 else 0.88, "only $direct of the Iranian addresses are direct")
        }
    }

    @Test
    fun android13UsesExcludeRoutes() {
        val p = TunPlanner.plan(full, TunOptions(bypassLan = true, directRanges = iran, canExcludeRoutes = true))
        assertEquals(listOf(net("0.0.0.0/0"), net("::/0")).sorted(), p.routes.sorted())
        assertTrue(p.excludedRoutes.any { it.contains(ip("2.176.10.1")) })
        assertTrue(p.excludedRoutes.none { it.contains(ip("10.8.0.1")) }, "DNS carved out of the LAN exclusion")
        assertTrue(p.excludedRoutes.any { it.contains(ip("10.9.9.9")) })
    }

    @Test
    fun noDnsInFullTunnelFallsBackAndCustomDnsWins() {
        val noDns = full.copy(dns = emptyList())
        assertEquals(TunPlanner.FALLBACK_DNS, TunPlanner.plan(noDns, TunOptions()).dns)
        val custom = TunPlanner.plan(full, TunOptions(customDns = listOf(ip("9.9.9.9"))))
        assertEquals(listOf(ip("9.9.9.9")), custom.dns)
        val split = full.copy(routes = listOf(net("10.0.0.0/8")), dns = emptyList())
        assertTrue(TunPlanner.plan(split, TunOptions()).dns.isEmpty(), "split tunnel without DNS keeps the system DNS")
        val splitCustom = TunPlanner.plan(split, TunOptions(bypassLan = false, customDns = listOf(ip("9.9.9.9"))))
        assertTrue(covers(splitCustom.routes, "9.9.9.9"), "custom DNS is routed into the tunnel")
    }

    @Test
    fun appFiltersAlwaysKeepTheAppInside() {
        val only = TunPlanner.plan(full, TunOptions(appFilter = AppFilter.ONLY, apps = setOf("com.tencent.ig", "com.discord"), ownPackage = "me"))
        assertEquals(listOf("com.discord", "com.tencent.ig", "me"), only.allowedApps)
        val except = TunPlanner.plan(full, TunOptions(appFilter = AppFilter.EXCEPT, apps = setOf("x", "me"), ownPackage = "me"))
        assertEquals(listOf("x"), except.disallowedApps)
        assertTrue(except.allowedApps.isEmpty())
    }

    @Test
    fun mtuIsClampedAndGatewayComputed() {
        assertEquals(1280, TunPlanner.plan(full.copy(mtu = 900), TunOptions()).mtu)
        assertEquals(ip("10.8.0.1"), TunPlanner.gatewayOf(net("10.8.0.2/24")))
        assertNull(TunPlanner.gatewayOf(net("10.8.0.2/32")))
        assertNull(TunPlanner.gatewayOf(net("10.8.0.1/24")))
    }

    @Test
    fun officeNetworksOfTheConfigStayInsideWithLanAccess() {
        val office = TunSpec(
            addresses = listOf(net("10.9.1.2/32")), dns = emptyList(), searchDomains = emptyList(), mtu = 1420,
            routes = listOf(net("10.20.0.0/16"), net("192.168.77.0/24")),
        )
        for (exclude in listOf(false, true)) {
            val p = TunPlanner.plan(office, TunOptions(bypassLan = true, canExcludeRoutes = exclude))
            assertTrue(covers(p.routes, "10.20.3.4") && covers(p.routes, "192.168.77.10"), "$p")
            assertTrue(p.excludedRoutes.none { it.contains(ip("10.20.3.4")) || it.contains(ip("192.168.77.10")) }, "$p")
            val both = TunPlanner.plan(office.copy(routes = office.routes + net("0.0.0.0/0")), TunOptions(bypassLan = true, canExcludeRoutes = exclude))
            fun inside(s: String) = covers(both.routes, s) && !covers(both.excludedRoutes, s)
            assertTrue(inside("10.20.3.4") && inside("8.8.8.8"))
            assertFalse(inside("192.168.1.10") || inside("10.21.0.1"), "the rest of the private ranges stays local")
        }
    }

    @Test
    fun onlyFullTunnelsBlockTheFamilyTheyDoNotCarry() {
        val v4 = full.copy(addresses = listOf(net("10.8.0.2/32")), routes = listOf(net("0.0.0.0/0")))
        TunPlanner.plan(v4, TunOptions()).let { assertFalse(it.allowV6 || it.allowV4, "IPv6 must not leak past a full tunnel") }
        // Everything but the private ranges, as AllowedIPs calculators write it.
        val pieces = v4.copy(routes = Routes.subtract(listOf(net("0.0.0.0/0")), Routes.LAN_V4))
        TunPlanner.plan(pieces, TunOptions()).let {
            assertFalse(it.allowV6)
            assertTrue(it.dns.isNotEmpty())
        }
        val split = v4.copy(routes = listOf(net("10.20.0.0/16")))
        TunPlanner.plan(split, TunOptions()).let { assertTrue(it.allowV6 && !it.allowV4) }
    }

    @Test
    fun dnsOfAMissingFamilyIsDropped() {
        val v4 = full.copy(addresses = listOf(net("10.8.0.2/32")), dns = listOf(ip("1.1.1.1"), ip("2606:4700:4700::1111")))
        assertEquals(listOf(ip("1.1.1.1")), TunPlanner.plan(v4, TunOptions()).dns)
        assertEquals(TunPlanner.FALLBACK_DNS, TunPlanner.plan(v4.copy(dns = listOf(ip("2606:4700:4700::1111"))), TunOptions()).dns)
        assertEquals(2, TunPlanner.plan(full.copy(dns = v4.dns), TunOptions()).dns.size)
    }

    @Test
    fun smallMtuIsKeptWithoutIpv6() {
        assertEquals(1200, TunPlanner.plan(full.copy(mtu = 1200, addresses = listOf(net("10.8.0.2/32"))), TunOptions()).mtu)
    }
}
