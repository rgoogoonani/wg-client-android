package io.github.rgoogoonani.wgclient.core.net

import java.math.BigInteger

/**
 * A literal IPv4 or IPv6 address. Parsing never performs DNS lookups, unlike
 * [java.net.InetAddress.getByName], which matters on Android where lookups on
 * the main thread are forbidden and hostnames must never be silently resolved.
 */
class IpAddress private constructor(private val raw: ByteArray) : Comparable<IpAddress> {

    val isV4: Boolean get() = raw.size == 4
    val isV6: Boolean get() = raw.size == 16
    val bitLength: Int get() = raw.size * 8

    fun bytes(): ByteArray = raw.copyOf()

    fun toBigInteger(): BigInteger = BigInteger(1, raw)

    /** True for addresses that never route to the internet (LAN, loopback, link-local). */
    val isPrivateOrLocal: Boolean
        get() = PRIVATE_RANGES.any { it.contains(this) }

    override fun equals(other: Any?): Boolean = other is IpAddress && raw.contentEquals(other.raw)
    override fun hashCode(): Int = raw.contentHashCode()

    override fun compareTo(other: IpAddress): Int {
        if (raw.size != other.raw.size) return raw.size.compareTo(other.raw.size)
        return toBigInteger().compareTo(other.toBigInteger())
    }

    /** Canonical text: dotted quad for IPv4, RFC 5952 for IPv6. */
    override fun toString(): String = if (isV4) {
        raw.joinToString(".") { (it.toInt() and 0xff).toString() }
    } else formatV6(raw)

    companion object {
        fun parse(text: String): IpAddress? {
            val s = text.trim()
            if (s.isEmpty()) return null
            return if (s.contains(':')) parseV6(s) else parseV4(s)
        }

        fun parseOrThrow(text: String): IpAddress =
            parse(text) ?: throw IllegalArgumentException("Not an IP address: $text")

        fun fromBytes(bytes: ByteArray): IpAddress {
            require(bytes.size == 4 || bytes.size == 16) { "bad address length ${bytes.size}" }
            return IpAddress(bytes.copyOf())
        }

        fun fromBigInteger(value: BigInteger, v6: Boolean): IpAddress {
            val len = if (v6) 16 else 4
            val src = value.toByteArray()
            val out = ByteArray(len)
            val copy = minOf(len, src.size)
            System.arraycopy(src, src.size - copy, out, len - copy, copy)
            return IpAddress(out)
        }

        private fun parseV4(s: String): IpAddress? {
            val parts = s.split('.')
            if (parts.size != 4) return null
            val out = ByteArray(4)
            for ((i, p) in parts.withIndex()) {
                if (p.isEmpty() || p.length > 3 || !p.all { it in '0'..'9' }) return null
                // Reject leading zeros ("010") which some parsers read as octal.
                if (p.length > 1 && p[0] == '0') return null
                val v = p.toInt()
                if (v > 255) return null
                out[i] = v.toByte()
            }
            return IpAddress(out)
        }

        private fun parseV6(input: String): IpAddress? {
            var s = input
            if (s.startsWith("[") && s.endsWith("]")) s = s.substring(1, s.length - 1)
            val zone = s.indexOf('%')
            if (zone >= 0) s = s.substring(0, zone)
            if (s.isEmpty()) return null
            val dbl = s.indexOf("::")
            if (dbl >= 0 && s.indexOf("::", dbl + 1) >= 0) return null
            val words = ArrayList<Int>()
            fun parseGroups(part: String, allowV4Tail: Boolean): List<Int>? {
                if (part.isEmpty()) return emptyList()
                val groups = part.split(':')
                val res = ArrayList<Int>()
                for ((i, g) in groups.withIndex()) {
                    if (i == groups.lastIndex && allowV4Tail && g.contains('.')) {
                        val v4 = parseV4(g) ?: return null
                        val b = v4.raw
                        res.add(((b[0].toInt() and 0xff) shl 8) or (b[1].toInt() and 0xff))
                        res.add(((b[2].toInt() and 0xff) shl 8) or (b[3].toInt() and 0xff))
                        continue
                    }
                    if (g.isEmpty() || g.length > 4) return null
                    val v = g.toIntOrNull(16) ?: return null
                    res.add(v)
                }
                return res
            }
            if (dbl >= 0) {
                val head = parseGroups(s.substring(0, dbl), false) ?: return null
                val tail = parseGroups(s.substring(dbl + 2), true) ?: return null
                val missing = 8 - head.size - tail.size
                if (missing < 1) return null
                words.addAll(head)
                repeat(missing) { words.add(0) }
                words.addAll(tail)
            } else {
                val all = parseGroups(s, true) ?: return null
                if (all.size != 8) return null
                words.addAll(all)
            }
            val out = ByteArray(16)
            for (i in 0 until 8) {
                out[i * 2] = (words[i] shr 8).toByte()
                out[i * 2 + 1] = words[i].toByte()
            }
            return IpAddress(out)
        }

        private fun formatV6(b: ByteArray): String {
            val w = IntArray(8) { ((b[it * 2].toInt() and 0xff) shl 8) or (b[it * 2 + 1].toInt() and 0xff) }
            // Longest run of zero words (length >= 2) is compressed to "::".
            var bestStart = -1
            var bestLen = 0
            var i = 0
            while (i < 8) {
                if (w[i] == 0) {
                    var j = i
                    while (j < 8 && w[j] == 0) j++
                    if (j - i > bestLen && j - i >= 2) {
                        bestStart = i; bestLen = j - i
                    }
                    i = j
                } else i++
            }
            val sb = StringBuilder()
            i = 0
            while (i < 8) {
                if (i == bestStart) {
                    sb.append("::")
                    i += bestLen
                    continue
                }
                if (sb.isNotEmpty() && !sb.endsWith(":")) sb.append(':')
                sb.append(Integer.toHexString(w[i]))
                i++
            }
            return sb.toString()
        }

        private val PRIVATE_RANGES by lazy {
            listOf(
                "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "127.0.0.0/8",
                "169.254.0.0/16", "100.64.0.0/10", "fc00::/7", "fe80::/10", "::1/128",
            ).map { IpNetwork.parseOrThrow(it) }
        }
    }
}
