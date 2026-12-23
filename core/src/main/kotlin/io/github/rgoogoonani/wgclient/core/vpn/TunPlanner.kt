package io.github.rgoogoonani.wgclient.core.vpn

import io.github.rgoogoonani.wgclient.core.net.IpAddress
import io.github.rgoogoonani.wgclient.core.net.IpNetwork
import io.github.rgoogoonani.wgclient.core.net.Routes
import java.math.BigInteger

/** Interface parameters announced by the config (WireGuard) or the server (OpenVPN). */
data class TunSpec(
    val addresses: List<IpNetwork>,
    val dns: List<IpAddress>,
    val searchDomains: List<String>,
    val mtu: Int,
    /** Networks the tunnel carries before user choices (LAN bypass, Iran direct). */
    val routes: List<IpNetwork>,
    /** VPN server addresses (sockets to them are protected, never routed inside). */
    val serverAddresses: List<IpAddress> = emptyList(),
)

enum class AppFilter { ALL, ONLY, EXCEPT }

data class TunOptions(
    val bypassLan: Boolean = true,
    /** Iranian ranges to keep outside the tunnel (empty = everything through the VPN). */
    val directRanges: List<IpNetwork> = emptyList(),
    /** Replaces the config's DNS servers when not empty. */
    val customDns: List<IpAddress> = emptyList(),
    val appFilter: AppFilter = AppFilter.ALL,
    val apps: Set<String> = emptySet(),
    /** The app itself: always inside, so its own tests and downloads use the tunnel. */
    val ownPackage: String = "",
    /** Android 13+: exclusions as excludeRoute() instead of thousands of routes. */
    val canExcludeRoutes: Boolean = false,
    /** Without excludeRoute(): the most routes to describe the tunnel with (see [TunPlanner.MAX_ROUTES]). */
    val maxRoutes: Int = TunPlanner.MAX_ROUTES,
)

/** Exactly what goes into VpnService.Builder. */
data class TunPlan(
    val addresses: List<IpNetwork>,
    val dns: List<IpAddress>,
    val searchDomains: List<String>,
    val mtu: Int,
    val routes: List<IpNetwork>,
    val excludedRoutes: List<IpNetwork>,
    val allowedApps: List<String>,
    val disallowedApps: List<String>,
    /**
     * Android blocks an address family the VPN says nothing about. That is
     * wanted in a full tunnel (no IPv6 leak), not when the config only
     * carries a few networks: then the rest of the phone keeps both.
     */
    val allowV4: Boolean = false,
    val allowV6: Boolean = false,
)

object TunPlanner {
    /** Used when a full-tunnel config names no DNS server. */
    val FALLBACK_DNS: List<IpAddress> = listOf("1.1.1.1", "8.8.8.8").map { IpAddress.parseOrThrow(it) }

    /** The least IPv6 allows; tunnels without IPv6 may go lower. */
    const val MIN_MTU_V6 = 1280
    const val MIN_MTU = 576
    const val MAX_MTU = 1500

    /**
     * Android before 13 can only be told what goes into the tunnel, so leaving the Iranian ranges
     * out takes over 8000 routes. It adds them one by one after the VPN is up, and until it is
     * done traffic goes around the VPN: measured, more than 15 seconds for all of them.
     */
    const val MAX_ROUTES = 2000

    /**
     * The routes around as many [direct] ranges as [max] routes can describe, largest first:
     * the few hundred largest hold nearly all addresses, the many small ones cost the routes.
     */
    private fun routesAround(direct: List<IpNetwork>, max: Int, compute: (List<IpNetwork>) -> List<IpNetwork>): List<IpNetwork> {
        val all = compute(direct)
        if (all.size <= max) return all
        // IPv6 ranges are all alike in size and never fit; Iranian sites have IPv4 addresses.
        val bySize = direct.filter { it.isV4 }.sortedBy { it.prefix }
        var best = compute(emptyList())
        var low = 0
        var high = bySize.size
        while (low < high) {
            val n = (low + high + 1) / 2
            val routes = compute(bySize.take(n))
            if (routes.size <= max) {
                best = routes
                low = n
            } else high = n - 1
        }
        return best
    }

