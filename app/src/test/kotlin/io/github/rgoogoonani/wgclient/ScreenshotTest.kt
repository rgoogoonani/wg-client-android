package io.github.rgoogoonani.wgclient

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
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
import io.github.rgoogoonani.wgclient.core.update.Release
import io.github.rgoogoonani.wgclient.core.update.Version
import io.github.rgoogoonani.wgclient.data.TestSummary
import io.github.rgoogoonani.wgclient.data.ThemeMode
import io.github.rgoogoonani.wgclient.data.UsageMode
import io.github.rgoogoonani.wgclient.quality.HopState
import io.github.rgoogoonani.wgclient.quality.LineState
import io.github.rgoogoonani.wgclient.quality.Probe
import io.github.rgoogoonani.wgclient.ui.GameTestState
import io.github.rgoogoonani.wgclient.ui.MainActivity
import io.github.rgoogoonani.wgclient.ui.MainViewModel
import io.github.rgoogoonani.wgclient.update.UpdateProblem
import io.github.rgoogoonani.wgclient.update.UpdateStatus
import io.github.rgoogoonani.wgclient.vpn.LiveStats
import io.github.rgoogoonani.wgclient.util.AppLanguage
import io.github.rgoogoonani.wgclient.vpn.VpnStatus
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import org.robolectric.Shadows.shadowOf
import kotlin.test.assertEquals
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
    protected val out = "build/outputs/roborazzi"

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
        AppLanguage.set(app, lang)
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

    /** Reads a label in the launched locale, so tests follow wording changes. */
    protected fun str(id: Int): String = RuntimeEnvironment.getApplication().getString(id)

    protected fun <T> eventually(read: () -> T, ok: (T) -> Boolean): T {
        val end = System.currentTimeMillis() + 5_000
        while (true) {
            compose.waitForIdle()
            val v = read()
            if (ok(v) || System.currentTimeMillis() > end) return v
            Thread.sleep(50)
        }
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
            compose.onNodeWithText(str(R.string.mode_everyday)).assertExists()
            compose.onNodeWithText(str(R.string.status_connected)).assertExists()
            shot("01_home_fa_dark")
            tab(str(R.string.tab_configs))
            compose.onNodeWithText("Turkey fast").assertExists()
            shot("02_configs_fa_dark")
            tab(str(R.string.tab_quality))
            compose.onNodeWithText(str(R.string.diag_server_route)).assertExists()
            shot("03_line_fa_dark")
            tab(str(R.string.tab_usage))
            shot("05_usage_fa_dark")
            tab(str(R.string.tab_settings))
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
            tab(str(R.string.tab_quality))
            compose.onNodeWithText(str(R.string.tab_games)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(str(R.string.best_for_game)).assertExists()
            shot("04_games_fa_dark")
            compose.onNodeWithText(str(R.string.tab_line)).performClick()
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
            compose.onNodeWithText(str(R.string.mode_everyday)).assertExists()
            shot("09_home_en_light")
            tab("Quality")
            shot("10_line_en_light")
            tab("Configs")
            shot("11_configs_en_light")
            compose.onNodeWithText("Turkey fast").performClick()
            tab(str(R.string.show_qr))
            // Made in the background.
            compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription(str(R.string.show_qr))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(isDialog()).captureRoboImage("$out/16_qr_en_light.png")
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
            compose.onNodeWithText(str(R.string.welcome_title)).assertExists()
            compose.onNodeWithText(str(R.string.add_config)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(str(R.string.import_file)).assertExists()
            shot("00b_import_fa_dark")
        }
    }
}

