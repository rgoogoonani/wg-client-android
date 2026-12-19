package io.github.rgoogoonani.wgclient.core.net

import java.math.BigInteger

/** Route set arithmetic used to build the VpnService routing table. */
object Routes {

    val DEFAULT_V4: IpNetwork = IpNetwork.parseOrThrow("0.0.0.0/0")
    val DEFAULT_V6: IpNetwork = IpNetwork.parseOrThrow("::/0")

    /** Ranges excluded by "Allow local network (LAN) access". */
    val LAN_V4: List<IpNetwork> = listOf(
        "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16",
        "224.0.0.0/4", "240.0.0.0/4",
    ).map(IpNetwork::parseOrThrow)
    val LAN_V6: List<IpNetwork> = listOf("fc00::/7", "fe80::/10", "ff00::/8").map(IpNetwork::parseOrThrow)

    /**
     * Returns the smallest set of CIDR blocks covering [include] minus
     * [exclude]. Both families are handled independently.
     */
    fun subtract(include: List<IpNetwork>, exclude: List<IpNetwork>): List<IpNetwork> {
        val out = ArrayList<IpNetwork>()
        for (v6 in listOf(false, true)) {
            val inc = merge(include.filter { it.isV4 != v6 })
            val exc = merge(exclude.filter { it.isV4 != v6 })
            var ranges = inc
            for (e in exc) {
                val next = ArrayList<Pair<BigInteger, BigInteger>>()
                for (r in ranges) {
                    if (e.second < r.first || e.first > r.second) {
                        next.add(r); continue
                    }
                    if (e.first > r.first) next.add(r.first to e.first.subtract(BigInteger.ONE))
                    if (e.second < r.second) next.add(e.second.add(BigInteger.ONE) to r.second)
                }
                ranges = next
            }
            for (r in ranges) out.addAll(rangeToCidrs(r.first, r.second, v6))
        }
        return out
    }

    /** Merges overlapping/adjacent networks into ranges, sorted. */
    private fun merge(nets: List<IpNetwork>): List<Pair<BigInteger, BigInteger>> {
        val sorted = nets.map { it.first to it.last }.sortedBy { it.first }
        val res = ArrayList<Pair<BigInteger, BigInteger>>()
        for (r in sorted) {
            val lastR = res.lastOrNull()
            if (lastR != null && r.first <= lastR.second.add(BigInteger.ONE)) {
                res[res.lastIndex] = lastR.first to maxOf(lastR.second, r.second)
            } else res.add(r)
        }
        return res
    }

    /** Collapses networks: removes duplicates and networks contained in others. */
    fun normalize(nets: List<IpNetwork>): List<IpNetwork> = subtract(nets, emptyList())

    private fun rangeToCidrs(start: BigInteger, end: BigInteger, v6: Boolean): List<IpNetwork> {
        val bits = if (v6) 128 else 32
        val res = ArrayList<IpNetwork>()
        var cur = start
        while (cur <= end) {
            // Largest block aligned at cur.
            var size = if (cur.signum() == 0) bits else cur.lowestSetBit
            // Shrink until it fits in the range.
            while (size > 0 && cur.add(BigInteger.ONE.shiftLeft(size)).subtract(BigInteger.ONE) > end) size--
            res.add(IpNetwork(IpAddress.fromBigInteger(cur, v6), bits - size))
            cur = cur.add(BigInteger.ONE.shiftLeft(size))
        }
        return res
    }

    /**
     * Builds the tunnel routes.
     *
     * @param allowed networks the tunnel should carry (AllowedIPs / pushed routes)
     * @param bypassLan exclude LAN ranges so local devices stay reachable
     * @param extraExcluded additional networks that must bypass the tunnel
     * @param mustInclude addresses that must stay inside (e.g. tunnel DNS servers)
     */
    fun compute(
        allowed: List<IpNetwork>,
        bypassLan: Boolean,
        extraExcluded: List<IpNetwork> = emptyList(),
        mustInclude: List<IpAddress> = emptyList(),
    ): List<IpNetwork> {
        val exclusions = ArrayList<IpNetwork>(extraExcluded)
        if (bypassLan) {
            exclusions += LAN_V4
            exclusions += LAN_V6
        }
        val base = if (exclusions.isEmpty()) normalize(allowed) else subtract(allowed, exclusions)
        val keep = mustInclude.filter { ip -> allowed.any { it.contains(ip) } && base.none { it.contains(ip) } }
            .map { IpNetwork(it, it.bitLength) }
        return base + keep
    }
}
