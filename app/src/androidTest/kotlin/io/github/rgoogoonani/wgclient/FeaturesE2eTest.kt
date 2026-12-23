package io.github.rgoogoonani.wgclient

import android.app.NotificationManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.rgoogoonani.wgclient.core.engine.MeasureTarget
import io.github.rgoogoonani.wgclient.core.engine.ProbeResult
import io.github.rgoogoonani.wgclient.core.quality.Hop
import io.github.rgoogoonani.wgclient.core.update.Releases
import io.github.rgoogoonani.wgclient.core.update.Version
import io.github.rgoogoonani.wgclient.data.VpnConfig
import io.github.rgoogoonani.wgclient.quality.Tester
import io.github.rgoogoonani.wgclient.tile.VpnTileService
import io.github.rgoogoonani.wgclient.ui.qr.Qr
import io.github.rgoogoonani.wgclient.update.UpdateProblem
import io.github.rgoogoonani.wgclient.update.UpdateStatus
import io.github.rgoogoonani.wgclient.update.Updater
import io.github.rgoogoonani.wgclient.util.AppLanguage
import io.github.rgoogoonani.wgclient.util.Http
import io.github.rgoogoonani.wgclient.vpn.Notifications
import io.github.rgoogoonani.wgclient.vpn.VpnStatus
import io.github.rgoogoonani.wgclient.widget.StatusWidgetReceiver
import io.github.rgoogoonani.wgclient.work.Jobs
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Importing, testing, monitoring, and the parts of the app outside its own window. */
@RunWith(AndroidJUnit4::class)
class FeaturesE2eTest : E2eBase() {
    private val all = listOf("wg", "awg1", "awg2", "awg3", "ovpn-udp", "ovpn-tcp")

    /** A string in the app's language, as the notification, tile and widget show it. */
    private fun str(id: Int, vararg args: Any) = AppLanguage.wrap(app).getString(id, *args)

    private fun file(name: String, bytes: ByteArray): Uri =
        Uri.fromFile(File(app.cacheDir, name).apply { writeBytes(bytes) })

    // --- newer versions of the app

    private fun updater(installed: String, source: Releases.Source? = null): Updater {
        val dir = File(app.cacheDir, "update-test").apply { deleteRecursively() }
        val state = File(app.cacheDir, "update-test.json").apply { delete() }
        val v = Version.parse(installed)
        return if (source == null) Updater(app, g.scope, g.log, installed = v, stateFile = state, dir = dir)
        else Updater(app, g.scope, g.log, source, v, stateFile = state, dir = dir)
    }

    private fun Updater.downloaded(seconds: Int): UpdateStatus {
        download()
        return eventually("the download", seconds, { status.value }) { it.progress == null && (it.file != null || it.problem != null) }
    }

    /** The API refuses, so the version comes from the feed; the download breaks off twice. */
    @Test
    fun updateOnABadConnection() {
        control("/updates?mode=bad")
        try {
            val u = updater("1.0.0")
            assertTrue(runBlocking { u.check() })
            assertEquals("1.0.1", u.status.value.available?.version.toString())
            val done = u.downloaded(60)
            assertEquals(null, done.problem)
            assertEquals("Green-Ping-Client-1.0.1-x86_64.apk", done.file?.name)
            // The installed version is not offered again, and the file goes.
            assertEquals(null, Updater(app, g.scope, g.log, installed = Version.parse("1.0.1"), stateFile = File(app.cacheDir, "update-test.json"), dir = done.file!!.parentFile!!).status.value.available)
            assertTrue(!done.file.exists())
        } finally {
            control("/updates?mode=none")
        }
    }

    @Test
    fun damagedUpdateIsThrownAway() {
        control("/updates?mode=damaged")
        try {
            val u = updater("1.0.0")
            assertTrue(runBlocking { u.check() })
            assertTrue("آپدیت" in Releases.changes(u.status.value.available!!.notes, "fa"))
            assertEquals(UpdateProblem.DAMAGED, u.downloaded(60).problem)
            assertEquals(emptyList(), File(app.cacheDir, "update-test").list().orEmpty().toList())
        } finally {
            control("/updates?mode=none")
        }
    }

    @Test
    fun noUpdateAndNoServer() {
        val u = updater("1.0.0")
        assertTrue(u.due())
        assertTrue(runBlocking { u.check() })
        assertEquals(null, u.status.value.available)
        assertTrue(!u.due())
        val unreachable = updater("1.0.0", Releases.Source("http://$host:1/api", "http://$host:1/releases"))
        assertTrue(!runBlocking { unreachable.check() })
        assertEquals(UpdateProblem.CHECK, unreachable.status.value.problem)
    }

