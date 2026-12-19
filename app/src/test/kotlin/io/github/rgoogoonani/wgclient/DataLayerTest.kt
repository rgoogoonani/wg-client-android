package io.github.rgoogoonani.wgclient

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.github.rgoogoonani.wgclient.core.config.Protocol
import io.github.rgoogoonani.wgclient.data.TestSummary
import io.github.rgoogoonani.wgclient.data.UsageMode
import io.github.rgoogoonani.wgclient.util.Months
import io.github.rgoogoonani.wgclient.vpn.ConnectPlanner
import io.github.rgoogoonani.wgclient.vpn.GamingApps
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DataLayerTest {
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private val g get() = app.graph

    @Before
    fun setUp() = runBlocking {
        g.lineMonitor.sampling = false
        // Process-wide singletons (DataStore) can outlive one test: start clean.
        g.configs.delete(g.configs.list().map { it.id })
        g.configs.listSubscriptions().forEach { g.configs.deleteSubscription(it.id, withConfigs = true) }
        g.usage.clear(null)
        g.settings.update { io.github.rgoogoonani.wgclient.data.AppSettings() }
        g.vpn.set(io.github.rgoogoonani.wgclient.vpn.VpnStatus.Idle)
    }

    private fun file(name: String, bytes: ByteArray): Uri {
        val f = File(app.cacheDir, name)
        f.writeBytes(bytes)
        return Uri.fromFile(f)
    }

    @Test
    fun importsZipWithEveryKindAndReportsSkipped() = runBlocking<Unit> {
        val zip = Fixtures.zip(
            "iran/server1.conf" to Fixtures.wg(),
            "amnezia/fast.conf" to Fixtures.awg(),
            "work.ovpn" to Fixtures.ovpn,
            "keys.txt" to "hello",
            "readme.md" to "# not a config",
        )
        val outcome = g.importer.importUris(listOf(file("configs.zip", zip)))
        assertEquals(3, outcome.report.imported.size)
        assertTrue(outcome.report.skipped.isNotEmpty())
        val all = g.configs.list()
        assertEquals(setOf("server1", "fast", "work"), all.map { it.name }.toSet())
        assertEquals(Protocol.AMNEZIAWG, all.first { it.name == "fast" }.protocol)
        assertEquals(Protocol.OPENVPN, all.first { it.name == "work" }.protocol)

        // Importing the same zip again keeps both, with " (2)" names.
        g.importer.importUris(listOf(file("configs.zip", zip)))
        assertTrue(g.configs.list().map { it.name }.containsAll(listOf("server1 (2)", "fast (2)", "work (2)")))
    }

    @Test
    fun backupRoundTrip() = runBlocking<Unit> {
        g.importer.importText(Fixtures.wg(), "home")
        val c = g.configs.list().single()
        g.configs.update(c.copy(favorite = true, capBytes = 5L shl 30))
        g.configs.addSubscription("sub", "https://example.com/sub")
        g.settings.update { it.copy(mode = UsageMode.GAMING, gameId = "pubg-mobile", splitApps = setOf("com.discord"), gameApps = setOf("com.tencent.ig")) }

        val out = File(app.cacheDir, "backup.json")
        g.backup.export(Uri.fromFile(out))
        assertTrue(out.readText().contains("wg-client-backup"))

        g.configs.delete(g.configs.list().map { it.id })
        g.configs.deleteSubscription(g.configs.listSubscriptions().single().id, withConfigs = true)
        g.settings.update { it.copy(mode = UsageMode.EVERYDAY, gameId = null, splitApps = emptySet(), gameApps = emptySet()) }

        assertEquals(1, g.backup.restore(Uri.fromFile(out)))
        val restored = g.configs.list().single()
        assertTrue(restored.favorite)
        assertEquals(5L shl 30, restored.capBytes)
        assertEquals("https://example.com/sub", g.configs.listSubscriptions().single().url)
        val s = g.settings.current()
        assertEquals(UsageMode.GAMING, s.mode)
        assertEquals("pubg-mobile", s.gameId)
        assertEquals(setOf("com.discord"), s.splitApps)
        assertEquals(setOf("com.tencent.ig"), s.gameApps)

        // Restoring twice does not duplicate configs.
        assertEquals(0, g.backup.restore(Uri.fromFile(out)))
        assertEquals(null, g.backup.restore(Uri.fromFile(File(app.cacheDir, "missing.json").apply { writeText("{}") })))
    }

    @Test
    fun persianMonthsFollowTheSolarHijriCalendar() {
        val m = Months(persian = true)
        // 28 Azar 1405 -> 1 Azar 1405 = 22 Nov 2026.
        assertEquals(LocalDate.of(2026, 11, 22), m.startOf(LocalDate.of(2026, 12, 19)))
        // 1 Dey 1405 = 22 Dec 2026, a new month.
        assertEquals(LocalDate.of(2026, 12, 22), m.startOf(LocalDate.of(2026, 12, 22)))
        val last = m.lastN(3, LocalDate.of(2026, 12, 19))
        assertEquals(LocalDate.of(2026, 9, 23) to LocalDate.of(2026, 10, 22), last[0])
        assertEquals(LocalDate.of(2026, 11, 22) to LocalDate.of(2026, 12, 19), last[2])
        assertEquals(LocalDate.of(2026, 12, 1), Months(persian = false).startOf(LocalDate.of(2026, 12, 19)))
    }

    @Test
    fun usageIsCountedPerConfigAndMonth() = runBlocking<Unit> {
        g.importer.importText(Fixtures.wg(), "a")
        g.importer.importText(Fixtures.awg(), "b")
        val (a, b) = g.configs.list()
        val now = System.currentTimeMillis()
        g.usage.add(a.id, 1_000, 200, now)
        g.usage.add(a.id, 3_000, 800, now)
        g.usage.add(b.id, 10, 5, now)
        val totals = g.monthTotals()
        assertEquals(5_000, totals[a.id]?.total)
        assertEquals(15, totals[b.id]?.total)
        val day = g.usage.days(a.id, LocalDate.now(ZoneId.systemDefault()), LocalDate.now(ZoneId.systemDefault())).single()
        assertEquals(4_000, day.rx)
        assertEquals(24, g.usage.last24h(null).size)
    }

    @Test
    fun smartConnectPrefersTheBestFreshTest() = runBlocking<Unit> {
        listOf("slow", "fast", "dead").forEach { name ->
            val id = g.importer.importText(Fixtures.wg(), "test").savedIds.single()
            g.configs.update(g.configs.get(id)!!.copy(name = name))
        }
        val byName = g.configs.list().associateBy { it.name }
        val now = System.currentTimeMillis()
        g.configs.saveTest(byName.getValue("slow").id, TestSummary(180.0, 20.0, 0.0, now, null))
        g.configs.saveTest(byName.getValue("fast").id, TestSummary(45.0, 3.0, 0.0, now, null))
        g.configs.saveTest(byName.getValue("dead").id, TestSummary(-1.0, 0.0, 100.0, now, "timeout"))
        val order = ConnectPlanner.order(g.configs.list(), g.settings.current().copy(smartConnect = true), requested = null)
        assertEquals(listOf("fast", "slow", "dead"), order.map { it.name })
        // An explicit choice always goes first, the rest stay as failover.
        val pinned = ConnectPlanner.order(g.configs.list(), g.settings.current(), requested = byName.getValue("dead").id)
        assertEquals("dead", pinned.first().name)
        assertNotNull(pinned.firstOrNull { it.name == "fast" })
    }

    @Test
    fun gamingModeTunnelsThePickedAppsFirst() = runBlocking<Unit> {
        val installed = setOf("com.tencent.ig", "com.discord", "com.supercell.clashroyale", "com.example.game")
        val games = suspend { setOf("com.supercell.clashroyale", "com.example.game") }
        fun choose(picked: Set<String>, catalog: List<String>, discord: Boolean) = runBlocking {
            GamingApps.choose(picked, catalog, games, { it in installed }, discord)
        }
        // Picked apps win; an uninstalled pick is dropped.
        assertEquals(setOf("com.tencent.ig", "com.discord"), choose(setOf("com.tencent.ig", "gone.app"), emptyList(), true))
        // Nothing picked (or all gone): the catalog game's installed packages.
        assertEquals(setOf("com.tencent.ig"), choose(setOf("gone.app"), listOf("com.pubg.krmobile", "com.tencent.ig"), false))
        // Neither: every installed game.
        assertEquals(games(), choose(emptySet(), emptyList(), false))
        // Picking a catalog game's package links its servers for the ping test.
        assertEquals("pubg-mobile", GamingApps.catalogGame(g.sharedData.games.value, "com.tencent.ig")?.id)
    }
}
