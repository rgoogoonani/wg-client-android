package io.github.rgoogoonani.wgclient.vpn

import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.system.OsConstants
import androidx.core.app.ServiceCompat
import io.github.rgoogoonani.wgclient.App
import io.github.rgoogoonani.wgclient.BuildConfig
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.core.config.Protocol
import io.github.rgoogoonani.wgclient.core.config.ovpn.OvpnManagement
import io.github.rgoogoonani.wgclient.core.config.ovpn.OvpnProfile
import io.github.rgoogoonani.wgclient.core.config.wg.WgParser
import io.github.rgoogoonani.wgclient.core.net.IpAddress
import io.github.rgoogoonani.wgclient.core.stats.ByteFormat
import io.github.rgoogoonani.wgclient.core.stats.CounterTracker
import io.github.rgoogoonani.wgclient.core.stats.SpeedMeter
import io.github.rgoogoonani.wgclient.core.vpn.AppFilter
import io.github.rgoogoonani.wgclient.core.vpn.TunOptions
import io.github.rgoogoonani.wgclient.core.vpn.TunPlan
import io.github.rgoogoonani.wgclient.core.vpn.TunPlanner
import io.github.rgoogoonani.wgclient.core.vpn.TunSpec
import io.github.rgoogoonani.wgclient.data.AppSettings
import io.github.rgoogoonani.wgclient.data.SplitMode
import io.github.rgoogoonani.wgclient.data.UsageMode
import io.github.rgoogoonani.wgclient.data.VpnConfig
import io.github.rgoogoonani.wgclient.engine.EngineError
import io.github.rgoogoonani.wgclient.engine.EngineException
import io.github.rgoogoonani.wgclient.engine.EngineState
import io.github.rgoogoonani.wgclient.engine.Traffic
import io.github.rgoogoonani.wgclient.engine.TunHost
import io.github.rgoogoonani.wgclient.engine.TunnelEngine
import io.github.rgoogoonani.wgclient.engine.awg.AwgEngine
import io.github.rgoogoonani.wgclient.engine.awg.AwgNative
import io.github.rgoogoonani.wgclient.engine.ovpn.OpenVpnEngine
import io.github.rgoogoonani.wgclient.ui.MainActivity
import io.github.rgoogoonani.wgclient.util.AppLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The VPN: picks a config (smart connect / failover), starts the engine,
 * counts traffic per config, keeps the notification live and reacts to
 * network changes. Once connected, the tun stays up until the user
 * disconnects: while engines come and go nothing leaves the phone unprotected.
 */
class TunnelService : VpnService(), TunHost {
    /** Notifications speak the app language, also on Android 12 and older. */
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val graph by lazy { (application as App).graph }

    /** The running command (connect or disconnect); a new one cancels it and waits for it first. */
    private var job: Job? = null
    private var connecting = false

    /** Identifies the newest command: an older one must not end the service under it. */
    @Volatile private var command = Any()
    @Volatile private var lastStartId = 0

    @Volatile private var engine: TunnelEngine? = null
    @Volatile private var current: VpnConfig? = null
    @Volatile private var options = TunOptions()

    /** The app's own handle on the tun, which outlives the engine using it. */
    private var tun: ParcelFileDescriptor? = null
    private var tunPlan: TunPlan? = null

    private val network = MutableStateFlow<Network?>(null)

    /** VPN networks the system has finished setting up, each with its interface. */
    private val vpnNetworks = MutableStateFlow<Set<Pair<Network, String>>>(emptySet())
    private var vpnCallback: ConnectivityManager.NetworkCallback? = null

    /** What [vpnNetworks] held before the last tun was opened; null once the new one is among them. */
    @Volatile private var networksBeforeTun: Set<Pair<Network, String>>? = null
    @Volatile private var tunName: String? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val lookups = Executors.newCachedThreadPool { r -> Thread(r, "dns").apply { isDaemon = true } }
    @Volatile private var lookup: CompletableFuture<List<IpAddress>>? = null

