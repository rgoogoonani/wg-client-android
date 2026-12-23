package io.github.rgoogoonani.wgclient

import android.app.Application
import androidx.work.Configuration
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import io.github.rgoogoonani.wgclient.util.AppLanguage
import io.github.rgoogoonani.wgclient.data.AppCatalog
import io.github.rgoogoonani.wgclient.data.BackupManager
import io.github.rgoogoonani.wgclient.data.ConfigStore
import io.github.rgoogoonani.wgclient.data.Db
import io.github.rgoogoonani.wgclient.data.SettingsStore
import io.github.rgoogoonani.wgclient.data.SharedData
import io.github.rgoogoonani.wgclient.data.UsageStore
import io.github.rgoogoonani.wgclient.importer.Importer
import io.github.rgoogoonani.wgclient.quality.LineMonitor
import io.github.rgoogoonani.wgclient.quality.Tester
import io.github.rgoogoonani.wgclient.update.Updater
import io.github.rgoogoonani.wgclient.util.LogStore
import io.github.rgoogoonani.wgclient.util.Months
import io.github.rgoogoonani.wgclient.vpn.Notifications
import io.github.rgoogoonani.wgclient.vpn.VpnController
import io.github.rgoogoonani.wgclient.work.Jobs
import android.content.ComponentName
import android.service.quicksettings.TileService
import io.github.rgoogoonani.wgclient.data.AppSettings
import io.github.rgoogoonani.wgclient.data.UsageMode
import io.github.rgoogoonani.wgclient.data.VpnConfig
import io.github.rgoogoonani.wgclient.quality.MonitorTargets
import io.github.rgoogoonani.wgclient.tile.VpnTileService
import io.github.rgoogoonani.wgclient.vpn.VpnStatus
import io.github.rgoogoonani.wgclient.widget.StatusWidget
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Everything long-lived, created once per process. */
class AppGraph(val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val db = Db(context)
    val configs = ConfigStore(db)
    val usage = UsageStore(db)
    val settings = SettingsStore(context)
    val sharedData = SharedData(context)
    val apps = AppCatalog(context)
    val log = LogStore()
    val vpn = VpnController()
    val lineMonitor = LineMonitor(context) { sharedData.iranRanges() }
    val tester = Tester(context, log)
    val importer = Importer(context, configs, log)
    val backup = BackupManager(context, configs, settings)
    val updater = Updater(context, scope, log)

    /** What the line monitor looks at, for the given settings and VPN state. */
    fun monitorTargets(s: AppSettings?, st: VpnStatus, all: List<VpnConfig>): MonitorTargets {
        val cfg = st.activeConfig ?: all.firstOrNull { it.id == s?.selectedConfigId } ?: all.firstOrNull()
        val gaming = s?.mode == UsageMode.GAMING
        val game = s?.gameId?.let { sharedData.games.value.game(it) }
        val region = game?.regions?.firstOrNull { it.id == s.gameRegionId } ?: game?.regions?.firstOrNull()
        val lang = language()
        return MonitorTargets(
            config = cfg,
            connected = st is VpnStatus.Connected,
            serverAddresses = if (st is VpnStatus.Connected) vpn.live.value.serverAddresses else emptyList(),
            tunnelGateway = LineMonitor.gatewayFor(cfg),
            gameHost = if (gaming) region?.targets?.firstOrNull()?.host else null,
            gameLabel = if (gaming) game?.name?.pick(lang)?.let { n -> region?.name?.pick(lang)?.let { "$n · $it" } ?: n } else null,
        )
    }

    /**
     * While connected, a light line monitor runs for the notification's ping;
     * the widget and tile follow the VPN state.
     */
    fun observe() {
        var monitoring = false
        scope.launch {
            combine(vpn.status, settings.flow) { st, s -> st to s }
                .distinctUntilChanged { a, b -> a.first == b.first && a.second.mode == b.second.mode && a.second.gameId == b.second.gameId && a.second.gameRegionId == b.second.gameRegionId }
                .collect { (st, s) ->
                    val connected = st is VpnStatus.Connected
                    val targets = monitorTargets(s, st, configs.list())
                    when {
                        connected && !monitoring -> { lineMonitor.start(targets, fullView = false); monitoring = true }
                        !connected && monitoring && st !is VpnStatus.Reconnecting -> {
                            lineMonitor.stop(fullView = false); monitoring = false
                            lineMonitor.update(targets)
                        }
                        else -> lineMonitor.update(targets)
                    }
                }
        }
        scope.launch {
            vpn.status.map { it::class to it.activeConfig?.id }.distinctUntilChanged().collect {
                StatusWidget.refresh(context)
                runCatching {
                    TileService.requestListeningState(context, ComponentName(context, VpnTileService::class.java))
                }
            }
        }
    }

    /** Solar Hijri months for Persian, Gregorian otherwise. */
    fun months() = Months(language() == "fa")

    /** Usage per config in the current (calendar) month. */
    fun monthTotals() = usage.totalsSince(months().startOf(java.time.LocalDate.now()))

    /** "fa" or "en": the language the app is showing. */
    fun language(): String = AppLanguage.current(context)
}

class App : Application(), Configuration.Provider {
    /** WorkManager starts on demand with this app (no startup provider). */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setMinimumLoggingLevel(android.util.Log.WARN).build()

    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        // Persian first: until the user picks a language, the app speaks Persian.
        AppLanguage.applyDefault(this)
        Notifications.createChannels(AppLanguage.wrap(this))
        Jobs.schedule(this)
        graph.observe()
        // The app lists (pickers, presets, Gaming mode) follow what is installed.
        ContextCompat.registerReceiver(
            this,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = graph.apps.invalidate()
            },
            IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addDataScheme("package")
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        graph.log.add("app", "Green Ping Client ${BuildConfig.VERSION_NAME} started")
    }
}

val Context.graph: AppGraph get() = (applicationContext as App).graph
