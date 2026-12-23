package io.github.rgoogoonani.wgclient.quality

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import androidx.annotation.VisibleForTesting
import io.github.rgoogoonani.wgclient.core.config.Protocol
import io.github.rgoogoonani.wgclient.core.config.ovpn.OvpnProfile
import io.github.rgoogoonani.wgclient.core.config.wg.WgParser
import io.github.rgoogoonani.wgclient.core.engine.SampleRequest
import io.github.rgoogoonani.wgclient.core.net.IpAddress
import io.github.rgoogoonani.wgclient.core.net.IpNetwork
import io.github.rgoogoonani.wgclient.core.net.IranRanges
import io.github.rgoogoonani.wgclient.core.quality.Diagnoser
import io.github.rgoogoonani.wgclient.core.quality.Diagnosis
import io.github.rgoogoonani.wgclient.core.quality.Hop
import io.github.rgoogoonani.wgclient.core.quality.RollingWindow
import io.github.rgoogoonani.wgclient.core.quality.WindowStats
import io.github.rgoogoonani.wgclient.core.vpn.TunPlanner
import io.github.rgoogoonani.wgclient.data.VpnConfig
import io.github.rgoogoonani.wgclient.engine.awg.AwgNative
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress

/** How a hop is measured once a working method was found. */
data class Probe(val host: String, val method: String, val port: Int = 0, val bypassVpn: Boolean, val label: String) {
    val viaTunnel: Boolean get() = !bypassVpn
}

data class HopState(
    val hop: Hop,
    val probe: Probe?,
    val stats: WindowStats,
    val remote: Boolean,
    val samples: List<Double?>,
    /** True when no method answered (host unreachable or not applicable). */
    val unreachable: Boolean = false,
)

data class LineState(
    val hops: Map<Hop, HopState> = emptyMap(),
    val diagnosis: Diagnosis = Diagnosis.MEASURING,
    val onWifi: Boolean = false,
    val running: Boolean = false,
)

/** What the monitor should look at; supplied by the caller each time it starts. */
data class MonitorTargets(
    val config: VpnConfig?,
    val connected: Boolean,
    /** Live endpoint IPs from the running engine (preferred over resolving the config). */
    val serverAddresses: List<IpAddress>,
    val tunnelGateway: IpAddress?,
    val gameHost: String?,
    val gameLabel: String?,
)

/**
 * Line quality monitor: you -> router -> Iranian internet -> VPN server ->
 * internet via the VPN (-> game server). One sample per hop per interval,
 * 60-sample windows, colors and the diagnosis come from core.
 */
