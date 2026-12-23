package io.github.rgoogoonani.wgclient.quality

import android.content.Context
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import io.github.rgoogoonani.wgclient.BuildConfig
import io.github.rgoogoonani.wgclient.core.config.Protocol
import io.github.rgoogoonani.wgclient.core.config.ovpn.OvpnProfile
import io.github.rgoogoonani.wgclient.core.config.wg.WgParser
import io.github.rgoogoonani.wgclient.core.config.wg.WgUapi
import io.github.rgoogoonani.wgclient.core.engine.MeasureOptions
import io.github.rgoogoonani.wgclient.core.engine.MeasureRequest
import io.github.rgoogoonani.wgclient.core.engine.MeasureTarget
import io.github.rgoogoonani.wgclient.core.engine.ProbeRequest
import io.github.rgoogoonani.wgclient.core.engine.ProbeResult
import io.github.rgoogoonani.wgclient.core.engine.TargetResult
import io.github.rgoogoonani.wgclient.core.net.IpAddress
import io.github.rgoogoonani.wgclient.core.vpn.TunSpec
import io.github.rgoogoonani.wgclient.data.TestSummary
import io.github.rgoogoonani.wgclient.data.VpnConfig
import io.github.rgoogoonani.wgclient.engine.EngineState
import io.github.rgoogoonani.wgclient.engine.TunHost
import io.github.rgoogoonani.wgclient.engine.awg.AwgEngine
import io.github.rgoogoonani.wgclient.engine.awg.AwgNative
import io.github.rgoogoonani.wgclient.engine.ovpn.OpenVpnEngine
import io.github.rgoogoonani.wgclient.util.LogStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileDescriptor
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tests configs without connecting them: each probe brings up its own
 * userspace tunnel (AmneziaWG) or OpenVPN process wired to a socketpair, and
 * measures real delay plus ICMP/TCP/UDP pings to the given targets through it.
 * The config that is connected right now is measured through the live tunnel
 * instead (a second session with the same keys would disturb it).
 */
class Tester(private val context: Context, private val log: LogStore) {

    /** Neutral targets for the general "how good is this config" test. */
    val internetTargets = listOf(
        MeasureTarget("1.1.1.1", tcpPorts = listOf(443), icmp = true),
        MeasureTarget("8.8.8.8", tcpPorts = listOf(443), icmp = true),
    )

    private val probeCounter = AtomicInteger()

    suspend fun testAll(
        configs: List<VpnConfig>,
        targets: List<MeasureTarget>,
        connectedId: Long?,
        withDelay: Boolean,
        parallel: Int = 3,
        onResult: suspend (VpnConfig, ProbeResult) -> Unit,
    ) = coroutineScope {
        val sem = Semaphore(parallel)
        configs.map { c ->
            async {
                sem.withPermit {
                    val r = test(c, targets, connectedId == c.id, withDelay)
                    onResult(c, r)
                }
            }
        }.awaitAll()
    }

    suspend fun test(c: VpnConfig, targets: List<MeasureTarget>, isConnected: Boolean, withDelay: Boolean): ProbeResult =
        withContext(Dispatchers.IO) {
            if (!AwgNative.loaded) return@withContext ProbeResult(error = "engine missing", errorKind = "config")
            try {
                when {
                    isConnected -> live(targets)
                    c.protocol == Protocol.OPENVPN -> openVpnProbe(c, targets, withDelay)
                    else -> awgProbe(c, targets, withDelay)
                }
            } catch (e: Exception) {
                ProbeResult(error = e.message ?: e.javaClass.simpleName, errorKind = "config")
            }
        }

    private fun options() = MeasureOptions(icmpCount = 5, udpCount = 5, tcpCount = 3, timeoutMs = 1500)

    private fun live(targets: List<MeasureTarget>): ProbeResult {
        val r = AwgNative.measure(MeasureRequest(targets, options(), bypassVpn = false))
        return ProbeResult(ok = r.error == null, handshakeMs = 0, delayMs = -1, error = r.error, targets = r.targets)
    }

    private fun resolve(host: String): List<IpAddress> = IpAddress.parse(host)?.let { listOf(it) }
        ?: runCatching { InetAddress.getAllByName(host) }.getOrNull().orEmpty()
            .sortedBy { it !is Inet4Address }.mapNotNull { a -> a.hostAddress?.let(IpAddress::parse) }

