package io.github.rgoogoonani.wgclient

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import io.github.rgoogoonani.wgclient.core.importer.AmneziaKey
import io.github.rgoogoonani.wgclient.util.AppLanguage
import io.github.rgoogoonani.wgclient.vpn.VpnStatus
import kotlinx.coroutines.runBlocking
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.util.regex.Pattern
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Fingers on the screen: the app's own window and the system's dialogs. Runs
 * first on a fresh install (e2e/run.sh), so Android still asks for the VPN.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class UiE2eTest : E2eBase() {
    override val preparesVpn get() = testName.methodName != FIRST
    private val device = UiDevice.getInstance(instrumentation)

    private fun str(id: Int, vararg args: Any) = AppLanguage.wrap(app).getString(id, *args)

    private fun find(s: BySelector, seconds: Int = 15): UiObject2 = device.wait(Until.findObject(s), seconds * 1000L)
        ?: run {
            shot("missing")
            val there = device.findObjects(By.text(Pattern.compile("(?s).+"))).mapNotNull { runCatching { it.text }.getOrNull() }
            fail("not on the screen: $s; there is: $there")
        }

    private fun tap(id: Int) = click(By.text(str(id)))

    /** A page that is still being drawn may replace what was just found. */
    private fun click(s: BySelector) {
        repeat(3) {
            try {
                return find(s).click()
            } catch (_: StaleObjectException) {
                Thread.sleep(300)
            }
        }
        find(s).click()
    }

    private fun shot(name: String) {
        shell("mkdir -p $SHOTS")
        shell("screencap -p $SHOTS/api${Build.VERSION.SDK_INT}-$name.png")
    }

    private fun launch(intent: Intent = app.packageManager.getLaunchIntentForPackage(app.packageName)!!) {
        app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        device.wait(Until.hasObject(By.pkg(app.packageName).depth(0)), 20_000)
    }

    /** The orb: its label is part of the clickable circle. */
    private fun tapOrb(label: Int) = tap(label)

    @Test
    fun a_firstRunFromWelcomeToConnected() {
        launch()
        find(By.text(str(R.string.welcome_title)))
        shot("welcome")
        tap(R.string.add_config)
        tap(R.string.import_text)
        find(By.clazz("android.widget.EditText")).text = config("wg")
        tap(R.string.save)
        find(By.text(str(R.string.tap_to_connect)))
        tapOrb(R.string.connect)
        // Android 13+ asks about notifications, and every version about the VPN.
        device.wait(Until.findObject(By.res("com.android.permissioncontroller:id/permission_allow_button")), if (Build.VERSION.SDK_INT >= 33) 8000 else 1)?.click()
        val ok = device.wait(Until.findObject(By.res("android:id/button1")), 15_000) ?: run { shot("no-consent"); fail("Android did not ask for the VPN") }
        shot("vpn-consent")
        ok.click()
        eventually("connected by the button", 30, { status }) { it is VpnStatus.Connected }
        find(By.text(str(R.string.status_connected)))
        assertVia("10.9.1.", ::shellPath, "another app")
        shot("connected")
        tapOrb(R.string.disconnect)
        eventually("off by the button", 15, { status to tunnelUp() }) { (s, up) -> s is VpnStatus.Idle && !up }
        find(By.text(str(R.string.tap_to_connect)))
    }

    @Test
    fun everyScreenInBothLanguagesAndThemes() {
        listOf("wg", "awg1", "awg3", "ovpn-udp").forEach { add(config(it), it) }
        launch()
        for ((lang, langName) in listOf("en" to R.string.lang_en, "fa" to R.string.lang_fa)) {
            for ((theme, themeName) in listOf("dark" to R.string.theme_dark, "light" to R.string.theme_light)) {
                tap(R.string.tab_settings)
                scrollTo(By.text(str(langName))).click()
                eventually("language $lang", 10, { AppLanguage.current(app) }) { it == lang }
                Thread.sleep(1500)
                scrollTo(By.text(str(themeName))).click()
                Thread.sleep(700)
                for (tab in listOf(R.string.tab_home, R.string.tab_configs, R.string.tab_quality, R.string.tab_usage, R.string.tab_settings)) {
                    tap(tab)
                    Thread.sleep(900)
                    shot("$lang-$theme-${app.resources.getResourceEntryName(tab)}")
                }
            }
        }
    }

    private fun scrollTo(s: BySelector): UiObject2 {
        repeat(12) {
            device.findObject(s)?.let { return it }
            device.swipe(device.displayWidth / 2, device.displayHeight * 6 / 10, device.displayWidth / 2, device.displayHeight * 3 / 10, 12)
            Thread.sleep(400)
        }
        shot("missing"); fail("not found by scrolling: $s")
    }

    @Test
    fun linksAskFirst() {
        val key = AmneziaKey.encode(
            """{"containers":[{"container":"amnezia-awg","awg":{"last_config":${org.json.JSONObject.quote(org.json.JSONObject().put("config", config("awg1")).toString())}}}],"description":"linked"}"""
        )
        fun open() = launch(Intent(Intent.ACTION_VIEW, Uri.parse(key)).setPackage(app.packageName))
        open()
        tap(R.string.cancel)
        Thread.sleep(1500)
        assertEquals(0, g.configs.list().size)
        open()
        shot("link")
        tap(R.string.link_add)
        eventually("the linked config", 10, { g.configs.list().map { it.name } }) { it == listOf("linked") }
    }

    @Test
    fun rotatingWhileConnecting() {
        val c = add(config("wg"))
        settings { it.copy(smartConnect = false, selectedConfigId = c.id) }
        launch()
        tapOrb(R.string.connect)
        try {
            device.setOrientationLeft()
            eventually("connected", 30, { status }) { it is VpnStatus.Connected }
            find(By.text(str(R.string.tab_home)))
            shot("landscape")
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
        find(By.text(str(R.string.status_connected)))
    }

    /** From the card on the home page to Android's installer. */
    @Test
    fun updateFromTheHomePage() {
        control("/updates?mode=ok")
        try {
            launch()
            tap(R.string.tab_settings)
            scrollTo(By.text(str(R.string.update_check))).click()
            find(By.text(str(R.string.update_title, "1.0.1")))
            find(By.textContains("• "))
            shot("update")
            device.pressBack()
            tap(R.string.tab_home)
            // The settings have a row with the same text, which fades out meanwhile.
            device.wait(Until.gone(By.text(str(R.string.update_auto))), 10_000)
            tapOrb(R.string.update_card_hint)
            // The installer opens without another tap. The rest is e2e/update.sh: it ends this process.
            tap(R.string.update_install)
            val installer = By.pkg(Pattern.compile(".*packageinstaller"))
            find(installer, 60)
            shot("installer")
            device.pressBack()
            device.wait(Until.gone(installer), 5000)
            launch()
            tap(R.string.update_later)
            find(By.text(str(R.string.mode_everyday)))
            assertTrue(device.wait(Until.gone(By.text(str(R.string.update_card_hint))), 10_000), "the card goes away")
        } finally {
            control("/updates?mode=none")
            runBlocking { g.updater.check() }
        }
    }

    private companion object {
        const val FIRST = "a_firstRunFromWelcomeToConnected"
        const val SHOTS = "/data/local/tmp/shots"
    }
}