    fun plan(spec: TunSpec, o: TunOptions): TunPlan {
        val hasV4 = spec.addresses.any { it.isV4 }
        val hasV6 = spec.addresses.any { !it.isV4 }
        val full = coversInternet(spec.routes)
        // A DNS server of a family the tunnel has no address for can't be reached, and
        // naming it would open that family for the whole phone.
        fun usable(l: List<IpAddress>) = l.filter { if (it.isV6) hasV6 else hasV4 }
        val dns = usable(o.customDns).ifEmpty { usable(spec.dns) }.ifEmpty { if (full) usable(FALLBACK_DNS) else emptyList() }
        // DNS servers and the tunnel gateways must stay inside even if they sit in a LAN or Iranian range.
        val mustInclude = (dns + spec.addresses.mapNotNull(::gatewayOf)).distinct()
        val allowedWithDns = spec.routes + dns.filter { ip -> spec.routes.none { it.contains(ip) } && o.customDns.isNotEmpty() }
            .map { IpNetwork(it, it.bitLength) }
        // Private networks the config names itself (an office, a home server) are what it is for:
        // "allow local network" only takes out the ones a catch-all route swallowed.
        val lan = if (!o.bypassLan) emptyList() else {
            val all = Routes.LAN_V4 + Routes.LAN_V6
            Routes.subtract(all, spec.routes.filter { r -> all.any { it.contains(r) } })
        }

        val routes: List<IpNetwork>
        val excluded: List<IpNetwork>
        if (o.canExcludeRoutes) {
            routes = Routes.normalize(allowedWithDns)
            // An exclusion containing a must-include address is carved around it.
            excluded = Routes.subtract(o.directRanges + lan, mustInclude.map { IpNetwork(it, it.bitLength) })
                .filter { e -> routes.any { r -> r.contains(e) || e.contains(r) } }
        } else {
            routes = routesAround(o.directRanges, o.maxRoutes) { Routes.compute(allowedWithDns, bypassLan = false, it + lan, mustInclude) }
            excluded = emptyList()
        }

        val allowed: List<String>
        val disallowed: List<String>
        when (o.appFilter) {
            AppFilter.ALL -> {
                allowed = emptyList(); disallowed = emptyList()
            }
            AppFilter.ONLY -> {
                allowed = (o.apps + o.ownPackage).filter { it.isNotBlank() }.sorted()
                disallowed = emptyList()
            }
            AppFilter.EXCEPT -> {
                allowed = emptyList()
                disallowed = (o.apps - o.ownPackage).filter { it.isNotBlank() }.sorted()
            }
        }
        return TunPlan(
            addresses = spec.addresses,
            dns = dns,
            searchDomains = spec.searchDomains,
            mtu = spec.mtu.coerceIn(if (hasV6) MIN_MTU_V6 else MIN_MTU, MAX_MTU),
            routes = routes,
            excludedRoutes = excluded,
            allowedApps = allowed,
            disallowedApps = disallowed,
            allowV4 = !hasV4 && !full,
            allowV6 = !hasV6 && !full,
        )
    }

    /** True when the routes carry most of the internet, as a default route or as many pieces of it. */
    fun coversInternet(routes: List<IpNetwork>): Boolean = listOf(false, true).any { v6 ->
        val bits = if (v6) 128 else 32
        Routes.normalize(routes.filter { it.isV4 != v6 })
            .fold(BigInteger.ZERO) { sum, n -> sum + BigInteger.ONE.shiftLeft(bits - n.prefix) } >= BigInteger.ONE.shiftLeft(bits - 1)
    }

    /** First host of the interface subnet (e.g. 10.8.0.1 for 10.8.0.2/24); null for host routes. */
    fun gatewayOf(addr: IpNetwork): IpAddress? {
        val hostBits = addr.address.bitLength - addr.prefix
        if (hostBits < 2) return null
        val first = addr.network.toBigInteger().add(BigInteger.ONE)
        return IpAddress.fromBigInteger(first, addr.address.isV6).takeIf { it != addr.address }
    }
}
