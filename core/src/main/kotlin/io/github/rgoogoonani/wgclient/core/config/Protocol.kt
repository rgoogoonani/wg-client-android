package io.github.rgoogoonani.wgclient.core.config

/** Tunnel protocol of a stored config. */
enum class Protocol(val id: String) {
    AMNEZIAWG("awg"),
    WIREGUARD("wg"),
    OPENVPN("ovpn");

    /** WireGuard and AmneziaWG share the same engine. */
    val usesAwgEngine: Boolean get() = this != OPENVPN

    companion object {
        fun fromId(id: String): Protocol = entries.firstOrNull { it.id == id } ?: AMNEZIAWG
    }
}