    /** The real releases: found over the API and the feed, downloaded and verified. */
    @Test
    fun updateFromGitHub() {
        val u = updater("1.0.0-beta.1", Releases.GITHUB)
        val answered = runBlocking { u.check() }
        g.log.snapshot().filter { " update " in "$it" }.forEach { note("$it") }
        assertTrue(answered, "GitHub did not answer")
        val found = u.status.value.available!!
        assertTrue(found.version > Version.parse("1.0.0-beta.3")!!, "found $found")
        note("GitHub offers ${found.version}")
        val done = u.downloaded(180)
        assertEquals(null, done.problem)
        val apk = app.packageManager.getPackageArchiveInfo(done.file!!.path, 0)!!
        assertEquals(found.version.toString(), apk.versionName)
        assertTrue("/releases/tag/" in Http.getText(Releases.GITHUB.feed))
    }

    // --- import

    @Test
    fun subscriptionsOfEveryKind() = runBlocking<Unit> {
        val base = "http://$ABROAD:8099"
        for ((path, names) in listOf("sub" to 2, "sub64" to 1, "sub.zip" to 3, "redirect" to 3)) {
            val r = g.importer.fetchSubscription("$base/$path")
            assertEquals(names, r.imported.size, "$path: ${r.skipped}")
        }
        // A refresh in the background keeps the configs, their names and their usage.
        val url = "$base/sub.zip"
        val sub = g.configs.addSubscription("s", url)
        g.configs.replaceSubscriptionConfigs(sub, g.importer.fetchSubscription(url).imported)
        fun mine() = g.configs.list().map { it.id to it.name }.toSet()
        val before = mine()
        assertEquals(3, before.size)
        Jobs.refreshSubscriptionsNow(app)
        eventually("the refresh", 30, { g.configs.listSubscriptions().single() }) { it.updatedAt != null || it.lastError != null }
        assertEquals(null, g.configs.listSubscriptions().single().lastError)
        assertEquals(before, mine())
        assertEquals(setOf("wg", "awg1", "awg2"), before.map { it.second }.toSet())
    }

    @Test
    fun zipOfRealConfigsConnects() {
        val zip = http(host, "/sub.zip")
        val ids = runBlocking { g.importer.importUris(listOf(file("configs.zip", zip))).savedIds }
        assertEquals(3, ids.size)
        connect(g.configs.list().first { it.name == "awg2" })
        assertVia("10.9.3.", ::appPath, "this app")
    }

    @Test
    fun qrCodesOfEveryConfigCanBeReadBack() {
        for (name in listOf("wg", "awg1", "awg2", "awg3")) {
            val c = add(config(name), name)
            val image = assertNotNull(Qr.encode(c.body), "$name fits in a QR code").asAndroidBitmap()
            val f = File(app.cacheDir, "qr.png")
            f.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertEquals(c.body, Qr.decodeImage(app, Uri.fromFile(f)), name)
        }
    }

    @Test
    fun backupBringsEverythingBack() = runBlocking<Unit> {
        all.forEach { add(config(it), it) }
        settings { it.copy(customDns = listOf("9.9.9.9"), connectOnBoot = true) }
        val uri = file("backup.json", ByteArray(0))
        g.backup.export(uri)
        val before = g.configs.list().map { it.name to it.body }.toSet()
        g.configs.delete(g.configs.list().map { it.id })
        settings { it.copy(customDns = emptyList(), connectOnBoot = false) }
        assertEquals(all.size, g.backup.restore(uri))
        assertEquals(before, g.configs.list().map { it.name to it.body }.toSet())
        val s = g.settings.current()
        assertEquals(listOf("9.9.9.9") to true, s.customDns to s.connectOnBoot)
        settings { it.copy(customDns = emptyList()) }
        connect(g.configs.list().first { it.name == "ovpn-udp" })
        assertVia("10.8.1.", ::appPath, "a restored config")
    }

    // --- quality

    private fun test(configs: List<VpnConfig>, connected: Long?): Map<String, ProbeResult> {
        val out = ConcurrentHashMap<String, ProbeResult>()
        runBlocking {
            g.tester.testAll(configs, listOf(MeasureTarget(ABROAD, tcpPorts = listOf(8099), icmp = true)), connected, withDelay = true) { c, r ->
                out[c.name] = r
                g.configs.saveTest(c.id, Tester.summarize(r))
            }
        }
        return out
    }

    @Test
    fun configsAreTestedWithoutConnecting() {
        val configs = all.map { add(config(it), it) } + add(config("awg1").replace("5182", "5999"), "dead")
        val r = test(configs, connected = null)
        for (name in all) {
            val p = r.getValue(name)
            assertTrue(p.ok && p.targets.any { it.reachable }, "$name: $p")
        }
        val dead = r.getValue("dead")
        assertTrue(dead.targets.none { it.reachable }, "dead: $dead")
        assertDirect(::appPath, "the phone itself during tests")
        val left = app.noBackupFilesDir.listFiles().orEmpty().filter { it.name.startsWith("probe-") }
        assertTrue(left.isEmpty(), "keys left on disk: $left")

        // Smart connect goes to a tested one, never to the dead one.
        settings { it.copy(smartConnect = true) }
        assertTrue(connect(null).config.name in all)
    }

