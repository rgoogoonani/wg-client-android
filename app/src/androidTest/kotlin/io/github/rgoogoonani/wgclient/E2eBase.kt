package io.github.rgoogoonani.wgclient

import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import io.github.rgoogoonani.wgclient.data.AppSettings
import io.github.rgoogoonani.wgclient.data.VpnConfig
import io.github.rgoogoonani.wgclient.vpn.VpnStatus
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TestName
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Base of the emulator tests: the real app, the real VpnService and engines,
 * against the real servers of e2e/servers.sh on the emulator's host.
 */
abstract class E2eBase {
    @get:Rule
    val testName = TestName()

    protected val instrumentation = InstrumentationRegistry.getInstrumentation()
    protected val app get() = instrumentation.targetContext.applicationContext as App
    protected val g get() = app.graph
    protected val host: String = InstrumentationRegistry.getArguments().getString("e2eHost").orEmpty()

    /** False where the test itself answers the system's VPN dialog. */
    protected open val preparesVpn: Boolean get() = true

    @Before
    fun baseSetUp() {
        assumeTrue("no e2e servers (E2E_HOST)", host.isNotEmpty())
        Log.i(TAG, "=== ${javaClass.simpleName}.${testName.methodName}")
        // The user's consent; prepare() then takes the VPN slot like the app does before connecting.
        if (preparesVpn) {
            shell("appops set ${app.packageName} ACTIVATE_VPN allow")
            assertNull(g.vpn.permissionIntent(app), "VPN permission")
        }
        if (preparesVpn && android.os.Build.VERSION.SDK_INT >= 33) shell("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS")
        reset()
    }

    /** True to leave configs and settings behind for e2e/device.sh. */
    protected open val keepsData: Boolean get() = false

    @After
    fun baseTearDown() {
        if (host.isEmpty() || keepsData) return
        svc("wifi enable")
        svc("data enable")
        reset()
    }

    private fun reset() = runBlocking {
        disconnect()
        awaitHost()
        control("/unblock")
        g.configs.listSubscriptions().forEach { g.configs.deleteSubscription(it.id, withConfigs = true) }
        g.configs.delete(g.configs.list().map { it.id })
        g.usage.clear(null)
        // "-e iranDirect false" saves thousands of routes on an emulator without hardware acceleration.
        val iranDirect = InstrumentationRegistry.getArguments().getString("iranDirect") != "false"
        g.settings.update { AppSettings(onboardingDone = true, autoUpdateData = false, iranDirect = iranDirect) }
        g.log.clear()
    }

    // --- device

    protected fun shell(cmd: String): String =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(cmd))
            .use { it.readBytes().toString(Charsets.UTF_8) }

    /** Turns Wi-Fi or mobile data on and off. Android 8's shell may not, but the emulator has root. */
    protected fun svc(what: String) = shell(if (Build.VERSION.SDK_INT < 28) "su 0 svc $what" else "svc $what")

    protected fun <T> eventually(what: String, seconds: Int = 20, read: () -> T, ok: (T) -> Boolean): T {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (true) {
            val v = read()
            if (ok(v)) return v
            if (System.currentTimeMillis() > end) {
                g.log.snapshot().takeLast(60).forEach { Log.i(TAG, "log: $it") }
                fail("$what: still $v after $seconds s\n" + g.log.snapshot().takeLast(25).joinToString("\n"))
            }
            Thread.sleep(200)
        }
    }

    /** True while the phone has a tunnel interface (a leaked engine keeps one alive). */
    protected fun tunnelUp(): Boolean =
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            // One that goes away just now can no longer be asked.
            .any { it.name.startsWith("tun") && runCatching { it.isUp }.getOrDefault(false) }

    /** A measurement for the results (e2e/summary.py prints it). */
    protected fun note(text: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply { putString("note", text) })
    }

    // --- traffic

    /** HTTP over a plain socket, so the app's network security rules play no part. */
    protected fun http(address: String, path: String, port: Int = 8099, timeoutMs: Int = 8000): ByteArray = Socket().use { s ->
        s.connect(InetSocketAddress(address, port), timeoutMs)
        s.soTimeout = timeoutMs
        s.getOutputStream().write("GET $path HTTP/1.0\r\nHost: $address\r\n\r\n".toByteArray())
        val out = ByteArrayOutputStream()
        s.getInputStream().copyTo(out)
        val all = out.toByteArray()
        val text = String(all, Charsets.ISO_8859_1)
        val head = text.indexOf("\r\n\r\n")
        check(head > 0 && text.substringBefore("\r\n").contains(" 200")) { "bad answer: ${text.take(80)}" }
        all.copyOfRange(head + 4, all.size)
    }

    /** Wi-Fi that was just switched back on takes a while on the emulator, and Android is offline meanwhile. */
    private fun awaitHost() {
        val start = System.currentTimeMillis()
        eventually("the test server is reachable", 60, { runCatching { http(host, "/ip") }.exceptionOrNull()?.message }) { it == null }
        val ms = System.currentTimeMillis() - start
        if (ms > 2000) note("the phone was offline for $ms ms before or after ${testName.methodName}")
    }

    protected fun control(path: String): String = http(host, path).decodeToString()

    /** Address a request from this app arrives from: 10.9.x.2 / 10.8.x.2 is inside that VPN. */
    protected fun appPath(address: String = ABROAD): String =
        runCatching { http(address, "/ip", timeoutMs = 4000).decodeToString() }.getOrElse { "failed: ${it.message}" }

    /** The same for another app (the shell user, package com.android.shell). */
    protected fun shellPath(address: String = ABROAD): String =
        shell("sh /data/local/tmp/who.sh $address").trim().ifEmpty { "failed" }

    // --- app

    protected fun config(name: String): String = control("/config/$name")

    protected fun add(text: String, name: String? = null): VpnConfig = runBlocking {
        val id = g.importer.importText(text, "test").savedIds.single()
        if (name != null) g.configs.update(g.configs.get(id)!!.copy(name = name))
        g.configs.get(id)!!
    }

    protected fun settings(f: (AppSettings) -> AppSettings) = runBlocking { g.settings.update(f) }

    protected val status get() = g.vpn.status.value

    protected fun connect(c: VpnConfig? = null, seconds: Int = 30): VpnStatus.Connected {
        val before = status
        g.vpn.connect(app, c?.id)
        val s = eventually("connect ${c?.name}", seconds, { status }) {
            if (it is VpnStatus.Failed && it !== before) fail("connect ${c?.name} failed: $it\n" + g.log.snapshot().takeLast(25).joinToString("\n"))
            it is VpnStatus.Connected && (c == null || it.config.id == c.id)
        }
        return s as VpnStatus.Connected
    }

    protected fun disconnect() {
        if (status !is VpnStatus.Idle) g.vpn.disconnect(app)
        eventually("disconnect", 20, { status to tunnelUp() }) { (s, up) -> !s.isActive && !up }
    }

    protected fun assertVia(prefix: String, path: () -> String, what: String) {
        val p = eventually("$what through $prefix", 15, path) { it.startsWith(prefix) }
        assertTrue(p.startsWith(prefix))
    }

    protected fun assertDirect(path: () -> String, what: String, address: String = ABROAD) {
        assertEquals(address, eventually("$what direct", 15, path) { it == address })
    }

    companion object {
        const val TAG = "E2E"

        /** Addresses of the emulator's host, one per kind of route (e2e/servers.sh). */
        const val ABROAD = "203.0.113.10"
        const val IRAN = "2.144.0.10"
        const val LAN = "192.168.77.10"
    }
}