    override fun onCreate() {
        super.onCreate()
        AwgNative.protector = { fd -> protect(fd) }
        registerNetworkWatch()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prev = job
        lastStartId = startId
        // Always-on VPN switched on while connected: nothing to do.
        val restarted = intent?.action != ACTION_CONNECT && intent?.action != ACTION_DISCONNECT
        if (restarted && connecting && prev?.isActive == true) return START_STICKY
        val me = Any()
        command = me
        if (intent?.action == ACTION_DISCONNECT) {
            connecting = false
            graph.vpn.set(VpnStatus.Idle)
            job = scope.launch {
                prev?.cancelAndJoinQuietly()
                closeTunnel()
                graph.vpn.set(VpnStatus.Idle)
                graph.settings.update { it.copy(lastConnectedConfigId = null) }
                runCatching { graph.usage.prune() }
                stopIfLast(me)
            }
            return START_NOT_STICKY
        }
        // ACTION_CONNECT, always-on start (SERVICE_INTERFACE) or a restart after the process died.
        connecting = true
        goForeground(getString(R.string.status_connecting), "")
        ComebackService.start(this)
        val requested = intent?.getLongExtra(EXTRA_CONFIG, -1L)?.takeIf { it >= 0 }
        val unattended = restarted || intent.getBooleanExtra(EXTRA_UNATTENDED, false) == true
        job = scope.launch {
            prev?.cancelAndJoinQuietly()
            run(requested, unattended, me)
        }
        return START_STICKY
    }

    private suspend fun Job.cancelAndJoinQuietly() {
        cancel()
        lookup?.complete(emptyList())
        runCatching { join() }
    }

    private var shown: Triple<String, String, Boolean>? = null

    private fun goForeground(title: String, text: String, connected: Boolean = false) {
        shown = Triple(title, text, connected)
        val n = Notifications.vpn(this, title, text, connected)
        ServiceCompat.startForeground(
            this, Notifications.ID_VPN, n,
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        )
    }

