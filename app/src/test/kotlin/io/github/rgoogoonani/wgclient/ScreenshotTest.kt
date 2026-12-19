package io.github.rgoogoonani.wgclient

import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.rgoogoonani.wgclient.core.engine.RttStats
import io.github.rgoogoonani.wgclient.core.engine.TargetResult
import io.github.rgoogoonani.wgclient.core.games.ConfigGameResult
import io.github.rgoogoonani.wgclient.core.games.Ranking
import io.github.rgoogoonani.wgclient.core.games.RegionResult
import io.github.rgoogoonani.wgclient.core.net.IpAddress
import io.github.rgoogoonani.wgclient.core.quality.Diagnosis
import io.github.rgoogoonani.wgclient.core.quality.Hop
import io.github.rgoogoonani.wgclient.core.quality.RollingWindow
import io.github.rgoogoonani.wgclient.data.TestSummary
import io.github.rgoogoonani.wgclient.data.ThemeMode
import io.github.rgoogoonani.wgclient.data.UsageMode
import io.github.rgoogoonani.wgclient.quality.HopState
import io.github.rgoogoonani.wgclient.quality.LineState
import io.github.rgoogoonani.wgclient.quality.Probe
import io.github.rgoogoonani.wgclient.ui.GameTestState
import io.github.rgoogoonani.wgclient.ui.MainActivity
import io.github.rgoogoonani.wgclient.ui.MainViewModel
import io.github.rgoogoonani.wgclient.vpn.LiveStats
import io.github.rgoogoonani.wgclient.vpn.VpnStatus
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.random.Random

/**
 * Renders every screen with realistic data (Persian + English, dark + light)
 * into build/outputs/roborazzi, and checks the main texts are there.
 */
abstract class ScreenTestBase {
    @get:Rule
    val compose = createEmptyComposeRule()


    protected val app get() = ApplicationProvider.getApplicationContext<App>()
    protected val g get() = app.graph
    private val out = "build/outputs/roborazzi"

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

    protected fun seed(theme: ThemeMode, mode: UsageMode = UsageMode.EVERYDAY) = runBlocking {
        val names = listOf("Germany AWG", "Netherlands", "Turkey fast", "Office OpenVPN", "Finland")
        val tests = listOf(
            TestSummary(48.0, 3.1, 0.0, now(), null),
            TestSummary(92.0, 8.0, 0.0, now(), null),
            TestSummary(36.0, 2.0, 0.0, now(), null),
            TestSummary(-1.0, 0.0, 100.0, now(), "timeout"),
            TestSummary(155.0, 24.0, 4.0, now(), null),
        )
        names.forEachIndexed { i, name ->
            val text = if (i == 3) Fixtures.ovpn else if (i == 0) Fixtures.awg() else Fixtures.wg("203.0.113.${10 + i}:51820")
            val id = g.importer.importText(text, "test").savedIds.single()
            val c = g.configs.get(id)!!
            g.configs.update(c.copy(name = name, favorite = i == 0, capBytes = if (i == 0) 20L shl 30 else null))
            g.configs.saveTest(id, tests[i])
        }
        val first = g.configs.list().first { it.name == "Germany AWG" }
        // 40 days of usage for the charts.
        val rnd = Random(7)
        val day = 86_400_000L
        for (d in 0 until 40) for (h in listOf(9, 14, 21)) {
            val t = now() - d * day - h * 3_600_000L
            g.configs.list().take(3).forEachIndexed { i, c ->
                g.usage.add(c.id, rnd.nextLong(20, 400) shl 20 shr i, rnd.nextLong(2, 40) shl 20 shr i, t)
            }
        }
        g.settings.update {
            it.copy(theme = theme, mode = mode, selectedConfigId = first.id, gameId = "pubg-mobile", gameRegionId = "middle-east", onboardingDone = true)
        }
        g.vpn.set(VpnStatus.Connected(first, now() - 754_000, mode, if (mode == UsageMode.GAMING) "PUBG Mobile" else null))
        g.vpn.setLive(LiveStats(rxBps = 2_400_000.0, txBps = 310_000.0, sessionRx = 812L shl 20, sessionTx = 64L shl 20, serverAddresses = listOf(IpAddress.parse("198.51.100.9")!!)))
        g.lineMonitor.show(lineState(mode == UsageMode.GAMING))
    }

    protected fun now() = System.currentTimeMillis()

    private fun window(base: Double, jitter: Double, lossEvery: Int = 0, spikes: Int = 0): List<Double?> {
        val rnd = Random(base.toInt())
        return (0 until 60).map { i ->
            when {
                lossEvery > 0 && i % lossEvery == 0 -> null
                spikes > 0 && i % (60 / spikes) == 7 -> base * 2.6
                else -> base + rnd.nextDouble(-jitter, jitter)
            }
        }
    }

