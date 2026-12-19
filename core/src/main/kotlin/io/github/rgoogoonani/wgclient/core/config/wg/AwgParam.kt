package io.github.rgoogoonani.wgclient.core.config.wg

/**
 * AmneziaWG obfuscation parameters of the [Interface] section, in the order
 * they are sent to the engine. Supported up to AmneziaWG 3.1
 * (amneziawg-go/v3). Plain WireGuard configs simply have none of them.
 */
enum class AwgParam(val confName: String, val uapiName: String, val type: Type, val since: String) {
    JC("Jc", "jc", Type.UINT32, "1.0"),
    JMIN("Jmin", "jmin", Type.UINT32, "1.0"),
    JMAX("Jmax", "jmax", Type.UINT32, "1.0"),
    S1("S1", "s1", Type.UINT16, "1.0"),
    S2("S2", "s2", Type.UINT16, "1.0"),
    S3("S3", "s3", Type.UINT16, "2.0"),
    S4("S4", "s4", Type.UINT16, "2.0"),
    H1("H1", "h1", Type.RANGE32, "1.0"),
    H2("H2", "h2", Type.RANGE32, "1.0"),
    H3("H3", "h3", Type.RANGE32, "1.0"),
    H4("H4", "h4", Type.RANGE32, "1.0"),
    I1("I1", "i1", Type.TAGS, "1.5"),
    I2("I2", "i2", Type.TAGS, "1.5"),
    I3("I3", "i3", Type.TAGS, "1.5"),
    I4("I4", "i4", Type.TAGS, "1.5"),
    I5("I5", "i5", Type.TAGS, "1.5"),
    HEADER_PROTECTION_KEY("HeaderProtectionKey", "header_protection_key", Type.KEY, "3.0"),
    CONTENT_PADDING_ADDITION("ContentPaddingAddition", "content_padding_addition", Type.RANGE32, "3.0"),
    REKEY_AFTER_TIME("RekeyAfterTime", "rekey_after_time", Type.RANGE32, "3.0"),
    REKEY_TIMEOUT("RekeyTimeout", "rekey_timeout", Type.RANGE32, "3.0"),
    REJECT_AFTER_TIME("RejectAfterTime", "reject_after_time", Type.RANGE32, "3.0"),
    KEEPALIVE_TIMEOUT("KeepaliveTimeout", "keepalive_timeout", Type.RANGE32, "3.0"),
    MAX_HANDSHAKE_ATTEMPTS("MaxHandshakeAttempts", "max_handshake_attempts", Type.RANGE32, "3.0"),
    RANDOM_TRAILERS("RandomTrailers", "random_trailers", Type.BOOL, "3.1"),
    DISABLE_COOKIES("DisableCookies", "disable_cookies", Type.BOOL, "3.1");

    enum class Type { UINT32, UINT16, RANGE32, TAGS, KEY, BOOL }

    companion object {
        private val byLower = entries.associateBy { it.confName.lowercase() }
        fun fromConfName(name: String): AwgParam? = byLower[name.lowercase()]

        /** Keys from older AmneziaWG releases that the v3 engine no longer accepts. */
        val REMOVED_KEYS = setOf("j1", "j2", "j3", "itime")

        /** Tags understood by the v3 engine inside I1..I5. */
        val SUPPORTED_TAGS = setOf("b", "t", "r", "rc", "rd", "d", "ds", "dz")
    }
}