    /** Ends the service, unless another command arrived in the meantime. */
    private fun stopIfLast(me: Any) {
        val start = lastStartId
        if (command === me && stopSelfResult(start)) ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun fail(config: VpnConfig?, error: EngineError?, detail: String?, me: Any) {
        closeTunnel()
        graph.vpn.set(VpnStatus.Failed(config, error, detail))
        stopIfLast(me)
    }

    /**
     * Connects and stays connected. [unattended] starts (boot, always-on, a
     * killed process) and tunnels that were already up keep trying until it
     * works or the user disconnects; otherwise one round is enough to tell
     * the user what is wrong.
     */
    private suspend fun run(requested: Long?, unattended: Boolean, me: Any) {
        var wanted = requested ?: if (unattended) graph.settings.current().lastConnectedConfigId else null
        var lost: VpnConfig? = null
        var reason = ""
        var round = 0
        while (true) {
            val settings = graph.settings.current()
            val order = ConnectPlanner.order(graph.configs.list(), settings, wanted)
            if (order.isEmpty()) return fail(null, EngineError.CONFIG, getString(R.string.error_no_config), me)
            // The wanted one first, then others; later rounds go further down the list.
            val candidates = if (!settings.failover) order.take(1) else {
                val rest = order.drop(1)
                val skip = if (rest.isEmpty()) 0 else round * (MAX_FAILOVER - 1) % rest.size
                order.take(1) + (rest.drop(skip) + rest.take(skip)).take(MAX_FAILOVER - 1)
            }
            options = buildOptions(settings)
            var lastError: EngineException? = null
            var lastTried: VpnConfig? = null
            var connected: VpnConfig? = null
            for ((i, cfg) in candidates.withIndex()) {
                currentCoroutineContext().ensureActive()
                graph.vpn.set(if (lost != null) VpnStatus.Reconnecting(cfg, reason) else VpnStatus.Connecting(cfg, i + 1))
                goForeground(getString(if (lost != null) R.string.status_reconnecting else R.string.status_connecting), cfg.name)
                graph.log.add("vpn", "connecting to ${cfg.name} (${cfg.protocol.id}), attempt ${round * MAX_FAILOVER + i + 1}")
                lastTried = cfg
                try {
                    startEngine(cfg)
                    if (awaitConnected(cfg)) {
                        // From here on the user expects it to come back, also when the process dies right now.
                        graph.settings.update { it.copy(lastConnectedConfigId = cfg.id, selectedConfigId = cfg.id) }
                        awaitRouting()
                        connected = cfg
                        break
                    }
                    lastError = EngineException(EngineError.HANDSHAKE_TIMEOUT)
                    graph.log.add("vpn", "${cfg.name}: no answer from the server")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: EngineException) {
                    lastError = e
                    graph.log.add("vpn", "${cfg.name}: ${e.error} ${e.message}")
                    if (e.error == EngineError.PERMISSION) break
                    // Someone is waiting for the answer: ask for the login instead of using another config.
                    if (e.error == EngineError.NEEDS_CREDENTIALS && lost == null && !unattended) break
                } catch (e: Exception) {
                    lastError = EngineException(EngineError.ENGINE_CRASHED, e.message)
                    graph.log.add("vpn", "${cfg.name}: ${e.javaClass.simpleName}: ${e.message}")
                } finally {
                    drainEngineLog()
                }
            }
            if (connected != null) {
                round = 0
                wanted = connected.id
                val end = monitor(connected, settings)
                if (!settings.autoReconnect) return fail(connected, end.error, end.message, me)
                lost = connected
                reason = end.message.orEmpty()
                graph.log.add("vpn", "reconnecting: $reason")
                continue
            }
            stopEngine()
            val hopeless = lastError?.error == EngineError.PERMISSION ||
                candidates.size == 1 && lastError?.error in setOf(EngineError.NEEDS_CREDENTIALS, EngineError.AUTH, EngineError.CONFIG)
            val keepTrying = settings.autoReconnect && (lost != null || unattended)
            if (hopeless || !keepTrying) return fail(lastTried, lastError?.error, lastError?.message, me)
            awaitRetry(round++)
        }
    }

    /** Waits longer after each failed round, but not past the arrival of a network. */
    private suspend fun awaitRetry(round: Int) {
        val pause = (3_000L shl round.coerceAtMost(4)).coerceAtMost(MAX_PAUSE_MS)
        if (networkCallback != null && network.value == null) {
            graph.log.add("vpn", "waiting for a network")
            network.first { it != null }
            delay(500)
        } else {
            val now = network.value
            withTimeoutOrNull(pause) { network.first { it != null && it != now } }
        }
    }

    private suspend fun buildOptions(s: AppSettings): TunOptions {
        val customDns = s.customDns.mapNotNull { IpAddress.parse(it) }
        return if (s.mode == UsageMode.GAMING) {
            // The picked apps; else the catalog game; else every installed game (Play category or known list).
            val pkgs = GamingApps.resolve(graph, s)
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

    /** What the current engine reported: null while it works on it, then connected or the error. */
    private class EngineRun {
        val up = CompletableDeferred<Unit>()
        @Volatile var failure: EngineException? = null
        /** Uptime since when the engine reconnects by itself; 0 when it doesn't. */
        @Volatile var downSince = 0L
    }

    @Volatile private var engineRun = EngineRun()

    private fun startEngine(cfg: VpnConfig) {
        stopEngine()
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
                    guiVersion = "GreenPingClient-${BuildConfig.VERSION_NAME}",
                )
            }
            else -> AwgEngine(cfg.name, WgParser.parse(cfg.body).getOrThrow())
        }
        val run = EngineRun()
        engineRun = run
        engine = e
        e.start(HostOf(run)) { state -> onEngineState(run, cfg, state) }
    }

    /**
     * The service as one engine sees it. An engine that was given up while it
     * asked for its tun must not put that in the place of its successor's.
     */
    private inner class HostOf(private val run: EngineRun) : TunHost by this@TunnelService {
        override fun openTun(spec: TunSpec) = openTun(spec) { run === engineRun }
    }

