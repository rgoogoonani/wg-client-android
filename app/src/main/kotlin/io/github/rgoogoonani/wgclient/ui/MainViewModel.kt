package io.github.rgoogoonani.wgclient.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.core.games.ConfigGameResult
import io.github.rgoogoonani.wgclient.core.games.Game
import io.github.rgoogoonani.wgclient.core.games.GameRegion
import io.github.rgoogoonani.wgclient.core.games.GameServers
import io.github.rgoogoonani.wgclient.core.games.Ranking
import io.github.rgoogoonani.wgclient.core.games.RegionResult
import io.github.rgoogoonani.wgclient.core.importer.ImportReport
import io.github.rgoogoonani.wgclient.data.AppSettings
import io.github.rgoogoonani.wgclient.data.UsageMode
import io.github.rgoogoonani.wgclient.data.UsageStore
import io.github.rgoogoonani.wgclient.data.VpnConfig
import io.github.rgoogoonani.wgclient.graph
import io.github.rgoogoonani.wgclient.importer.Importer
import io.github.rgoogoonani.wgclient.quality.LineMonitor
import io.github.rgoogoonani.wgclient.quality.MonitorTargets
import io.github.rgoogoonani.wgclient.quality.Tester
import io.github.rgoogoonani.wgclient.vpn.GamingApps
import io.github.rgoogoonani.wgclient.vpn.Notifications
import io.github.rgoogoonani.wgclient.vpn.VpnStatus
import io.github.rgoogoonani.wgclient.work.Jobs
import io.github.rgoogoonani.wgclient.work.gaming
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class TestProgress(val done: Int, val total: Int)