    private fun lineState(gaming: Boolean): LineState {
        fun hop(h: Hop, label: String, samples: List<Double?>, remote: Boolean, tunnel: Boolean = false): HopState {
            val w = RollingWindow(60).apply { samples.forEach(::add) }
            return HopState(h, Probe(label, "icmp", bypassVpn = !tunnel, label = label), w.stats(), remote, w.values())
        }
        val hops = linkedMapOf(
            Hop.ROUTER to hop(Hop.ROUTER, "192.168.1.1", window(3.0, 1.2), false),
            Hop.IRAN to hop(Hop.IRAN, "178.22.122.100", window(14.0, 2.0), false),
            Hop.VPN_SERVER to hop(Hop.VPN_SERVER, "198.51.100.9", window(34.0, 4.0, spikes = 2), false),
            Hop.VIA_VPN to hop(Hop.VIA_VPN, "1.1.1.1", window(58.0, 5.0), true, tunnel = true),
        )
        if (gaming) hops[Hop.GAME] = hop(Hop.GAME, "PUBG Mobile · Middle East", window(86.0, 9.0, lossEvery = 30), true, tunnel = true)
        return LineState(hops, if (gaming) Diagnosis.ALL_GOOD else Diagnosis.SERVER_ROUTE, onWifi = true, running = true)
    }

    protected fun launch(lang: String): ActivityScenario<MainActivity> {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(lang))
        // Robolectric does not apply per-app locales to resources by itself.
        RuntimeEnvironment.setQualifiers("+$lang")
        val s = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForIdle()
        return s
    }

    protected fun shot(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$out/$name.png")
    }

    protected fun tab(label: String) {
        compose.onNodeWithText(label, useUnmergedTree = true).performClick()
        compose.waitForIdle()
    }
}

/*
 * One scenario per class: Gradle runs each class in a fresh JVM (forkEvery = 1),
 * because Robolectric keeps the first test's app objects around for later
 * activities in the same JVM.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h890dp-xxhdpi")
class PersianScreensTest : ScreenTestBase() {
    @Test
    fun persianDark() {
        seed(ThemeMode.DARK)
        launch("fa").use { scenario ->
            compose.onNodeWithText("روزمره").assertExists()
            compose.onNodeWithText("وصل است").assertExists()
            shot("01_home_fa_dark")
            tab("کانفیگ‌ها")
            compose.onNodeWithText("Turkey fast").assertExists()
            shot("02_configs_fa_dark")
            tab("کیفیت")
            compose.onNodeWithText("مسیر تا سرور VPN کند است").assertExists()
            shot("03_line_fa_dark")
            tab("مصرف")
            shot("05_usage_fa_dark")
            tab("تنظیمات")
            shot("06_settings_fa_dark")
            scenario.onActivity { }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h890dp-xxhdpi")
class GamingScreensTest : ScreenTestBase() {
    @Test
    fun persianGaming() {
        seed(ThemeMode.DARK, UsageMode.GAMING)
        launch("fa").use { scenario ->
            shot("07_home_gaming_fa_dark")
            scenario.onActivity { a ->
                val vm = ViewModelProvider(a)[MainViewModel::class.java]
                val region = g.sharedData.games.value.game("pubg-mobile")!!.regions.first { it.id == "middle-east" }
                val configs = g.configs.list()
                val pings = listOf(71.0, 118.0, 64.0, -1.0, 190.0)
                val results = configs.mapIndexed { i, c ->
                    val p = pings[i]
                    if (p < 0) ConfigGameResult(c, RegionResult(region, listOf(TargetResult(region.targets.first().host, error = "timeout"))), "timeout")
                    else ConfigGameResult(
                        c,
                        RegionResult(region, listOf(TargetResult(
                            region.targets.first().host, scoreMs = p, method = "udp",
                            udp = RttStats(5, if (i == 4) 4 else 5, p - 3, p, p, p + 9, 2.0 + i * 3, if (i == 4) 20.0 else 0.0),
                        ))),
                    )
                }
                vm.showGameTest(GameTestState("pubg-mobile", "middle-east", false, 5, 5, Ranking.rank(results)))
            }
            tab("کیفیت")
            compose.onNodeWithText("سرور بازی‌ها").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("بهترین برای این بازی").assertExists()
            shot("04_games_fa_dark")
            compose.onNodeWithText("خط شما").performClick()
            shot("08_line_gaming_fa_dark")
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h890dp-xxhdpi")
class EnglishScreensTest : ScreenTestBase() {
    @Test
    fun englishLight() {
        seed(ThemeMode.LIGHT)
        launch("en").use {
            compose.onNodeWithText("Everyday").assertExists()
            shot("09_home_en_light")
            tab("Quality")
            shot("10_line_en_light")
            tab("Configs")
            shot("11_configs_en_light")
        }
    }
}

/** The first-run screen; its own class so no other test's activity is around. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h890dp-xxhdpi")
class WelcomeScreenshotTest : ScreenTestBase() {
    @Test
    fun welcomeWithoutConfigs() {
        runBlocking { g.settings.update { it.copy(theme = ThemeMode.DARK) } }
        launch("fa").use {
            shot("00_welcome_fa_dark")
            compose.onNodeWithText("خوش آمدید!").assertExists()
            compose.onNodeWithText("افزودن کانفیگ").performClick()
            compose.waitForIdle()
            compose.onNodeWithText("فایل یا زیپ").assertExists()
            shot("00b_import_fa_dark")
        }
    }
}