    private fun onEngineState(run: EngineRun, cfg: VpnConfig, state: EngineState) {
        if (run !== engineRun) return // a late word from an engine that was replaced
        when (state) {
            EngineState.Connected -> {
                run.downSince = 0
                run.up.complete(Unit)
            }
            is EngineState.Reconnecting -> {
                if (run.downSince == 0L) run.downSince = SystemClock.uptimeMillis()
                graph.log.add("vpn", "${cfg.name}: reconnecting (${state.reason})")
            }
            is EngineState.Failed -> {
                graph.log.add("vpn", "engine failed: ${state.error} ${state.detail.orEmpty()}")
                val e = EngineException(state.error, state.detail)
                run.failure = e
                run.up.completeExceptionally(e)
            }
            EngineState.Connecting -> Unit
        }
    }

    /**
     * The system sets up a new tun's network in the background, on older Androids for seconds.
     * Until then traffic goes around the VPN, so nobody should be told that it is connected.
     */
    private suspend fun awaitRouting() {
        val before = networksBeforeTun ?: return
        if (vpnCallback == null) return
        val start = SystemClock.uptimeMillis()
        val ready = withTimeoutOrNull(ROUTING_TIMEOUT_MS) { vpnNetworks.first { now -> (now - before).any { (_, name) -> tunName == null || name == tunName } } } != null
        networksBeforeTun = null
        val took = SystemClock.uptimeMillis() - start
        if (!ready) graph.log.add("vpn", "the system did not report the VPN network")
        else if (took > 1000) graph.log.add("vpn", "the system took $took ms more to set up the network")
    }

