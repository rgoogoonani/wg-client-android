package io.github.rgoogoonani.wgclient.engine.awg

import io.github.rgoogoonani.wgclient.core.config.wg.WgConfig
import io.github.rgoogoonani.wgclient.core.config.wg.WgUapi
import io.github.rgoogoonani.wgclient.core.net.IpAddress
import io.github.rgoogoonani.wgclient.engine.EngineError
import io.github.rgoogoonani.wgclient.engine.EngineException
import io.github.rgoogoonani.wgclient.engine.EngineState
import io.github.rgoogoonani.wgclient.engine.Traffic
import io.github.rgoogoonani.wgclient.engine.TunHost
import io.github.rgoogoonani.wgclient.core.vpn.TunSpec
import io.github.rgoogoonani.wgclient.engine.TunnelEngine

/** WireGuard and AmneziaWG (up to 3.1) through libawg. */
class AwgEngine(private val name: String, private val config: WgConfig) : TunnelEngine {
    @Volatile
    private var handle = -1

    @Volatile
    override var serverAddresses: List<IpAddress> = emptyList()
        private set

    override fun start(host: TunHost, onState: (EngineState) -> Unit) {
        if (!AwgNative.loaded) throw EngineException(EngineError.ENGINE_MISSING)
        val resolved = ArrayList<IpAddress>()
        val uapi = try {
            WgUapi.toUapi(config) { h -> (IpAddress.parse(h) ?: host.resolve(h).firstOrNull())?.also { resolved += it } }
        } catch (e: WgUapi.UnresolvedEndpointException) {
            throw EngineException(EngineError.DNS, e.host)
        }
        serverAddresses = resolved.distinct()
        val spec = TunSpec(
            addresses = config.iface.addresses,
            dns = config.iface.dnsServers,
            searchDomains = config.iface.dnsSearchDomains,
            mtu = config.iface.mtu ?: DEFAULT_MTU,
            routes = config.allowedIps,
            serverAddresses = serverAddresses,
        )
        val pfd = host.openTun(spec) ?: throw EngineException(EngineError.PERMISSION)
        val h = AwgNative.turnOn(name, pfd.detachFd(), uapi)
        if (h < 0) throw EngineException(EngineError.CONFIG, AwgNative.lastError())
        handle = h
        host.log("AmneziaWG engine ${AwgNative.version()} up (${config.awgLevel ?: "WireGuard"})")
        onState(EngineState.Connecting)
    }

    override fun stop() {
        val h = handle
        handle = -1
        if (h >= 0) AwgNative.turnOff(h)
    }

    override fun traffic(): Traffic? {
        val h = handle
        if (h < 0) return null
        val dump = AwgNative.config(h) ?: return null
        val stats = WgUapi.parseStats(dump)
        return Traffic(
            stats.sumOf { it.rxBytes }, stats.sumOf { it.txBytes }, stats.maxOfOrNull { it.lastHandshakeMillis } ?: 0,
            WgUapi.unansweredHandshakes(dump), stats.size,
        )
    }

    override fun networkChanged() {
        val h = handle
        if (h >= 0) AwgNative.bindUpdate(h)
    }

    companion object {
        const val DEFAULT_MTU = 1280
    }
}