class LineMonitor(private val context: Context, private val iranRanges: () -> List<IpNetwork>) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(LineState())
    val state: StateFlow<LineState> = _state.asStateFlow()
    private var job: Job? = null
    private var holders = 0
    private var full = false

    /** Ping to the VPN server (or the game in gaming mode) for the notification. */
    fun latestVpnPing(): Double? {
        val s = _state.value
        val hop = s.hops[Hop.GAME] ?: s.hops[Hop.VPN_SERVER] ?: return null
        // A median of old samples would hide that nothing answers any more.
        if (hop.samples.takeLast(SILENT_SAMPLES).all { it == null }) return null
        return hop.stats.medianMs
    }

    /**
     * Starts (or restarts with new targets). [fullView] samples every hop each
     * second for the monitor screen; otherwise only the VPN server and game
     * hops every 5 seconds (notification).
     */
    @Synchronized
    fun start(targets: MonitorTargets, fullView: Boolean) {
        holders++
        full = full || fullView
        restart(targets)
    }

    @Synchronized
    fun update(targets: MonitorTargets) {
        if (holders > 0) restart(targets)
    }

    @Synchronized
    fun stop(fullView: Boolean) {
        holders = (holders - 1).coerceAtLeast(0)
        if (fullView) full = false
        if (holders == 0) {
            job?.cancel()
            job = null
            _state.value = _state.value.copy(running = false)
        }
    }

    /** Off in JVM tests and screenshots, where there is no native engine; state comes from [show]. */
    @VisibleForTesting
    internal var sampling = true

    @VisibleForTesting
    internal fun show(state: LineState) {
        _state.value = state
    }

    /** Like [update], unless the monitor was stopped a moment ago. */
    @Synchronized
    private fun renew(t: MonitorTargets) {
        if (job != null) restart(t)
    }

    private fun restart(t: MonitorTargets) {
        job?.cancel()
        if (!sampling) return
        val fullNow = full
        job = scope.launch {
            val windows = HashMap<Hop, RollingWindow>()
            val probes = HashMap<Hop, Probe?>()
            val remote = HashMap<Hop, Boolean>()
            val hops = buildList {
                if (fullNow) {
                    // Mobile data has no router to ping: leave the hop out rather than show it as dead.
                    if (isOnWifi()) add(Hop.ROUTER)
                    add(Hop.IRAN)
                }
                if (t.config != null || t.serverAddresses.isNotEmpty()) add(Hop.VPN_SERVER)
                if (fullNow && t.connected) add(Hop.VIA_VPN)
                if (t.connected && t.gameHost != null) add(Hop.GAME)
            }
            val iran = iranRanges()
            for (hop in hops) {
                windows[hop] = RollingWindow(60)
                val p = discover(hop, t)
                probes[hop] = p
                remote[hop] = when (hop) {
                    Hop.ROUTER, Hop.IRAN -> false
                    Hop.VPN_SERVER -> p?.host?.let { IpAddress.parse(it) }?.let { !IranRanges.contains(iran, it) } ?: true
                    Hop.VIA_VPN, Hop.GAME -> true
                }
                publish(hops, windows, probes, remote)
            }
            val interval = if (fullNow) 1000L else 5000L
            val power = context.getSystemService(PowerManager::class.java)
            val network = underlyingNetwork()
            var seq = 0
            while (isActive) {
                // Nobody sees the notification's ping while the screen is off; measuring would only keep the radio awake.
                if (!fullNow && !power.isInteractive) {
                    delay(interval)
                    continue
                }
                seq++
                if (underlyingNetwork().let { it != null && it != network }) {
                    // Wi-Fi to mobile data or back: other router, other way to the server.
                    renew(t)
                    return@launch
                }
                for (hop in hops) {
                    val p = probes[hop]
                    if (p != null) launch { windows[hop]!!.add(sample(p, seq)) }
                    // It may have been down only while the screen opened.
                    else if (seq % RETRY_EVERY == 0) discover(hop, t)?.let { probes[hop] = it }
                }
                delay(interval)
                publish(hops, windows, probes, remote)
            }
        }
        _state.value = _state.value.copy(running = true)
    }

    private fun publish(hops: List<Hop>, w: Map<Hop, RollingWindow>, p: Map<Hop, Probe?>, r: Map<Hop, Boolean>) {
        val states = hops.associateWith { h ->
            val win = w[h] ?: RollingWindow(1)
            HopState(h, p[h], win.stats(), r[h] ?: true, win.values(), unreachable = p.containsKey(h) && p[h] == null)
        }
        val onWifi = isOnWifi()
        val diag = Diagnoser.diagnose(states.filterValues { it.probe != null || it.unreachable }.mapValues { (_, s) ->
            (if (s.unreachable) WindowStats.EMPTY.copy(sent = 60) else s.stats) to s.remote
        }, onWifi)
        _state.value = LineState(states, diag, onWifi, running = true)
    }

    private fun sample(p: Probe, seq: Int): Double? {
        val r = AwgNative.sample(SampleRequest(p.host, p.method, p.port, p.bypassVpn, timeoutMs = 1000, seq = seq))
        return r.rttMs.takeIf { r.ok }
    }

    /** Tries ICMP, then TCP ports (a reset counts), then the tunnel gateway. */
    private suspend fun discover(hop: Hop, t: MonitorTargets): Probe? = withContext(Dispatchers.IO) {
        fun works(p: Probe): Boolean = (1..3).any { sample(p, it) != null }
        when (hop) {
            Hop.ROUTER -> routerGateway()?.let { gw ->
                Probe(gw, "icmp", bypassVpn = true, label = gw).takeIf(::works)
            }
            Hop.IRAN -> listOf(
                Probe(IRAN_ICMP, "icmp", bypassVpn = true, label = IRAN_ICMP),
                Probe(IRAN_TCP_HOST, "tcp", 443, bypassVpn = true, label = IRAN_TCP_HOST),
            ).firstOrNull(::works)
            Hop.VPN_SERVER -> {
                val (ip, port) = serverOf(t) ?: return@withContext null
                val candidates = buildList {
                    add(Probe(ip, "icmp", bypassVpn = true, label = ip))
                    (listOfNotNull(port) + listOf(443, 22, 80)).distinct().forEach { add(Probe(ip, "tcp", it, bypassVpn = true, label = "$ip:$it")) }
                    if (t.connected && t.tunnelGateway != null) {
                        add(Probe(t.tunnelGateway.toString(), "icmp", bypassVpn = false, label = t.tunnelGateway.toString()))
                    }
                }
                candidates.firstOrNull(::works)
            }
            Hop.VIA_VPN -> listOf(
                Probe(ABROAD_REF, "icmp", bypassVpn = false, label = ABROAD_REF),
                Probe(ABROAD_REF, "tcp", 443, bypassVpn = false, label = ABROAD_REF),
            ).firstOrNull(::works)
            Hop.GAME -> t.gameHost?.let { h ->
                listOf(Probe(h, "icmp", bypassVpn = false, label = t.gameLabel ?: h), Probe(h, "tcp", 443, bypassVpn = false, label = t.gameLabel ?: h))
                    .firstOrNull(::works)
            }
        }
    }

    /** Endpoint IP and port of the config (live addresses win). */
    private fun serverOf(t: MonitorTargets): Pair<String, Int?>? {
        val c = t.config
        val port: Int? = when (c?.protocol) {
            Protocol.OPENVPN -> runCatching { OvpnProfile.build(c.body).remotes.firstOrNull()?.port }.getOrNull()
            null -> null
            else -> WgParser.parse(c.body).config?.peers?.firstOrNull()?.endpoint?.port
        }
        t.serverAddresses.firstOrNull()?.let { return it.toString() to port }
        val host = when (c?.protocol) {
            Protocol.OPENVPN -> runCatching { OvpnProfile.build(c.body).remotes.firstOrNull()?.host }.getOrNull()
            null -> null
            else -> WgParser.parse(c.body).config?.peers?.firstOrNull()?.endpoint?.host
        } ?: return null
        val ip = IpAddress.parse(host)?.toString()
            ?: runCatching { InetAddress.getAllByName(host).firstOrNull { it is Inet4Address }?.hostAddress }.getOrNull()
            ?: return null
        return ip to port
    }

    private fun underlyingNetwork(): android.net.Network? {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        // Without a VPN it is simply the active one; under a VPN prefer what Android would
        // use, because Wi-Fi and mobile data are often both up.
        @Suppress("DEPRECATION")
        return cm.allNetworks.mapNotNull { n -> cm.getNetworkCapabilities(n)?.let { n to it } }
            .filter { (_, c) -> c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) }
            .minByOrNull { (_, c) ->
                (if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 0 else 10) + when {
                    c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 0
                    c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 1
                    else -> 2
                }
            }?.first
    }

    private fun isOnWifi(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val n = underlyingNetwork() ?: return false
        val caps = cm.getNetworkCapabilities(n) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    /** The Wi-Fi/Ethernet router; mobile data has no pingable gateway. */
    private fun routerGateway(): String? {
        if (!isOnWifi()) return null
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val lp = cm.getLinkProperties(underlyingNetwork() ?: return null) ?: return null
        return lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
    }

    companion object {
        /** Iranian reference hop shared with the Windows client. */
        const val IRAN_ICMP = "178.22.122.100"
        const val IRAN_TCP_HOST = "www.aparat.com"
        const val ABROAD_REF = "1.1.1.1"
        private const val SILENT_SAMPLES = 4
        private const val RETRY_EVERY = 20

        fun gatewayFor(c: VpnConfig?): IpAddress? {
            if (c == null || c.protocol == Protocol.OPENVPN) return null
            val addr = WgParser.parse(c.body).config?.iface?.addresses?.firstOrNull { it.isV4 } ?: return null
            return TunPlanner.gatewayOf(addr)
        }
    }
}
