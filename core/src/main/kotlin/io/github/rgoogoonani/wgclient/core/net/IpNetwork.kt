package io.github.rgoogoonani.wgclient.core.net

import java.math.BigInteger

/** An address with a prefix length, e.g. `10.8.0.2/32` or `::/0`. */
data class IpNetwork(val address: IpAddress, val prefix: Int) : Comparable<IpNetwork> {

    init {
        require(prefix in 0..address.bitLength) { "prefix $prefix out of range for $address" }
    }

    val isV4: Boolean get() = address.isV4

    /** The network address with host bits cleared. */
    val network: IpAddress
        get() = IpAddress.fromBigInteger(first, address.isV6)

    internal val first: BigInteger
        get() {
            val bits = address.bitLength
            val mask = if (prefix == 0) BigInteger.ZERO
            else BigInteger.ONE.shiftLeft(bits).subtract(BigInteger.ONE)
                .xor(BigInteger.ONE.shiftLeft(bits - prefix).subtract(BigInteger.ONE))
            return address.toBigInteger().and(mask)
        }

    internal val last: BigInteger
        get() = first.add(BigInteger.ONE.shiftLeft(address.bitLength - prefix)).subtract(BigInteger.ONE)

    fun contains(ip: IpAddress): Boolean {
        if (ip.isV4 != address.isV4) return false
        val v = ip.toBigInteger()
        return v >= first && v <= last
    }

    fun contains(other: IpNetwork): Boolean =
        other.isV4 == isV4 && other.prefix >= prefix && contains(other.address)

    /** Canonical form with host bits cleared, used for routes. */
    fun canonical(): IpNetwork = IpNetwork(network, prefix)

    /** Netmask for IPv4 (e.g. 255.255.255.0); null for IPv6. */
    fun netmaskV4(): String? {
        if (!isV4) return null
        val m = if (prefix == 0) 0L else (0xffffffffL shl (32 - prefix)) and 0xffffffffL
        return "${m shr 24 and 0xff}.${m shr 16 and 0xff}.${m shr 8 and 0xff}.${m and 0xff}"
    }

    override fun toString(): String = "$address/$prefix"

    override fun compareTo(other: IpNetwork): Int {
        val c = address.compareTo(other.address)
        return if (c != 0) c else prefix.compareTo(other.prefix)
    }

    companion object {
        /** Parses `addr/prefix` or a bare address (full-length prefix). */
        fun parse(text: String): IpNetwork? {
            val s = text.trim()
            val slash = s.lastIndexOf('/')
            if (slash < 0) {
                val ip = IpAddress.parse(s) ?: return null
                return IpNetwork(ip, ip.bitLength)
            }
            val ip = IpAddress.parse(s.substring(0, slash)) ?: return null
            val p = s.substring(slash + 1).trim()
            if (p.isEmpty() || !p.all { it in '0'..'9' } || p.length > 3) return null
            val prefix = p.toInt()
            if (prefix > ip.bitLength) return null
            return IpNetwork(ip, prefix)
        }

        fun parseOrThrow(text: String): IpNetwork =
            parse(text) ?: throw IllegalArgumentException("Not a network: $text")

        /** Converts "10.0.0.0 255.255.255.0" (OpenVPN style) to a network. */
        fun fromNetmask(address: String, netmask: String): IpNetwork? {
            val ip = IpAddress.parse(address) ?: return null
            val mask = IpAddress.parse(netmask) ?: return null
            if (!ip.isV4 || !mask.isV4) return null
            val m = mask.toBigInteger().toLong()
            val prefix = java.lang.Long.bitCount(m)
            // Only contiguous masks are valid.
            val expected = if (prefix == 0) 0L else (0xffffffffL shl (32 - prefix)) and 0xffffffffL
            if (m != expected) return null
            return IpNetwork(ip, prefix)
        }
    }
}