/** A newer version of the app: the card, its page and the settings. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h890dp-xxhdpi")
class UpdateScreensTest : ScreenTestBase() {
    private val notes = """
        ## Green Ping Client

        ### تغییرات بتا ۶
        - **بررسی خودکار آپدیت:** نسخه جدید داخل برنامه خبر داده می‌شود و با یک دکمه نصب می‌شود.
        - اتصال سریع‌تر OpenVPN روی اندروید ۸

        ### وضعیت این نسخه
        نباید دیده شود

        ---

        ### Changes
        - **Updates** from inside the app
    """.trimIndent()

    @Test
    fun newVersion() {
        seed(ThemeMode.DARK)
        val v = Version.parse("1.0.0-beta.6")!!
        val file = "Green-Ping-Client-1.0.0-beta.6-universal.apk"
        val new = UpdateStatus(available = Release(v, notes, mapOf(file to 31_079_092L)), checkedAt = now())
        g.updater.show(new)
        launch("fa").use {
            shot("13_update_card_fa_dark")
            compose.onNodeWithText(str(R.string.update_card_hint)).performClick()
            compose.onNodeWithText("بررسی خودکار آپدیت:", substring = true).assertExists()
            compose.onNodeWithText("نباید دیده شود", substring = true).assertDoesNotExist()
            shot("14_update_fa_dark")
            g.updater.show(new.copy(progress = 0.4f))
            compose.onNodeWithText(str(R.string.cancel)).assertExists()
            shot("14b_update_downloading_fa_dark")
            g.updater.show(new.copy(problem = UpdateProblem.DOWNLOAD))
            compose.onNodeWithText(str(R.string.update_download_failed)).assertExists()
            shot("14c_update_failed_fa_dark")
            // On the card and on the page over it.
            compose.onAllNodesWithText(str(R.string.update_later)).onLast().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(str(R.string.update_card_hint)).assertDoesNotExist()
            tab(str(R.string.tab_settings))
            compose.onNodeWithText(str(R.string.about)).performScrollTo()
            shot("15_update_settings_fa_dark")
        }
    }
}

/** Gaming mode's game picker, fed with a few installed apps. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h890dp-xxhdpi")
class GamePickerScreenTest : ScreenTestBase() {
    private fun install(pkg: String, label: String, game: Boolean) {
        val ai = ApplicationInfo().apply {
            packageName = pkg
            nonLocalizedLabel = label
            if (game) category = ApplicationInfo.CATEGORY_GAME
        }
        val pi = PackageInfo().apply {
            packageName = pkg
            applicationInfo = ai
            requestedPermissions = arrayOf(android.Manifest.permission.INTERNET)
        }
        shadowOf(app.packageManager).installPackage(pi)
    }

    @Test
    fun pickGamesFromInstalledApps() {
        install("com.tencent.ig", "PUBG MOBILE", game = true)
        // The server list knows Free Fire, although Android does not call it a game here.
        install("com.dts.freefireth", "Free Fire", game = false)
        install("com.supercell.clashroyale", "Clash Royale", game = true)
        install("com.example.racing", "Asphalt Racing", game = true)
        install("com.discord", "Discord", game = false)
        install("org.telegram.messenger", "Telegram", game = false)
        seed(ThemeMode.DARK, UsageMode.GAMING)
        runBlocking { g.settings.update { it.copy(gameApps = setOf("com.tencent.ig")) } }
        launch("fa").use {
            compose.onRoot().performTouchInput { swipeUp(durationMillis = 400) }
            compose.waitForIdle()
            shot("13_home_game_card_fa_dark")
            compose.onNodeWithText(str(R.string.game_apps), useUnmergedTree = true).performScrollTo()
            compose.onNodeWithText(str(R.string.game_apps), useUnmergedTree = true).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(str(R.string.installed_games)).assertExists()
            compose.onNodeWithText("Free Fire").assertExists()
            compose.onNodeWithText(str(R.string.other_apps)).assertExists()
            shot("12_pick_games_fa_dark")
            compose.onNodeWithText("Clash Royale").performClick()
            // Settings are written off the main thread: poll in real time.
            val s = eventually({ runBlocking { g.settings.current() } }) { it.gameApps.size == 2 }
            assertEquals(setOf("com.tencent.ig", "com.supercell.clashroyale"), s.gameApps)
            // PUBG is still picked, so the ping test stays on PUBG Mobile.
            assertEquals("pubg-mobile", s.gameId)
        }
    }
}