    private fun awgProbe(c: VpnConfig, targets: List<MeasureTarget>, withDelay: Boolean): ProbeResult {
        val cfg = WgParser.parse(c.body).getOrThrow()
        val uapi = try {
            WgUapi.toUapi(cfg) { resolve(it).firstOrNull() }
        } catch (e: WgUapi.UnresolvedEndpointException) {
            return ProbeResult(error = "DNS: ${e.host}", errorKind = "dns")
        }
        return AwgNative.probe(
            ProbeRequest(
                settings = uapi,
                addresses = cfg.iface.addresses.map { it.toString() },
                dns = cfg.iface.dnsServers.map { it.toString() }.ifEmpty { listOf("1.1.1.1") },
                mtu = cfg.iface.mtu ?: AwgEngine.DEFAULT_MTU,
                url = if (withDelay) DELAY_URL else "",
                timeoutMs = 8000,
                targets = targets,
                options = options(),
            )
        )
    }

    private suspend fun openVpnProbe(c: VpnConfig, targets: List<MeasureTarget>, withDelay: Boolean): ProbeResult {
        val profile = OvpnProfile.build(c.body)
        val a = FileDescriptor()
        val b = FileDescriptor()
        Os.socketpair(OsConstants.AF_UNIX, OsConstants.SOCK_DGRAM, 0, a, b)
        val ours = ParcelFileDescriptor.dup(b).also { Os.close(b) }
        val theirs = ParcelFileDescriptor.dup(a).also { Os.close(a) }
        val tunSpec = CompletableDeferred<TunSpec>()
        val connected = CompletableDeferred<Boolean>()
        val host = object : TunHost {
            override fun openTun(spec: TunSpec): ParcelFileDescriptor {
                tunSpec.complete(spec)
                return ParcelFileDescriptor.dup(theirs.fileDescriptor)
            }
            override fun protect(fd: Int) = AwgNative.protect(fd)
            override fun resolve(host: String) = this@Tester.resolve(host)
            override fun log(line: String) = log.add("probe", line)
        }
        val workDir = File(context.noBackupFilesDir, "probe-${probeCounter.incrementAndGet()}")
        val engine = OpenVpnEngine(
            executable = File(context.applicationInfo.nativeLibraryDir, "libovpnexec.so"),
            workDir = workDir,
            profile = profile,
            username = c.username ?: profile.embeddedUsername,
            password = c.password ?: profile.embeddedPassword,
            guiVersion = "GreenPingClient-${BuildConfig.VERSION_NAME}",
        )
        val started = System.currentTimeMillis()
        try {
            engine.start(host) { s ->
                when (s) {
                    EngineState.Connected -> connected.complete(true)
                    is EngineState.Failed -> connected.complete(false)
                    else -> Unit
                }
            }
            val ok = withTimeoutOrNull(20_000) { connected.await() } ?: false
            if (!ok) return ProbeResult(error = "no answer", errorKind = "handshake")
            val handshakeMs = System.currentTimeMillis() - started
            val tun = tunSpec.await()
            val r = AwgNative.probeFd(
                ours.detachFd(),
                ProbeRequest(
                    addresses = tun.addresses.map { it.toString() },
                    dns = tun.dns.map { it.toString() }.ifEmpty { listOf("1.1.1.1") },
                    mtu = tun.mtu,
                    url = if (withDelay) DELAY_URL else "",
                    timeoutMs = 8000,
                    targets = targets,
                    options = options(),
                )
            )
            return r.copy(handshakeMs = handshakeMs)
        } finally {
            engine.stop()
            // It holds the config with its keys.
            workDir.deleteRecursively()
            runCatching { theirs.close() }
            runCatching { ours.close() }
        }
    }

    companion object {
        const val DELAY_URL = "http://cp.cloudflare.com/generate_204"

        /** Turns a probe into the summary stored on the config (best target wins). */
        fun summarize(r: ProbeResult, now: Long = System.currentTimeMillis()): TestSummary {
            val best: TargetResult? = r.targets.filter { it.reachable }.minByOrNull { it.scoreMs }
            val stats = best?.chosen
            return when {
                best != null && stats != null -> TestSummary(best.scoreMs, stats.jitterMs, stats.lossPct, now, null)
                r.ok && r.delayMs >= 0 -> TestSummary(r.delayMs.toDouble(), 0.0, 0.0, now, null)
                else -> TestSummary(-1.0, 0.0, 100.0, now, r.errorKind ?: r.error ?: "unreachable")
            }
        }
    }
}
