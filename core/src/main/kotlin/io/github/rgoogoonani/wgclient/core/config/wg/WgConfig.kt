package io.github.rgoogoonani.wgclient.core.config.wg

import io.github.rgoogoonani.wgclient.core.config.ConfigIssue
import io.github.rgoogoonani.wgclient.core.net.IpAddress
import io.github.rgoogoonani.wgclient.core.net.IpNetwork

/** Host and port of a peer; [host] may be a DNS name or an IP literal. */
data class Endpoint(val host: String, val port: Int) {
    val isIpLiteral: Boolean get() = IpAddress.parse(host) != null

    /** "host:port" with brackets for IPv6 literals. */
    override fun toString(): String =
        if (host.contains(':')) "[$host]:$port" else "$host:$port"

    companion object {
        fun parse(text: String): Endpoint? {
            val s = text.trim()
            if (s.isEmpty()) return null
            val host: String
            val portStr: String
            if (s.startsWith("[")) {
                val end = s.indexOf(']')
                if (end < 0 || end + 1 >= s.length || s[end + 1] != ':') return null
                host = s.substring(1, end)
                portStr = s.substring(end + 2)
                if (IpAddress.parse(host)?.isV6 != true) return null
            } else {
                val colon = s.lastIndexOf(':')
                if (colon <= 0) return null
                host = s.substring(0, colon)
                portStr = s.substring(colon + 1)
                if (host.contains(':')) return null // bare IPv6 without brackets
                if (!isValidHost(host)) return null
            }
            if (portStr.isEmpty() || portStr.length > 5 || !portStr.all { it in '0'..'9' }) return null
            val port = portStr.toInt()
            if (port !in 1..65535) return null
            return Endpoint(host, port)
        }

        fun isValidHost(host: String): Boolean {
            if (IpAddress.parse(host) != null) return true
            if (host.isEmpty() || host.length > 253) return false
            // A purely numeric dotted string that is not a valid IPv4 is an error, not a hostname.
            if (host.all { it.isDigit() || it == '.' }) return false
            return host.trimEnd('.').split('.').all { label ->
                label.isNotEmpty() && label.length <= 63 &&
                    label.all { it.isLetterOrDigit() || it == '-' || it == '_' } &&
                    !label.startsWith('-') && !label.endsWith('-')
            }
        }
    }
}

data class WgInterface(
    val privateKey: WgKey,
    val addresses: List<IpNetwork>,
    val dnsServers: List<IpAddress> = emptyList(),
    val dnsSearchDomains: List<String> = emptyList(),
    val mtu: Int? = null,
    val listenPort: Int? = null,
    /** Normalized AmneziaWG parameters (only those present). */
    val awg: Map<AwgParam, String> = emptyMap(),
    val includedApplications: List<String> = emptyList(),
    val excludedApplications: List<String> = emptyList(),
)

data class WgPeer(
    val publicKey: WgKey,
    val presharedKey: WgKey? = null,
    val endpoint: Endpoint? = null,
    val allowedIps: List<IpNetwork> = emptyList(),
    /** Seconds, or an AWG 3 range "a-b". */
    val persistentKeepalive: String? = null,
)

data class WgConfig(
    val iface: WgInterface,
    val peers: List<WgPeer>,
    val warnings: List<ConfigIssue> = emptyList(),
) {
    /** True when any AmneziaWG obfuscation is configured. */
    val isAmnezia: Boolean get() = iface.awg.isNotEmpty()

    /** Highest AmneziaWG feature level used, e.g. "1.0", "2.0", "3.1"; null for plain WireGuard. */
    val awgLevel: String?
        get() {
            if (iface.awg.isEmpty()) return null
            var level = iface.awg.keys.maxOf { it.since }
            // Ranges in H1..H4 are an AmneziaWG 2.0 feature.
            if (level < "2.0" && listOf(AwgParam.H1, AwgParam.H2, AwgParam.H3, AwgParam.H4)
                    .any { iface.awg[it]?.contains('-') == true }
            ) level = "2.0"
            return level
        }

    /** Routes the tunnel should carry, deduplicated, from all peers. */
    val allowedIps: List<IpNetwork> get() = peers.flatMap { it.allowedIps }.distinct()

    /** True when the tunnel captures all IPv4 traffic. */
    val isFullTunnelV4: Boolean get() = allowedIps.any { it.isV4 && it.prefix == 0 }
}
