package io.github.rgoogoonani.wgclient.core.config.wg

import io.github.rgoogoonani.wgclient.core.net.IpAddress

/**
 * Converts a parsed config into the engine's UAPI "set" format.
 *
 * The engine only accepts IP literals for endpoints, so hostnames must be
 * resolved by the caller (outside the tunnel) and passed via [resolve].
 * The output never contains blank lines: a blank line terminates a UAPI
 * operation early.
 */
object WgUapi {

    class UnresolvedEndpointException(val host: String) : Exception("Cannot resolve $host")

    fun toUapi(config: WgConfig, resolve: (String) -> IpAddress? = { IpAddress.parse(it) }): String {
        val sb = StringBuilder()
        val i = config.iface
        sb.append("private_key=").append(i.privateKey.toHex()).append('\n')
        i.listenPort?.let { sb.append("listen_port=").append(it).append('\n') }
        for (p in AwgParam.entries) {
            val v = i.awg[p] ?: continue
            sb.append(p.uapiName).append('=').append(v).append('\n')
        }
        sb.append("replace_peers=true\n")
        for (peer in config.peers) {
            sb.append("public_key=").append(peer.publicKey.toHex()).append('\n')
            peer.presharedKey?.let { sb.append("preshared_key=").append(it.toHex()).append('\n') }
            peer.endpoint?.let { ep ->
                val ip = resolve(ep.host) ?: throw UnresolvedEndpointException(ep.host)
                sb.append("endpoint=")
                if (ip.isV6) sb.append('[').append(ip).append(']') else sb.append(ip)
                sb.append(':').append(ep.port).append('\n')
            }
            peer.persistentKeepalive?.let { sb.append("persistent_keepalive_interval=").append(it).append('\n') }
            sb.append("replace_allowed_ips=true\n")
            for (a in peer.allowedIps) sb.append("allowed_ip=").append(a).append('\n')
        }
        return sb.toString()
    }

    /** Per-peer counters parsed from a UAPI "get" dump. */
    data class PeerStats(
        val publicKeyHex: String,
        val endpoint: String?,
        val rxBytes: Long,
        val txBytes: Long,
        /** Epoch millis of the latest handshake, 0 if none yet. */
        val lastHandshakeMillis: Long,
    )

    /** Handshakes in a row that got no answer (added to the dump by native/awg). */
    fun unansweredHandshakes(dump: String): Int = dump.lineSequence()
        .firstOrNull { it.startsWith("unanswered_handshakes=") }?.substringAfter('=')?.toIntOrNull() ?: 0

    fun parseStats(dump: String): List<PeerStats> {
        val out = ArrayList<PeerStats>()
        var key: String? = null
        var endpoint: String? = null
        var rx = 0L
        var tx = 0L
        var hsSec = 0L
        var hsNsec = 0L
        fun flush() {
            val k = key ?: return
            out += PeerStats(k, endpoint, rx, tx, hsSec * 1000 + hsNsec / 1_000_000)
        }
        for (line in dump.lineSequence()) {
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val k = line.substring(0, eq)
            val v = line.substring(eq + 1)
            when (k) {
                "public_key" -> {
                    flush()
                    key = v; endpoint = null; rx = 0; tx = 0; hsSec = 0; hsNsec = 0
                }
                "endpoint" -> endpoint = v
                "rx_bytes" -> rx = v.toLongOrNull() ?: 0
                "tx_bytes" -> tx = v.toLongOrNull() ?: 0
                "last_handshake_time_sec" -> hsSec = v.toLongOrNull() ?: 0
                "last_handshake_time_nsec" -> hsNsec = v.toLongOrNull() ?: 0
            }
        }
        flush()
        return out
    }
}
