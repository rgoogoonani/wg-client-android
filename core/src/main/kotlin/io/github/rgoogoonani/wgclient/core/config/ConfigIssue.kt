package io.github.rgoogoonani.wgclient.core.config

/**
 * A problem found while reading a config. The UI turns [code] into a
 * localized, beginner friendly sentence; [detail] carries the raw value.
 */
data class ConfigIssue(
    val severity: Severity,
    val code: Code,
    val line: Int? = null,
    val key: String? = null,
    val detail: String? = null,
) {
    enum class Severity { ERROR, WARNING }

    enum class Code {
        EMPTY,
        NOT_A_CONFIG,
        KEY_OUTSIDE_SECTION,
        UNKNOWN_SECTION,
        MALFORMED_LINE,
        UNKNOWN_KEY,
        IGNORED_KEY,
        DEPRECATED_KEY,
        MISSING_PRIVATE_KEY,
        INVALID_KEY,
        MISSING_ADDRESS,
        INVALID_ADDRESS,
        INVALID_DNS,
        INVALID_MTU,
        INVALID_PORT,
        INVALID_NUMBER,
        INVALID_RANGE,
        INVALID_BOOL,
        INVALID_TAGS,
        UNSUPPORTED_TAG,
        HEADERS_OVERLAP,
        JUNK_MIN_GT_MAX,
        HEADER_PROTECTION_NEEDS_PADDING,
        NO_PEERS,
        MISSING_PUBLIC_KEY,
        INVALID_ENDPOINT,
        MISSING_ENDPOINT,
        INVALID_ALLOWED_IPS,
        NO_ALLOWED_IPS,
        DUPLICATE_PEER,

        // OpenVPN
        OVPN_TAP_UNSUPPORTED,
        OVPN_NO_REMOTE,
        OVPN_MISSING_FILE,
        OVPN_UNTERMINATED_BLOCK,
        OVPN_REMOVED_OPTION,
        OVPN_STATIC_KEY_UNSUPPORTED,
        OVPN_NOT_CLIENT,
    }

    val isError: Boolean get() = severity == Severity.ERROR

    override fun toString(): String = buildString {
        append(severity.name.lowercase()).append(": ").append(code.name)
        if (line != null) append(" (line ").append(line).append(')')
        if (key != null) append(" [").append(key).append(']')
        if (detail != null) append(": ").append(detail)
    }
}

/** Thrown when a config cannot be used at all. */
class ConfigException(val issues: List<ConfigIssue>) :
    Exception(issues.filter { it.isError }.joinToString("; ").ifEmpty { "invalid config" }) {
    constructor(issue: ConfigIssue) : this(listOf(issue))
}
