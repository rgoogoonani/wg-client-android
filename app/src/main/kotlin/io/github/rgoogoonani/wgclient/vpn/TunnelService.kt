package io.github.rgoogoonani.wgclient.vpn

import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.ServiceCompat
import io.github.rgoogoonani.wgclient.App
import io.github.rgoogoonani.wgclient.BuildConfig
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.core.apps.AppPreset
import io.github.rgoogoonani.wgclient.core.apps.AppPresetMatcher
import io.github.rgoogoonani.wgclient.core.config.Protocol
import io.github.rgoogoonani.wgclient.core.config.ovpn.OvpnProfile
import io.github.rgoogoonani.wgclient.core.config.wg.WgParser
import io.github.rgoogoonani.wgclient.core.net.IpAddress
import io.github.rgoogoonani.wgclient.core.stats.ByteFormat
import io.github.rgoogoonani.wgclient.core.stats.CounterTracker
import io.github.rgoogoonani.wgclient.core.stats.SpeedMeter
import io.github.rgoogoonani.wgclient.core.vpn.AppFilter
import io.github.rgoogoonani.wgclient.core.vpn.TunOptions
import io.github.rgoogoonani.wgclient.core.vpn.TunPlanner
import io.github.rgoogoonani.wgclient.core.vpn.TunSpec
import io.github.rgoogoonani.wgclient.data.AppSettings
import io.github.rgoogoonani.wgclient.data.SplitMode
import io.github.rgoogoonani.wgclient.data.UsageMode
import io.github.rgoogoonani.wgclient.data.VpnConfig
import io.github.rgoogoonani.wgclient.engine.EngineError
import io.github.rgoogoonani.wgclient.engine.EngineException
import io.github.rgoogoonani.wgclient.engine.EngineState
import io.github.rgoogoonani.wgclient.engine.TunHost
import io.github.rgoogoonani.wgclient.engine.TunnelEngine
import io.github.rgoogoonani.wgclient.engine.awg.AwgEngine
import io.github.rgoogoonani.wgclient.engine.awg.AwgNative
import io.github.rgoogoonani.wgclient.engine.ovpn.OpenVpnEngine
import io.github.rgoogoonani.wgclient.ui.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.time.YearMonth

/**
 * The VPN: picks a config (smart connect / failover), starts the engine,
 * counts traffic per config, keeps the notification live and reacts to
 * network changes. While reconnecting the tun stays up, so nothing leaks.
 */
class TunnelService : VpnService(), TunHost {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val graph by lazy { (application as App).graph }
    private var job: Job? = null