    /** WireGuard has no "connected" event: the first handshake is the signal. */
    private suspend fun awaitConnected(cfg: VpnConfig): Boolean {
        val run = engineRun
        if (cfg.protocol == Protocol.OPENVPN) {
            // Time for each server of the config to be tried.
            val servers = runCatching { OvpnProfile.build(cfg.body).remotes.size }.getOrDefault(1)
            val limit = CONNECT_TIMEOUT_MS + (servers - 1).coerceIn(0, 5) * OvpnManagement.SECONDS_PER_REMOTE * 1000L
            return withTimeoutOrNull(limit) { run.up.await(); true } ?: false
        }
        return withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
            while ((engine?.traffic()?.lastHandshakeMillis ?: 0) <= 0) {
                run.failure?.let { throw it }
                delay(200)
            }
            true
        } ?: false
    }

    /** Follows a connected tunnel; returns when it is beyond repair, with the reason. */
    private suspend fun monitor(cfg: VpnConfig, settings: AppSettings): EngineException {
        val e = engine ?: return EngineException(EngineError.ENGINE_CRASHED)
        val run = engineRun
        val gameName = if (settings.mode == UsageMode.GAMING) GamingApps.label(graph, settings, graph.language()) else null
        val status = VpnStatus.Connected(cfg, System.currentTimeMillis(), settings.mode, gameName)
        graph.vpn.setLive(LiveStats(serverAddresses = e.serverAddresses))
        graph.vpn.set(status)
        graph.log.add("vpn", "connected: ${cfg.name}")
        val power = getSystemService(PowerManager::class.java)
        val tracker = CounterTracker()
        val speed = SpeedMeter()
        var pendingRx = 0L
        var pendingTx = 0L
        var sessionRx = 0L
        var sessionTx = 0L
        var tick = 0L
        var lastHeard = SystemClock.uptimeMillis()
        var lastNetwork = network.value

        fun count(): Traffic? {
            val t = e.traffic() ?: return null
            val d = tracker.update(t.rxBytes, t.txBytes)
            speed.add(d, System.currentTimeMillis())
            pendingRx += d.rx; pendingTx += d.tx
            sessionRx += d.rx; sessionTx += d.tx
            if (d.rx > 0) lastHeard = SystemClock.uptimeMillis()
            return t
        }

        suspend fun flush() {
            val rx = pendingRx
            val tx = pendingTx
            pendingRx = 0; pendingTx = 0
            runCatching { graph.usage.add(cfg.id, rx, tx) }.onFailure { graph.log.add("vpn", "usage: ${it.message}") }
        }

        try {
            while (true) {
                delay(1000)
                tick++
                run.failure?.let { return it }
                val t = count()
                if (t != null) {
                    graph.vpn.setLive(LiveStats(speed.rxPerSec, speed.txPerSec, sessionRx, sessionTx, t.lastHandshakeMillis, e.serverAddresses))
                }
                if (tick % FLUSH_EVERY == 0L) {
                    flush()
                    drainEngineLog()
                }
                // The engine lost its connection and is working on it.
                val down = run.downSince
                val shownDown = graph.vpn.status.value is VpnStatus.Reconnecting
                if (down != 0L && !shownDown) graph.vpn.set(VpnStatus.Reconnecting(cfg, ""))
                if (down == 0L && shownDown) graph.vpn.set(status)
                if (tick % 2 == 0L && power.isInteractive) {
                    val title = when {
                        down != 0L -> getString(R.string.status_reconnecting)
                        gameName != null -> getString(R.string.status_connected_game, gameName)
                        else -> getString(R.string.status_connected)
                    }
                    val ping = graph.lineMonitor.latestVpnPing()
                    val text = cfg.name + " · " + Notifications.speedText(this, speed.rxPerSec, speed.txPerSec, ping)
                    if (shown != Triple(title, text, down == 0L)) goForeground(title, text, connected = down == 0L)
                }
                if (tick % 60 == 0L) runCatching { checkCap(cfg, settings) }

                // Without a network nothing can answer; a new one starts the clock again.
                val net = network.value
                if (net != lastNetwork || (networkCallback != null && net == null)) {
                    lastNetwork = net
                    lastHeard = SystemClock.uptimeMillis()
                    if (down != 0L) run.downSince = SystemClock.uptimeMillis()
                    continue
                }
                if (!settings.autoReconnect) continue
                val now = SystemClock.uptimeMillis()
                if (down != 0L && now - down > ENGINE_RETRY_MS) return EngineException(EngineError.HANDSHAKE_TIMEOUT, "the server is gone")
                // Silence alone means nothing: WireGuard only speaks when there is something to say.
                // A server that leaves data unanswered is asked for a handshake every 5 seconds.
                val unanswered = t?.unansweredHandshakes ?: 0
                val silent = unanswered >= DEAD_HANDSHAKES && now - lastHeard > DEAD_AFTER_MS
                // Still heard, but it does not hear us: only our way to the server is blocked. Its own attempts count too.
                val deaf = unanswered >= DEAF_HANDSHAKES && t?.peers == 1
                if (silent || deaf) {
                    return EngineException(EngineError.HANDSHAKE_TIMEOUT, "the server stopped answering")
                }
            }
        } finally {
            withContext(NonCancellable) {
                count()
                flush()
                graph.vpn.setLive(LiveStats())
                graph.log.add("vpn", "session ended: ${cfg.name}, ${ByteFormat.format(sessionRx + sessionTx)}")
            }
        }
    }

    /** Copies new lines of the WireGuard engine into the app's log, without its chatter. */
    private fun drainEngineLog() {
        if (!AwgNative.loaded) return
        runCatching {
            val (seq, lines) = AwgNative.drainLog(logSeq)
            val first = logSeq == 0L
            logSeq = seq
            lines.takeLast(if (first) 50 else 200)
                .filterNot { l -> ENGINE_NOISE.any { it in l } }
                .forEach { graph.log.add("engine", it.substringAfter(' ')) }
        }
    }

    private suspend fun checkCap(cfg: VpnConfig, settings: AppSettings) {
        val cap = graph.configs.get(cfg.id)?.capBytes ?: return
        if (!settings.capAlerts || cap <= 0) return
        val used = graph.monthTotals()[cfg.id]?.total ?: 0
        val month = graph.months().key(java.time.LocalDate.now())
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

    private fun stopEngine() {
        val e = engine ?: return
        engine = null
        engineRun = EngineRun()
        runCatching { e.stop() }
        drainEngineLog()
    }

    /** Stops the engine and gives the phone its normal network back. */
    private fun closeTunnel() {
        stopEngine()
        holdTun(null, null)
    }

    private val opening = Any()

    @Synchronized
    private fun holdTun(next: ParcelFileDescriptor?, plan: TunPlan?) {
        val old = tun
        tun = next
        tunPlan = plan
        runCatching { old?.close() }
    }

    /** The name the kernel gave the tun ("iff: tun0"). */
    private fun interfaceOf(tun: ParcelFileDescriptor): String? = runCatching {
        File("/proc/self/fdinfo/${tun.fd}").readLines().firstOrNull { it.startsWith("iff:") }?.substringAfter(':')?.trim()
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** The open tun when it already is what [plan] asks for and the system still has it. */
    @Synchronized
    private fun reuseTun(plan: TunPlan): ParcelFileDescriptor? {
        if (plan != tunPlan) return null
        return runCatching {
            NetworkInterface.getByInetAddress(plan.addresses.first().address.toInet())?.takeIf { it.isUp }?.let { tun?.dup() }
        }.getOrNull()?.also { graph.log.add("vpn", "tun: kept") }
    }

    // --- TunHost

    override fun openTun(spec: TunSpec): ParcelFileDescriptor? = openTun(spec) { true }

    /** One at a time: Android replaces the tun of whoever was first. */
    private fun openTun(spec: TunSpec, wanted: () -> Boolean): ParcelFileDescriptor? {
        val plan = TunPlanner.plan(spec, options)
        return synchronized(opening) { if (wanted()) openTun(plan, wanted) else null }
    }

    private fun openTun(plan: TunPlan, wanted: () -> Boolean): ParcelFileDescriptor? {
        // Reconnecting, or another server of the same provider: Android takes a moment to replace one tun by another, and
        // traffic goes around the VPN meanwhile. The tun that is still open does just as well.
        reuseTun(plan)?.let { return it }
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
        if (plan.allowV4) b.allowFamily(OsConstants.AF_INET)
        if (plan.allowV6) b.allowFamily(OsConstants.AF_INET6)
        plan.allowedApps.forEach { runCatching { b.addAllowedApplication(it) } }
        plan.disallowedApps.forEach { runCatching { b.addDisallowedApplication(it) } }
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
        network.value?.let { b.setUnderlyingNetworks(arrayOf(it)) }
        graph.log.add(
            "vpn",
            "tun: ${plan.addresses.size} addr, ${plan.routes.size} routes, ${plan.excludedRoutes.size} excluded, " +
                "apps +${plan.allowedApps.size}/-${plan.disallowedApps.size}, mtu ${plan.mtu}"
        )
        networksBeforeTun = vpnNetworks.value
        val pfd = b.establish() ?: return null
        val held = synchronized(this) {
            wanted().also {
                if (it) {
                    tunName = interfaceOf(pfd)
                    holdTun(pfd.dup(), plan)
                }
            }
        }
        // Disconnected meanwhile: a tun without an engine would cut the phone off.
        if (!held) pfd.close()
        return pfd.takeIf { held }
    }

    override fun resolve(host: String): List<IpAddress> {
        val result = CompletableFuture<List<IpAddress>>()
        lookup = result
        val net = network.value
        lookups.execute {
            val all = runCatching { if (net != null) net.getAllByName(host) else InetAddress.getAllByName(host) }.getOrNull().orEmpty()
            result.complete(all.sortedBy { it !is Inet4Address }.mapNotNull { a -> a.hostAddress?.let(IpAddress::parse) })
        }
        return runCatching { result.get(LOOKUP_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(emptyList())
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
                if (network == this@TunnelService.network.value) changed(null)
            }
        }
        // Follows the best network, unlike registerNetworkCallback, which reports every one.
        runCatching { cm.requestNetwork(req, cb) }
            .onSuccess { networkCallback = cb }
            .onFailure { graph.log.add("vpn", "cannot follow network changes: ${it.message}") }

        val vpn = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val vpnCb = object : ConnectivityManager.NetworkCallback() {
            // Sent once the network is up, and when it moves to another interface.
            override fun onLinkPropertiesChanged(network: Network, p: LinkProperties) {
                val name = p.interfaceName ?: return
                vpnNetworks.update { all -> all.filterTo(HashSet()) { it.first != network } + (network to name) }
            }

            override fun onLost(network: Network) {
                vpnNetworks.update { all -> all.filterTo(HashSet()) { it.first != network } }
            }
        }
        runCatching { cm.registerNetworkCallback(vpn, vpnCb) }.onSuccess { vpnCallback = vpnCb }
    }

    private var lastUsable: Network? = null

    private fun nameOf(network: Network): String {
        val caps = getSystemService(ConnectivityManager::class.java).getNetworkCapabilities(network)
        return when {
            caps == null -> "unknown"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "other"
        }
    }

    private fun changed(next: Network?) {
        network.value = next
        runCatching { setUnderlyingNetworks(next?.let { arrayOf(it) }) }
        if (next == null || next == lastUsable) return
        val first = lastUsable == null
        lastUsable = next
        val name = nameOf(next)
        val e = engine
        if (first || e == null) {
            graph.log.add("vpn", "network: $name")
            return
        }
        graph.log.add("vpn", "network changed to $name, rebinding")
        runCatching { e.networkChanged() }
    }

    override fun onRevoke() {
        graph.log.add("vpn", "VPN permission revoked (another VPN started?)")
        val prev = job
        connecting = false
        graph.vpn.set(VpnStatus.Failed(current, EngineError.PERMISSION, getString(R.string.error_revoked)))
        job = scope.launch {
            prev?.cancelAndJoinQuietly()
            closeTunnel()
            graph.settings.update { it.copy(lastConnectedConfigId = null) }
            ServiceCompat.stopForeground(this@TunnelService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        for (cb in listOfNotNull(networkCallback, vpnCallback)) {
            runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb) }
        }
        ComebackService.stop(this)
        scope.cancel()
        lookup?.complete(emptyList())
        lookups.shutdown()
        if (graph.vpn.status.value.isActive) graph.vpn.set(VpnStatus.Idle)
        // Normally all of this is long done; stopping an engine can take seconds.
        if (engine != null || tun != null) thread(name = "vpn-close") { closeTunnel() }
        AwgNative.protector = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_CONNECT = "io.github.rgoogoonani.wgclient.CONNECT"
        const val ACTION_DISCONNECT = "io.github.rgoogoonani.wgclient.DISCONNECT"
        const val EXTRA_CONFIG = "config"

        /** Nobody is watching: keep trying instead of giving up with a message. */
        const val EXTRA_UNATTENDED = "unattended"
        private const val MAX_FAILOVER = 3
        private const val CONNECT_TIMEOUT_MS = 20_000L
        private const val ROUTING_TIMEOUT_MS = 30_000L
        private const val LOOKUP_TIMEOUT_MS = 8_000L
        private const val MAX_PAUSE_MS = 45_000L

        /** This many handshakes in a row and this long without an answer: the server or the way to it is gone. */
        private const val DEAD_HANDSHAKES = 4
        private const val DEAF_HANDSHAKES = 10
        private const val DEAD_AFTER_MS = 30_000L

        /** How long OpenVPN may try to reconnect by itself. */
        private const val ENGINE_RETRY_MS = 45_000L
        private const val FLUSH_EVERY = 5L

        /** The last engine line copied to the log. The engine's buffer outlives the service, so this does too. */
        @Volatile private var logSeq = 0L
        private val ENGINE_NOISE = listOf("Routine:", "eepalive packet", "UAPI:", "Interface state")
    }
}

internal fun IpAddress.toInet(): InetAddress = InetAddress.getByAddress(bytes())