data class GameTestState(
    val gameId: String,
    val regionId: String,
    val running: Boolean,
    val done: Int,
    val total: Int,
    val results: List<ConfigGameResult<VpnConfig>>,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val g = app.graph
    private val ctx get() = getApplication<Application>()

    val settings: StateFlow<AppSettings?> = g.settings.flow.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val configs: StateFlow<List<VpnConfig>> = g.configs.all.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val subscriptions = g.configs.subscriptions.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val status = g.vpn.status
    val live = g.vpn.live
    val games = g.sharedData.games
    val line = g.lineMonitor.state
    val monthUsage: StateFlow<Map<Long, UsageStore.Total>> = g.db.changes.map { g.monthTotals() }
        .flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val events: SharedFlow<String> = _events.asSharedFlow()

    private val _testing = MutableStateFlow<TestProgress?>(null)
    val testing: StateFlow<TestProgress?> = _testing.asStateFlow()

    private val _gameTest = MutableStateFlow<GameTestState?>(null)
    val gameTest: StateFlow<GameTestState?> = _gameTest.asStateFlow()

    private val _regions = MutableStateFlow<Map<String, List<GameRegion>>>(emptyMap())
    val regions: StateFlow<Map<String, List<GameRegion>>> = _regions.asStateFlow()

    private var testJob: Job? = null
    private var gameJob: Job? = null

    fun say(resId: Int, vararg args: Any) {
        _events.tryEmit(ctx.getString(resId, *args))
    }

    fun updateSettings(f: (AppSettings) -> AppSettings) = viewModelScope.launch { g.settings.update(f) }

    /** The config to connect to once Android's questions are answered; the window may be recreated meanwhile. */
    var pendingConnect: Long? = null
    var askedForNotifications = false

    fun connect(configId: Long? = null) = g.vpn.connect(ctx, configId)
    fun disconnect() = g.vpn.disconnect(ctx)

    /** Everyday/Gaming: a running connection moves over, since the apps inside the VPN differ. */
    fun setMode(mode: UsageMode) = viewModelScope.launch {
        g.settings.update { it.copy(mode = mode) }
        val st = status.value
        if (st is VpnStatus.Connected && st.mode != mode) connect(st.config.id)
    }

    fun select(configId: Long) = updateSettings { it.copy(selectedConfigId = configId) }

    // --- newer versions of the app

    val update = g.updater.status

    /** The page of the new version is open. */
    private val _updateOpen = MutableStateFlow(false)
    val updateOpen: StateFlow<Boolean> = _updateOpen.asStateFlow()

    fun showUpdate(open: Boolean) {
        _updateOpen.value = open
        if (open) Notifications.cancelUpdate(ctx)
    }

    fun checkForUpdateIfDue() {
        if (settings.value?.autoUpdateCheck == true && g.updater.due() && !gaming(g)) g.scope.launch { g.updater.check() }
    }

    /** The button in the settings: always says what came out. */
    fun checkForUpdate() = viewModelScope.launch {
        if (update.value.checking) return@launch
        when {
            !g.updater.check() -> say(R.string.update_check_failed)
            update.value.available == null -> say(R.string.update_latest)
            else -> showUpdate(true)
        }
    }

    fun updateLater() {
        g.updater.later()
        showUpdate(false)
    }

    // --- configs

    fun importUris(uris: List<Uri>) = viewModelScope.launch { report(g.importer.importUris(uris)) }
    fun importText(text: String, source: String) {
        val url = text.trim()
        // A subscription link, pasted or scanned like any other config.
        if (Regex("https?://\\S+", RegexOption.IGNORE_CASE).matches(url)) addSubscription(url)
        else viewModelScope.launch { report(g.importer.importText(text, source)) }
    }

    /** A vpn:// or wgclient:// link another app or a web page opened; imported once the user agrees. */
    private val _link = MutableStateFlow<String?>(null)
    val link: StateFlow<String?> = _link.asStateFlow()

    fun offerLink(content: String) {
        _link.value = content
    }

    fun answerLink(accept: Boolean) {
        val content = _link.value ?: return
        _link.value = null
        if (accept) importText(content, "link")
    }

    fun addSubscription(url: String) = viewModelScope.launch {
        runCatching { g.importer.fetchSubscription(url) }
            .onSuccess { r ->
                if (r.imported.isEmpty()) say(R.string.import_nothing)
                else {
                    val name = Uri.parse(url).host ?: "Subscription"
                    val id = g.configs.addSubscription(name, url)
                    g.configs.replaceSubscriptionConfigs(id, r.imported)
                    g.configs.markSubscription(id, null)
                    say(R.string.import_result, r.imported.size)
                }
            }
            .onFailure { say(R.string.subscription_failed, it.message ?: "") }
    }

    fun refreshSubscriptions() = Jobs.refreshSubscriptionsNow(ctx)

    private fun report(o: Importer.Outcome) {
        val r: ImportReport = o.report
        when {
            r.imported.isEmpty() -> say(R.string.import_nothing)
            r.skipped.isEmpty() -> say(R.string.import_result, r.imported.size)
            else -> say(R.string.import_result_skipped, r.imported.size, r.skipped.size)
        }
        if (settings.value?.selectedConfigId == null) o.savedIds.firstOrNull()?.let(::select)
    }

    fun rename(c: VpnConfig, name: String) = viewModelScope.launch { g.configs.update(c.copy(name = name.trim().take(64))) }
    fun setCap(c: VpnConfig, gb: Double?) = viewModelScope.launch {
        g.configs.update(c.copy(capBytes = gb?.takeIf { it > 0 }?.let { (it * 1024 * 1024 * 1024).toLong() }))
    }
    fun toggleFavorite(c: VpnConfig) = viewModelScope.launch { g.configs.update(c.copy(favorite = !c.favorite)) }
    fun setCredentials(c: VpnConfig, user: String, pass: String) = viewModelScope.launch {
        g.configs.update(c.copy(username = user.ifBlank { null }, password = pass.ifEmpty { null }))
    }
    fun delete(ids: Collection<Long>) = viewModelScope.launch {
        val active = status.value.activeConfig?.id
        if (active != null && active in ids) disconnect()
        g.configs.delete(ids)
    }

    /** The config whose tunnel is really up; while (re)connecting there is nothing to measure through. */
    private fun connectedId() = (status.value as? VpnStatus.Connected)?.config?.id

    // --- general quality test (drives smart connect)

    fun testAll() {
        if (testJob?.isActive == true) return
        val list = configs.value
        if (list.isEmpty()) return
        testJob = viewModelScope.launch {
            _testing.value = TestProgress(0, list.size)
            var done = 0
            g.tester.testAll(list, g.tester.internetTargets, connectedId(), withDelay = true) { c, r ->
                g.configs.saveTest(c.id, Tester.summarize(r))
                done++
                _testing.value = TestProgress(done, list.size)
            }
            _testing.value = null
            say(R.string.tested_n, list.size)
        }
    }

    // --- games

    fun gamesForAndroid(): List<Game> = games.value.forPlatform("android") + games.value.games.filter { "android" !in it.platforms }

    /** Static regions, or Steam's relay list for Valve games. */
    fun loadRegions(game: Game) {
        if (_regions.value.containsKey(game.id)) return
        if (!game.isValveSdr) {
            _regions.value = _regions.value + (game.id to game.regions)
            return
        }
        viewModelScope.launch {
            val text = g.sharedData.valveSdr(game.dynamic!!.appid!!)
            val list = text?.let { GameServers.regionsFromValveSdr(it) }.orEmpty()
            _regions.value = _regions.value + (game.id to list)
        }
    }

    fun testGame(game: Game, region: GameRegion) {
        gameJob?.cancel()
        val list = configs.value
        if (list.isEmpty()) return
        gameJob = viewModelScope.launch {
            val results = ArrayList<ConfigGameResult<VpnConfig>>()
            _gameTest.value = GameTestState(game.id, region.id, true, 0, list.size, emptyList())
            val targets = region.targets.map { it.toMeasure() }
            g.tester.testAll(list, targets, connectedId(), withDelay = false) { c, r ->
                val res = if (r.targets.isEmpty()) ConfigGameResult(c, null, r.errorKind ?: r.error)
                else ConfigGameResult(c, RegionResult(region, r.targets), r.error)
                synchronized(results) { results += res }
                _gameTest.value = GameTestState(game.id, region.id, true, results.size, list.size, Ranking.rank(results.toList()))
            }
            _gameTest.value = _gameTest.value?.copy(running = false)
        }
    }

    @androidx.annotation.VisibleForTesting
    internal fun showGameTest(state: GameTestState) {
        _gameTest.value = state
        _regions.value = _regions.value
    }

    fun cancelTests() {
        testJob?.cancel(); gameJob?.cancel()
        _testing.value = null
        _gameTest.value = _gameTest.value?.copy(running = false)
    }

    /** Gaming mode with the best config for the chosen game; [connect] goes through the VPN permission check. */
    fun connectGaming(game: Game, region: GameRegion, configId: Long, connect: (Long?) -> Unit) = viewModelScope.launch {
        g.settings.update { it.copy(mode = UsageMode.GAMING, gameId = game.id, gameRegionId = region.id, selectedConfigId = configId) }
        connect(configId)
    }

    fun chooseGame(gameId: String, regionId: String?) = updateSettings { it.copy(gameId = gameId, gameRegionId = regionId) }

    /**
     * Adds or removes an installed app for Gaming mode. When the ping test's
     * game is no longer among the picked apps, it follows a picked game the
     * server list knows (the one just added first).
     */
    fun toggleGameApp(pkg: String) = updateSettings { s ->
        val next = if (pkg in s.gameApps) s.gameApps - pkg else s.gameApps + pkg
        val list = games.value
        val current = s.gameId?.let(list::game)
        val known = if (current != null && current.androidPackages.any { it in next }) null
        else (listOf(pkg).filter { it in next } + next).firstNotNullOfOrNull { GamingApps.catalogGame(list, it) }
        if (known != null) s.copy(gameApps = next, gameId = known.id, gameRegionId = null) else s.copy(gameApps = next)
    }

    fun clearGameApps() = updateSettings { it.copy(gameApps = emptySet()) }

    // --- line monitor

    fun monitorTargets(): MonitorTargets = g.monitorTargets(settings.value, status.value, configs.value)

    fun startMonitor() = g.lineMonitor.start(monitorTargets(), fullView = true)
    fun stopMonitor() = g.lineMonitor.stop(fullView = true)

    fun refreshSharedData() = viewModelScope.launch {
        val ok = withContext(Dispatchers.IO) { g.sharedData.refresh() }
        say(if (ok) R.string.update_done else R.string.update_failed)
    }

    // --- subscriptions

    fun deleteSubscription(id: Long) = viewModelScope.launch {
        if (status.value.activeConfig?.subscriptionId == id) disconnect()
        g.configs.deleteSubscription(id, withConfigs = true)
    }

    // --- backup

    fun exportBackup(uri: Uri) = viewModelScope.launch {
        runCatching { g.backup.export(uri) }
            .onSuccess { say(R.string.backup_done) }
            .onFailure { say(R.string.backup_invalid) }
    }

    fun importBackup(uri: Uri) = viewModelScope.launch {
        val n = runCatching { g.backup.restore(uri) }.getOrNull()
        if (n == null) say(R.string.backup_invalid)
        else {
            say(R.string.backup_restored, n)
            if (g.configs.listSubscriptions().isNotEmpty()) refreshSubscriptions()
        }
    }

    fun clearUsage(configId: Long?) = viewModelScope.launch { g.usage.clear(configId) }

    // --- stats helpers (IO)

    suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
}
