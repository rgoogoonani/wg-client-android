package io.github.rgoogoonani.wgclient.core.config.wg

import java.util.Base64

/** A 32 byte Curve25519 / symmetric key as used by (Amnezia)WireGuard. */
class WgKey private constructor(private val bytes: ByteArray) {

    fun toHex(): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    fun toBase64(): String = Base64.getEncoder().encodeToString(bytes)
    val isZero: Boolean get() = bytes.all { it.toInt() == 0 }

    override fun equals(other: Any?): Boolean = other is WgKey && bytes.contentEquals(other.bytes)
    override fun hashCode(): Int = bytes.contentHashCode()
    override fun toString(): String = toBase64()

    companion object {
        const val LENGTH = 32

        /** Accepts standard base64 (44 chars) or 64 hex characters. */
        fun parse(text: String): WgKey? {
            val s = text.trim()
            if (s.length == 64 && s.all { it.isHexDigitChar() }) {
                val out = ByteArray(LENGTH)
                for (i in 0 until LENGTH) out[i] = s.substring(i * 2, i * 2 + 2).toInt(16).toByte()
                return WgKey(out)
            }
            if (s.length != 44 || !s.endsWith("=")) return null
            val decoded = try {
                Base64.getDecoder().decode(s)
            } catch (_: IllegalArgumentException) {
                // Some generators emit URL-safe base64.
                try { Base64.getUrlDecoder().decode(s) } catch (_: IllegalArgumentException) { return null }
            }
            return if (decoded.size == LENGTH) WgKey(decoded) else null
        }

        fun fromBytes(b: ByteArray): WgKey {
            require(b.size == LENGTH)
            return WgKey(b.copyOf())
        }

        private fun Char.isHexDigitChar() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
    }
}
