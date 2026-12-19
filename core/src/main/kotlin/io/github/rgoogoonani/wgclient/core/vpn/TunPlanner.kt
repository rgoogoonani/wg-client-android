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
)

object TunPlanner {
    /** Used when a full-tunnel config names no DNS server. */
    val FALLBACK_DNS: List<IpAddress> = listOf("1.1.1.1", "8.8.8.8").map { IpAddress.parseOrThrow(it) }

    const val MIN_MTU = 1280
    const val MAX_MTU = 1500

    fun plan(spec: TunSpec, o: TunOptions): TunPlan {
        val hasV4Default = spec.routes.any { it.isV4 && it.prefix == 0 }
        val dns = o.customDns.ifEmpty { spec.dns }.ifEmpty { if (hasV4Default) FALLBACK_DNS else emptyList() }
        // DNS servers and the tunnel gateways must stay inside even if they sit in a LAN or Iranian range.
        val mustInclude = (dns + spec.addresses.mapNotNull(::gatewayOf)).distinct()
        val allowedWithDns = spec.routes + dns.filter { ip -> spec.routes.none { it.contains(ip) } && o.customDns.isNotEmpty() }
            .map { IpNetwork(it, it.bitLength) }

        val routes: List<IpNetwork>
        val excluded: List<IpNetwork>
        if (o.canExcludeRoutes) {
            routes = Routes.normalize(allowedWithDns)
            val ex = ArrayList<IpNetwork>(o.directRanges)
            if (o.bypassLan) {
                ex += Routes.LAN_V4
                ex += Routes.LAN_V6
            }
            // An exclusion containing a must-include address is carved around it.
            excluded = Routes.subtract(ex, mustInclude.map { IpNetwork(it, it.bitLength) })
                .filter { e -> routes.any { r -> r.contains(e) || e.contains(r) } }
        } else {
            routes = Routes.compute(allowedWithDns, o.bypassLan, o.directRanges, mustInclude)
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
            mtu = spec.mtu.coerceIn(MIN_MTU, MAX_MTU),
            routes = routes,
            excludedRoutes = excluded,
            allowedApps = allowed,
            disallowedApps = disallowed,
        )
    }

    /** First host of the interface subnet (e.g. 10.8.0.1 for 10.8.0.2/24); null for host routes. */
    fun gatewayOf(addr: IpNetwork): IpAddress? {
        val hostBits = addr.address.bitLength - addr.prefix
        if (hostBits < 2) return null
        val first = addr.network.toBigInteger().add(BigInteger.ONE)
        return IpAddress.fromBigInteger(first, addr.address.isV6).takeIf { it != addr.address }
    }
}