    @Test
    fun configsAreTestedWhileConnected() {
        val configs = all.map { add(config(it), it) }
        connect(configs.first { it.name == "awg1" })
        val r = test(configs, connected = configs.first { it.name == "awg1" }.id)
        for (name in all) assertTrue(r.getValue(name).targets.any { it.reachable }, "$name: ${r[name]}")
        assertVia("10.9.2.", ::appPath, "the connection during tests")
    }

    @Test
    fun lineMonitorMeasuresTheWayThroughTheVpn() {
        val c = add(config("wg"))
        connect(c)
        g.lineMonitor.start(g.monitorTargets(g.settings.run { runBlocking { current() } }, status, g.configs.list()), fullView = true)
        try {
            val s = eventually("samples", 60, { g.lineMonitor.state.value }) { st ->
                listOf(Hop.VPN_SERVER, Hop.VIA_VPN).all { (st.hops[it]?.stats?.received ?: 0) >= 3 }
            }
            assertTrue(s.running)
            assertTrue(assertNotNull(g.lineMonitor.latestVpnPing()) >= 0)
        } finally {
            g.lineMonitor.stop(fullView = true)
        }
    }

    // --- outside the app's window

    private fun notifications() = app.getSystemService(NotificationManager::class.java).activeNotifications.toList()

    @Test
    fun notificationShowsTheVpnAndDisconnects() {
        val c = add(config("wg"), "my server")
        connect(c)
        val n = eventually("the notification", 15, { notifications().firstOrNull { it.id == Notifications.ID_VPN }?.notification }) {
            it?.extras?.getCharSequence("android.title")?.toString() == str(R.string.status_connected)
        }!!
        assertTrue(n.extras.getCharSequence("android.text").toString().startsWith("my server"))
        assertEquals(str(R.string.action_disconnect), n.actions.single().title.toString())
        n.actions.single().actionIntent.send()
        eventually("off", 15, { status to tunnelUp() }) { (s, up) -> s is VpnStatus.Idle && !up }
        eventually("the notification is gone", 10, { notifications().none { it.id == Notifications.ID_VPN } }) { it }
    }

    @Test
    fun dataCapAlert() {
        val c = add(config("wg"), "capped")
        runBlocking { g.configs.update(c.copy(capBytes = 1_000_000)) }
        connect(c)
        http(ABROAD, "/bytes?n=1500000", timeoutMs = 20_000)
        eventually("the alert", 75, { notifications().map { it.notification.extras.getCharSequence("android.title").toString() } }) {
            str(R.string.cap_reached_title, "capped") in it
        }
    }

    @Test
    fun quickSettingsTile() {
        val c = add(config("awg1"), "tile")
        settings { it.copy(smartConnect = false, selectedConfigId = c.id) }
        val tile = ComponentName(app, VpnTileService::class.java).flattenToString()
        shell("cmd statusbar add-tile $tile")
        try {
            Thread.sleep(3000)
            shell("cmd statusbar click-tile $tile")
            eventually("on by the tile", 30, { status }) { it is VpnStatus.Connected }
            assertVia("10.9.2.", ::shellPath, "another app")
            Thread.sleep(1500)
            shell("cmd statusbar click-tile $tile")
            eventually("off by the tile", 15, { status to tunnelUp() }) { (s, up) -> s is VpnStatus.Idle && !up }
        } finally {
            shell("cmd statusbar remove-tile $tile")
        }
    }

    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun clickable(v: View): View? =
        if (v.hasOnClickListeners()) v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { clickable(g.getChildAt(it)) } }

    @Test
    fun homeScreenWidget() {
        val c = add(config("wg"), "from the widget")
        settings { it.copy(smartConnect = false, selectedConfigId = c.id) }
        shell("appwidget grantbind --package ${app.packageName} --user 0")
        val manager = AppWidgetManager.getInstance(app)
        val provider = ComponentName(app, StatusWidgetReceiver::class.java)
        val h = AppWidgetHost(app, 7)
        val id = h.allocateAppWidgetId()
        try {
            assertTrue(manager.bindAppWidgetIdIfAllowed(id, provider), "bind the widget")
            lateinit var view: View
            instrumentation.runOnMainSync {
                h.startListening()
                view = h.createView(app, id, manager.getAppWidgetInfo(id))
            }
            fun shows(title: Int, sub: String, seconds: Int = 20) = eventually("the widget says ${str(title)}", seconds, {
                var t = emptyList<String>()
                instrumentation.runOnMainSync { t = texts(view) }
                t
            }) { str(title) in it && sub in it }

            shows(R.string.status_off, str(R.string.widget_tap))
            instrumentation.runOnMainSync { assertNotNull(clickable(view), "something to tap").performClick() }
            eventually("on by the widget", 30, { status }) { it is VpnStatus.Connected }
            shows(R.string.status_connected, "from the widget")
            // Long after its first drawing it still follows the VPN.
            disconnect()
            shows(R.string.status_off, str(R.string.widget_tap))
        } finally {
            instrumentation.runOnMainSync { h.stopListening() }
            h.deleteAppWidgetId(id)
        }
    }
}
