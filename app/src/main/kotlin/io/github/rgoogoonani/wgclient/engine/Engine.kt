package io.github.rgoogoonani.wgclient.engine

import android.os.ParcelFileDescriptor
import io.github.rgoogoonani.wgclient.core.net.IpAddress
import io.github.rgoogoonani.wgclient.core.vpn.TunSpec

/** What a protocol engine needs from the VPN service. */
interface TunHost {
    /** Creates the tun interface for [spec]; null if the user revoked VPN permission. */
    fun openTun(spec: TunSpec): ParcelFileDescriptor?

    /** Excludes a socket from the VPN. */
    fun protect(fd: Int): Boolean

    /**
     * Resolves a host name outside the VPN (the server must never be looked up
     * through itself); IPv4 first, empty when it fails.
     */
    fun resolve(host: String): List<IpAddress>

    fun log(line: String)
}


data class Traffic(
    val rxBytes: Long,
    val txBytes: Long,
    val lastHandshakeMillis: Long,
    /** WireGuard: handshakes in a row the server did not answer. */
    val unansweredHandshakes: Int = 0,
    val peers: Int = 1,
)

sealed class EngineState {
    data object Connecting : EngineState()
    data object Connected : EngineState()
    data class Reconnecting(val reason: String) : EngineState()
    data class Failed(val error: EngineError, val detail: String? = null) : EngineState()
}

enum class EngineError { CONFIG, AUTH, NEEDS_CREDENTIALS, DNS, PERMISSION, HANDSHAKE_TIMEOUT, ENGINE_MISSING, ENGINE_CRASHED }

class EngineException(val error: EngineError, detail: String? = null) : Exception(detail ?: error.name)

interface TunnelEngine {
    /** Starts the tunnel; returns once the interface is up (not necessarily handshaked). */
    fun start(host: TunHost, onState: (EngineState) -> Unit)

    fun stop()

    fun traffic(): Traffic?

    /** The default network changed: rebind sockets. */
    fun networkChanged()

    /** Endpoint IPs actually in use (after DNS). */
    val serverAddresses: List<IpAddress>
}