    @Volatile private var engine: TunnelEngine? = null
    @Volatile private var current: VpnConfig? = null
    @Volatile private var options = TunOptions()
    @Volatile private var underlying: Network? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        AwgNative.protector = { fd -> protect(fd) }
        registerNetworkWatch()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                job?.cancel()
                job = scope.launch {
                    stopEngine(flush = true)
                    graph.settings.update { it.copy(lastConnectedConfigId = null) }
                    graph.vpn.set(VpnStatus.Idle)
                    stopForegroundAndSelf()
                }
                return START_NOT_STICKY
            }
            else -> {
                // ACTION_CONNECT, always-on start (SERVICE_INTERFACE) or a restart after the process died.
                goForeground(getString(R.string.status_connecting), "")
                val requested = intent?.getLongExtra(EXTRA_CONFIG, -1L)?.takeIf { it >= 0 }
                val prev = job
                job = scope.launch {
                    prev?.cancelAndJoinQuietly()
                    run(requested, alwaysOn = intent?.action != ACTION_CONNECT)
                }
            }
        }
        return START_STICKY
    }

    private suspend fun Job.cancelAndJoinQuietly() {
        cancel()
        runCatching { join() }
    }

    private fun goForeground(title: String, text: String, connected: Boolean = false) {
        val n = Notifications.vpn(this, title, text, connected)
        ServiceCompat.startForeground(
            this, Notifications.ID_VPN, n,
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        )
    }

    private fun stopForegroundAndSelf() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private suspend fun run(requested: Long?, alwaysOn: Boolean) {
        val settings = graph.settings.current()
        val configs = graph.configs.list()
        val startId = requested ?: if (alwaysOn) settings.lastConnectedConfigId else null
        val order = ConnectPlanner.order(configs, settings, startId)
        if (order.isEmpty()) {
            graph.vpn.set(VpnStatus.Failed(null, EngineError.CONFIG, getString(R.string.error_no_config)))
            stopForegroundAndSelf()
            return
        }
        val candidates = if (settings.failover) order.take(MAX_FAILOVER) else order.take(1)
        options = buildOptions(settings)
        var lastError: EngineException? = null
        for ((i, cfg) in candidates.withIndex()) {
            graph.vpn.set(VpnStatus.Connecting(cfg, i + 1))
            goForeground(getString(R.string.status_connecting), cfg.name)
            graph.log.add("vpn", "connecting to ${cfg.name} (${cfg.protocol.id}), attempt ${i + 1}")
            try {
                startEngine(cfg)
                if (awaitConnected(cfg)) {
                    graph.settings.update { it.copy(lastConnectedConfigId = cfg.id, selectedConfigId = cfg.id) }
                    monitor(cfg, settings)
                    return
                }
                lastError = EngineException(EngineError.HANDSHAKE_TIMEOUT)
                graph.log.add("vpn", "${cfg.name}: no answer from the server")
            } catch (e: CancellationException) {
                throw e
            } catch (e: EngineException) {
                lastError = e
                graph.log.add("vpn", "${cfg.name}: ${e.error} ${e.message}")
                if (e.error == EngineError.PERMISSION || e.error == EngineError.NEEDS_CREDENTIALS) break
            } catch (e: Exception) {
                lastError = EngineException(EngineError.ENGINE_CRASHED, e.message)
                graph.log.add("vpn", "${cfg.name}: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        stopEngine(flush = true)
        graph.vpn.set(VpnStatus.Failed(candidates.lastOrNull(), lastError?.error, lastError?.message))
        stopForegroundAndSelf()
    }

    private suspend fun buildOptions(s: AppSettings): TunOptions {
        val customDns = s.customDns.mapNotNull { IpAddress.parse(it) }
        return if (s.mode == UsageMode.GAMING) {
            val game = s.gameId?.let { graph.sharedData.games.value.game(it) }
            // The chosen game; if it is not installed, every installed game (Play category or known list).
            val pkgs = game?.androidPackages.orEmpty().filter { graph.apps.isInstalled(it) }.toMutableSet()
                .ifEmpty { graph.apps.expandPresets(setOf(AppPreset.GAMES.id)).toMutableSet() }
            if (pkgs.isNotEmpty() && s.gamingDiscord) pkgs += AppPresetMatcher.DISCORD.filter { graph.apps.isInstalled(it) }
            if (pkgs.isEmpty()) {
                graph.log.add("vpn", "gaming mode: no game installed, using the whole phone")
                TunOptions(bypassLan = s.bypassLan, customDns = customDns, ownPackage = packageName, canExcludeRoutes = canExclude())
            } else {
                TunOptions(
                    bypassLan = s.bypassLan, customDns = customDns, appFilter = AppFilter.ONLY, apps = pkgs,
                    ownPackage = packageName, canExcludeRoutes = canExclude(),
                )
            }
        } else {
            val apps = s.splitApps + graph.apps.expandPresets(s.splitPresets)
            val filter = when {
                apps.isEmpty() -> AppFilter.ALL
                s.splitMode == SplitMode.ONLY_SELECTED -> AppFilter.ONLY
                s.splitMode == SplitMode.EXCEPT_SELECTED -> AppFilter.EXCEPT
                else -> AppFilter.ALL
            }
            TunOptions(
                bypassLan = s.bypassLan,
                directRanges = if (s.iranDirect) graph.sharedData.iranRanges() else emptyList(),
                customDns = customDns,
                appFilter = filter,
                apps = apps,
                ownPackage = packageName,
                canExcludeRoutes = canExclude(),
            )
        }
    }

    private fun canExclude() = Build.VERSION.SDK_INT >= 33

    private val connectedSignal = java.util.concurrent.atomic.AtomicReference<CompletableDeferred<Unit>?>(null)

    private fun startEngine(cfg: VpnConfig) {
        stopEngine(flush = false)
        current = cfg
        val e: TunnelEngine = when (cfg.protocol) {
            Protocol.OPENVPN -> {
                val profile = OvpnProfile.build(cfg.body)
                OpenVpnEngine(
                    executable = File(applicationInfo.nativeLibraryDir, "libovpnexec.so"),
                    workDir = File(noBackupFilesDir, "ovpn"),
                    profile = profile,
                    username = cfg.username ?: profile.embeddedUsername,
                    password = cfg.password ?: profile.embeddedPassword,
                    guiVersion = "WGClient-${BuildConfig.VERSION_NAME}",
                )
            }
            else -> AwgEngine(cfg.name, WgParser.parse(cfg.body).getOrThrow())
        }
        engine = e
        val signal = CompletableDeferred<Unit>()
        connectedSignal.set(signal)
        e.start(this) { state -> onEngineState(cfg, state) }
    }

    private fun onEngineState(cfg: VpnConfig, state: EngineState) {
        when (state) {
            EngineState.Connected -> connectedSignal.get()?.complete(Unit)
            is EngineState.Reconnecting -> graph.vpn.set(VpnStatus.Reconnecting(cfg, state.reason))
            is EngineState.Failed -> {
                graph.log.add("vpn", "engine failed: ${state.error} ${state.detail.orEmpty()}")
                connectedSignal.get()?.completeExceptionally(EngineException(state.error, state.detail))
                if (graph.vpn.status.value is VpnStatus.Connected) scope.launch { reconnect("engine stopped") }
            }
            EngineState.Connecting -> Unit
        }
    }

    /** WireGuard has no "connected" event: the first handshake is the signal. */
    private suspend fun awaitConnected(cfg: VpnConfig): Boolean {
        val signal = connectedSignal.get() ?: return false
        return withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
            if (cfg.protocol == Protocol.OPENVPN) {
                signal.await()
            } else {
                while (isActive) {
                    if ((engine?.traffic()?.lastHandshakeMillis ?: 0) > 0) break
                    if (signal.isCompleted) signal.await()
                    delay(200)
                }
            }
            true
        } ?: false
    }

    private suspend fun monitor(cfg: VpnConfig, settings: AppSettings) {
        val since = System.currentTimeMillis()
        val gameName = if (settings.mode == UsageMode.GAMING) {
            settings.gameId?.let { graph.sharedData.games.value.game(it)?.name?.pick(graph.language()) }
        } else null
        graph.vpn.set(VpnStatus.Connected(cfg, since, settings.mode, gameName))
        graph.log.add("vpn", "connected: ${cfg.name}")
        val tracker = CounterTracker()
        val speed = SpeedMeter()
        var pendingRx = 0L
        var pendingTx = 0L
        var sessionRx = 0L
        var sessionTx = 0L
        var tick = 0L
        var stale = 0
        while (scope.isActive) {
            delay(1000)
            tick++
            val e = engine ?: return
            val t = e.traffic() ?: continue
            val d = tracker.update(t.rxBytes, t.txBytes)
            val now = System.currentTimeMillis()
            speed.add(d, now)
            pendingRx += d.rx; pendingTx += d.tx
            sessionRx += d.rx; sessionTx += d.tx
            graph.vpn.setLive(LiveStats(speed.rxPerSec, speed.txPerSec, sessionRx, sessionTx, t.lastHandshakeMillis, e.serverAddresses))
            if (tick % FLUSH_EVERY == 0L) {
                graph.usage.add(cfg.id, pendingRx, pendingTx, now)
                pendingRx = 0; pendingTx = 0
            }
            if (tick % 2 == 0L) {
                val ping = graph.lineMonitor.latestVpnPing()
                goForeground(
                    if (gameName != null) getString(R.string.status_connected_game, gameName) else getString(R.string.status_connected),
                    cfg.name + " · " + Notifications.speedText(this, speed.rxPerSec, speed.txPerSec, ping),
                    connected = true,
                )
            }
            if (tick % 60 == 0L) checkCap(cfg, settings)
            // A WireGuard session whose last handshake is older than 3 minutes is dead.
            if (cfg.protocol != Protocol.OPENVPN && t.lastHandshakeMillis > 0 && now - t.lastHandshakeMillis > DEAD_AFTER_MS) {
                if (++stale >= 5 && settings.autoReconnect) {
                    graph.usage.add(cfg.id, pendingRx, pendingTx, now)
                    reconnect("handshake expired")
                    return
                }
            } else stale = 0
        }
    }

    private suspend fun reconnect(reason: String) {
        val cfg = current ?: return
        graph.log.add("vpn", "reconnecting: $reason")
        graph.vpn.set(VpnStatus.Reconnecting(cfg, reason))
        val me = job
        job = scope.launch {
            // Keep the old tun until the new one replaces it: no leak while reconnecting.
            run(cfg.id, alwaysOn = false)
        }
        if (me != null && me != job) me.cancel()
    }

    private suspend fun checkCap(cfg: VpnConfig, settings: AppSettings) {
        val cap = graph.configs.get(cfg.id)?.capBytes ?: return
        if (!settings.capAlerts || cap <= 0) return
        val used = graph.usage.monthTotals()[cfg.id]?.total ?: 0
        val month = YearMonth.now().toString()
        val prefs = getSharedPreferences("cap_alerts", MODE_PRIVATE)
        for (pct in listOf(80, 100)) {
            val key = "${cfg.id}-$month-$pct"
            if (used * 100 >= cap * pct && !prefs.getBoolean(key, false)) {
                prefs.edit().putBoolean(key, true).apply()
                Notifications.alert(
                    this, (cfg.id * 2 + if (pct == 100) 1 else 0).toInt(),
                    getString(if (pct == 100) R.string.cap_reached_title else R.string.cap_warning_title, cfg.name),
                    getString(R.string.cap_text, ByteFormat.format(used), ByteFormat.format(cap)),
                )
            }
        }
    }

    private fun stopEngine(flush: Boolean) {
        val e = engine ?: return
        engine = null
        if (flush) {
            val c = current
            val t = e.traffic()
            if (c != null && t != null) graph.log.add("vpn", "session ended: ${c.name}")
        }
        runCatching { e.stop() }
    }

    // --- TunHost

    override fun openTun(spec: TunSpec): ParcelFileDescriptor? {
        val plan = TunPlanner.plan(spec, options)
        val b = Builder()
            .setSession(current?.name ?: getString(R.string.app_name))
            .setMtu(plan.mtu)
            .setConfigureIntent(
                PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            )
        plan.addresses.forEach { b.addAddress(it.address.toInet(), it.prefix) }
        plan.dns.forEach { b.addDnsServer(it.toInet()) }
        plan.searchDomains.forEach { runCatching { b.addSearchDomain(it) } }
        plan.routes.forEach { b.addRoute(it.address.toInet(), it.prefix) }
        if (Build.VERSION.SDK_INT >= 33) plan.excludedRoutes.forEach { runCatching { b.excludeRoute(IpPrefix(it.address.toInet(), it.prefix)) } }
        plan.allowedApps.forEach { runCatching { b.addAllowedApplication(it) } }
        plan.disallowedApps.forEach { runCatching { b.addDisallowedApplication(it) } }
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
        underlying?.let { b.setUnderlyingNetworks(arrayOf(it)) }
        graph.log.add(
            "vpn",
            "tun: ${plan.addresses.size} addr, ${plan.routes.size} routes, ${plan.excludedRoutes.size} excluded, " +
                "apps +${plan.allowedApps.size}/-${plan.disallowedApps.size}, mtu ${plan.mtu}"
        )
        return b.establish()
    }

    override fun resolve(host: String): IpAddress? {
        val net = underlying
        val all: Array<InetAddress> = runCatching { net?.getAllByName(host) ?: InetAddress.getAllByName(host) }.getOrNull() ?: return null
        val pick = all.firstOrNull { it is Inet4Address } ?: all.firstOrNull() ?: return null
        return IpAddress.parse(pick.hostAddress ?: return null)
    }

    override fun log(line: String) = graph.log.add("engine", line)

    // --- network changes

    private fun registerNetworkWatch() {
        val cm = getSystemService(ConnectivityManager::class.java)
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = changed(network)
            override fun onLost(network: Network) {
                if (network == underlying) changed(null)
            }
        }
        networkCallback = cb
        runCatching { cm.requestNetwork(req, cb) }
    }

    private var lastChange = 0L

    private fun changed(network: Network?) {
        underlying = network
        runCatching { setUnderlyingNetworks(network?.let { arrayOf(it) }) }
        if (network == null) return
        val now = System.currentTimeMillis()
        if (now - lastChange < 500) return
        lastChange = now
        engine?.let { e ->
            graph.log.add("vpn", "network changed, rebinding")
            runCatching { e.networkChanged() }
        }
    }

    override fun onRevoke() {
        graph.log.add("vpn", "VPN permission revoked (another VPN started?)")
        job?.cancel()
        stopEngine(flush = true)
        graph.vpn.set(VpnStatus.Failed(current, EngineError.PERMISSION, getString(R.string.error_revoked)))
        scope.launch { graph.settings.update { it.copy(lastConnectedConfigId = null) } }
        stopForegroundAndSelf()
    }

    override fun onDestroy() {
        networkCallback?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        stopEngine(flush = true)
        if (graph.vpn.status.value.isActive) graph.vpn.set(VpnStatus.Idle)
        AwgNative.protector = null
        runBlocking { runCatching { graph.usage.prune() } }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_CONNECT = "io.github.rgoogoonani.wgclient.CONNECT"
        const val ACTION_DISCONNECT = "io.github.rgoogoonani.wgclient.DISCONNECT"
        const val EXTRA_CONFIG = "config"
        private const val MAX_FAILOVER = 3
        private const val CONNECT_TIMEOUT_MS = 20_000L
        private const val DEAD_AFTER_MS = 200_000L
        private const val FLUSH_EVERY = 5L

    }
}

internal fun IpAddress.toInet(): InetAddress = InetAddress.getByAddress(bytes())
