package io.github.rgoogoonani.wgclient.core.net

/** iran-ips.txt: one CIDR per line, '#' comments (shared with the Windows client). */
object IranRanges {
    const val URL = "https://raw.githubusercontent.com/rgoogoonani/wg-client/HEAD/iran-ips.txt"

    fun parse(text: String): List<IpNetwork> = text.lineSequence()
        .map { it.substringBefore('#').trim() }
        .filter { it.isNotEmpty() }
        .mapNotNull { IpNetwork.parse(it)?.canonical() }
        .toList()

    /** A usable list has a sane number of IPv4 ranges; guards against a broken download. */
    fun looksValid(nets: List<IpNetwork>): Boolean = nets.count { it.address.isV4 } in 200..20000

    fun contains(nets: List<IpNetwork>, ip: IpAddress): Boolean = nets.any { it.contains(ip) }
}
