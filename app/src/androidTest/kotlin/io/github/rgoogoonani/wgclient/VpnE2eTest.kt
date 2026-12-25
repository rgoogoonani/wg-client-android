package io.github.rgoogoonani.wgclient

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.rgoogoonani.wgclient.core.config.Protocol
import io.github.rgoogoonani.wgclient.data.SplitMode
import io.github.rgoogoonani.wgclient.data.UsageMode
import io.github.rgoogoonani.wgclient.data.VpnConfig
import io.github.rgoogoonani.wgclient.engine.EngineError
import io.github.rgoogoonani.wgclient.vpn.VpnStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Every protocol, routing choice and recovery path through the real VpnService. */
@RunWith(AndroidJUnit4::class)
class VpnE2eTest : E2eBase() {

    /** Connects, checks both apps' path, DNS + HTTPS to the real internet, usage, and a clean stop. */
    private fun fullTour(name: String, subnet: String, protocol: Protocol, prepare: (VpnConfig) -> VpnConfig = { it }) {
        val c = prepare(add(config(name), name))
        assertEquals(protocol, c.protocol)
        assertDirect(::appPath, "before connecting")
        connect(c)
        assertVia(subnet, ::appPath, "this app")
        assertVia(subnet, ::shellPath, "another app")

        // Any answer will do: it came over DNS and verified TLS, and Cloudflare turns some CI addresses away with 403.
        eventually("the real internet through $name", 20, {
            runCatching {
                (URL("https://cp.cloudflare.com/generate_204").openConnection() as HttpURLConnection).run {
                    connectTimeout = 5000; readTimeout = 5000; responseCode
                }
            }.getOrElse { it.toString() }
        }) { it is Int }

        assertEquals(3_000_000, http(ABROAD, "/bytes?n=3000000", timeoutMs = 20_000).size)
        eventually("live session counter", 10, { g.vpn.live.value.sessionRx }) { it >= 3_000_000 }
        eventually("usage saved while connected", 12, { g.monthTotals()[c.id]?.rx ?: 0 }) { it >= 3_000_000 }
        assertIs<VpnStatus.Connected>(status, "still connected after usage was saved")

        disconnect()
        assertDirect(::appPath, "after disconnecting")
        assertDirect(::shellPath, "another app after disconnecting")
    }

    /** Before Android 13 "Iranian sites without VPN" takes many routes, which the system adds one by one. */
    @Test
    fun trafficIsInsideRightAfterConnecting() {
        settings { it.copy(iranDirect = true) }
        val start = SystemClock.elapsedRealtime()
        connect(add(config("wg")))
        val connected = SystemClock.elapsedRealtime()
        eventually("traffic inside", 60, ::shellPath) { it.startsWith("10.9.1.") }
        val inside = SystemClock.elapsedRealtime()
        note("connected after ${connected - start} ms, all traffic inside ${inside - connected} ms later")
        assertTrue(inside - connected < 2000, "traffic went around the VPN for ${inside - connected} ms")
        assertTrue(connected - start < 10_000, "connecting took ${connected - start} ms")
        disconnect()
    }

    @Test fun wireguard() = fullTour("wg", "10.9.1.", Protocol.WIREGUARD)
    @Test fun amneziaWg1() = fullTour("awg1", "10.9.2.", Protocol.AMNEZIAWG)
    @Test fun amneziaWg2() = fullTour("awg2", "10.9.3.", Protocol.AMNEZIAWG)
    @Test fun amneziaWg31() = fullTour("awg3", "10.9.4.", Protocol.AMNEZIAWG)
    @Test fun openVpnUdp() = fullTour("ovpn-udp", "10.8.1.", Protocol.OPENVPN)
    @Test fun openVpnTcp() = fullTour("ovpn-tcp", "10.8.2.", Protocol.OPENVPN)

    @Test
    fun openVpnWithPassword() {
        fun with(user: String?, pass: String?) = { c: VpnConfig ->
            runBlocking { g.configs.update(c.copy(username = user, password = pass)); g.configs.get(c.id)!! }
        }
        val c = add(config("ovpn-auth"), "login")
        fun failure(): EngineError? {
            val before = status
            g.vpn.connect(app, c.id)
            val s = eventually("a clear failure", 40, { status }) { it !== before && (it is VpnStatus.Failed || it is VpnStatus.Connected) }
            return assertIs<VpnStatus.Failed>(s).error
        }
        assertEquals(EngineError.NEEDS_CREDENTIALS, failure())
        with("reza", "wrong")(c)
        // More than once: OpenVPN exits right after it said why.
        repeat(5) { assertEquals(EngineError.AUTH, failure()) }
        // Quotes, spaces and backslashes survive the management protocol.
        with("reza", "p@ss \"word\\1")(c)
        connect(g.configs.get(c.id)!!)
        assertVia("10.8.3.", ::appPath, "this app")
        g.log.clear() // of the failures above
        // The restarted server no longer knows the session's token: that is not a wrong password.
        control("/restart?name=ovpn-auth")
        eventually("the restart is noticed", 40, { status }) { it is VpnStatus.Reconnecting }
        eventually("logged in again", 60, { status }) {
            assertTrue(it !is VpnStatus.Failed, "the expired session was taken for a wrong password: $it")
            it is VpnStatus.Connected
        }
        assertTrue(g.log.snapshot().none { "engine failed" in it }, "OpenVPN had to be started again")
        assertVia("10.8.3.", ::appPath, "after the restart")
    }

    /** Servers that know one old cipher only. */
    @Test
    fun openVpnOldServer() {
        connect(add(config("ovpn-old"), "old"))
        assertVia("10.8.4.", ::appPath, "this app")
        disconnect()
    }

    @Test
    fun hostNameEndpoint() {
        val c = add(config("awg1").replace(host, "10-0-2-2.sslip.io"), "named")
        connect(c)
        assertVia("10.9.2.", ::appPath, "this app")
    }

    // --- routing

    @Test
    fun iranAndHomeNetworkStayDirect() {
        val c = add(config("wg"))
        connect(c)
        assertVia("10.9.1.", ::appPath, "abroad")
        assertDirect({ appPath(IRAN) }, "Iran", IRAN)
        assertDirect({ shellPath(IRAN) }, "Iran from another app", IRAN)
        assertDirect({ appPath(LAN) }, "home network", LAN)
        disconnect()

        settings { it.copy(iranDirect = false, bypassLan = false) }
        connect(c)
        assertVia("10.9.1.", { appPath(IRAN) }, "Iran with the switch off")
        assertVia("10.9.1.", { appPath(LAN) }, "home network with the switch off")
    }

    @Test
    fun privateNetworksOfTheConfigAreReachable() {
        // An office-style config: only the home network range goes through the VPN.
        val c = add(config("wg").replace("AllowedIPs = 0.0.0.0/0", "AllowedIPs = 10.9.1.0/24, 192.168.77.0/24"))
        connect(c)
        assertVia("10.9.1.", { appPath(LAN) }, "the network the config is for")
        assertDirect(::appPath, "everything else")
    }

    @Test
    fun splitTunnelByApp() {
        val c = add(config("wg"))
        settings { it.copy(splitMode = SplitMode.ONLY_SELECTED, splitApps = setOf(SHELL)) }
        connect(c)
        assertVia("10.9.1.", ::shellPath, "the selected app")
        disconnect()

        settings { it.copy(splitMode = SplitMode.ONLY_SELECTED, splitApps = setOf("com.android.settings")) }
        connect(c)
        assertDirect(::shellPath, "an app that is not selected")
        disconnect()

        settings { it.copy(splitMode = SplitMode.EXCEPT_SELECTED, splitApps = setOf(SHELL)) }
        connect(c)
        assertDirect(::shellPath, "the excluded app")
        assertVia("10.9.1.", ::appPath, "this app")
    }

    @Test
    fun gamingModeTunnelsOnlyTheGame() {
        // No keepalive and no traffic from the picked app: the handshake must not wait for either.
        val c = add(config("awg2"))
        settings { it.copy(mode = UsageMode.GAMING, gameApps = setOf(SHELL)) }
        val s = connect(c)
        assertEquals(UsageMode.GAMING, s.mode)
        assertVia("10.9.3.", ::shellPath, "the game")
        disconnect()
        settings { it.copy(gameApps = setOf("com.android.settings")) }
        connect(c)
        assertDirect(::shellPath, "another app")
    }

    @Test
    fun customDnsIsUsed() {
        val c = add(config("wg").replace("DNS = 1.1.1.1", "DNS = 10.9.1.77"))
        settings { it.copy(customDns = listOf("8.8.8.8")) }
        connect(c)
        eventually("a name through the custom DNS", 20, {
            runCatching { java.net.InetAddress.getByName("one.one.one.one").hostAddress.orEmpty() }.getOrElse { it.toString() }
        }) { it == "1.1.1.1" || it == "1.0.0.1" }
    }

    // --- failures and recovery

    @Test
    fun failsOverToAWorkingConfig() {
        val dead = add(config("awg1").replace("5182", "5999"), "dead")
        val good = add(config("wg"), "good")
        g.vpn.connect(app, dead.id)
        val s = eventually("failover", 60, { status }) { it is VpnStatus.Connected || it is VpnStatus.Failed }
        assertEquals(good.id, assertIs<VpnStatus.Connected>(s).config.id)
        assertVia("10.9.1.", ::appPath, "this app")
        disconnect()

        settings { it.copy(failover = false) }
        g.vpn.connect(app, dead.id)
        val f = eventually("no failover", 40, { status }) { it is VpnStatus.Connected || it is VpnStatus.Failed }
        assertEquals(EngineError.HANDSHAKE_TIMEOUT, assertIs<VpnStatus.Failed>(f).error)
        assertDirect(::appPath, "after giving up")
    }

    /** The networks other than VPNs, as `svc` calls them, with the one in use first. Only without a VPN. */
    @Suppress("DEPRECATION")
    private fun networks(): List<String> {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        fun nameOf(n: Network?): String? {
            val caps = n?.let(cm::getNetworkCapabilities) ?: return null
            return when {
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> null
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> null
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "data"
                else -> null
            }
        }
        return (listOf(nameOf(cm.activeNetwork)) + cm.allNetworks.map(::nameOf)).filterNotNull().distinct()
    }

    /** Wi-Fi goes away and comes back; or mobile data, while the system finds no internet behind the Wi-Fi. */
    @Test
    fun switchesBetweenWifiAndMobileData() {
        for ((name, subnet) in listOf("wg" to "10.9.1.", "ovpn-udp" to "10.8.1.", "ovpn-tcp" to "10.8.2.")) {
            val networks = networks()
            note("networks before $name: $networks")
            assumeTrue("this emulator has no Wi-Fi", "wifi" in networks)
            val c = add(config(name), name)
            connect(c)
            // Not the one Android used before: right after the last round it may just have come back to Wi-Fi.
            val used = if (g.log.snapshot().last { "vpn network" in it }.contains("Wi-Fi")) "wifi" else "data"
            assertVia(subnet, ::appPath, "$name on $used")
            svc("$used disable")
            eventually("the app notices the network change", 20, { g.log.snapshot() }) { l -> l.any { "network changed" in it } }
            eventually("$name on the other network", 40, ::appPath) { it.startsWith(subnet) }
            eventually("$name is shown as connected", 20, { status }) { it is VpnStatus.Connected }
            svc("$used enable")
            Thread.sleep(8000)
            eventually("$name back on $used", 40, ::appPath) { it.startsWith(subnet) }
            eventually("$name is shown as connected", 20, { status }) { it is VpnStatus.Connected }
            disconnect()
            g.log.clear()
        }
    }

    @Test
    fun openVpnServerRestart() {
        for ((name, subnet) in listOf("ovpn-udp" to "10.8.1.", "ovpn-tcp" to "10.8.2.")) {
            val c = add(config(name), name)
            connect(c)
            assertVia(subnet, ::appPath, name)
            val outside = OutsideWatch()
            control("/restart?name=$name")
            eventually("$name notices", 40, { status }) { it is VpnStatus.Reconnecting }
            eventually("$name is connected again", 60, { status }) { it is VpnStatus.Connected }
            assertVia(subnet, ::appPath, "$name after the restart")
            outside.stop()
            assertTrue(ABROAD !in outside.seen, "traffic left the VPN while $name reconnected")
            disconnect()
        }
    }

    /** Filters often block one direction only: the server is still heard, but it hears nothing. */
    @Test
    fun wireguardServerStopsHearingUs() {
        settings { it.copy(failover = false) }
        connect(add(config("wg") + "PersistentKeepalive = 5\n"))
        control("/block?port=51821&deaf=1")
        val end = SystemClock.elapsedRealtime() + 130_000
        while (status is VpnStatus.Connected && SystemClock.elapsedRealtime() < end) appPath()
        assertTrue(
            status !is VpnStatus.Connected,
            "the blocked connection was not noticed\n" + g.log.snapshot().takeLast(40).joinToString("\n")
        )
        control("/unblock")
        eventually("connected again", 90, { status }) { it is VpnStatus.Connected }
        assertVia("10.9.1.", ::appPath, "after the block")
    }

    @Test
    fun wireguardServerDiesAndComesBack() {
        settings { it.copy(failover = false) }
        val c = add(config("wg") + "PersistentKeepalive = 5\n")
        connect(c)
        val outside = OutsideWatch()
        control("/block?port=51821")
        // Data unanswered for 15 s, then a handshake every 5 s: dead after about 40 s.
        eventually("the drop is noticed", 100, { status }) { it !is VpnStatus.Connected }
        // Longer than one connection attempt: the app must keep trying, not give up.
        Thread.sleep(30_000)
        assertTrue(status.isActive, "auto-reconnect gave up: $status")
        control("/unblock")
        eventually("connected again", 90, { status }) { it is VpnStatus.Connected }
        assertVia("10.9.1.", ::appPath, "after the server came back")
        outside.stop()
        assertTrue(ABROAD !in outside.seen, "traffic left the VPN while reconnecting")
    }

    /** WireGuard is silent without traffic; that must not look like a dead server. */
    @Test
    fun idleTunnelIsLeftAlone() {
        connect(add(config("wg")))
        http(ABROAD, "/bytes?n=200000", timeoutMs = 20_000)
        val end = SystemClock.elapsedRealtime() + 80_000
        while (SystemClock.elapsedRealtime() < end) {
            assertIs<VpnStatus.Connected>(status, "the idle tunnel was given up")
            Thread.sleep(500)
        }
        assertTrue(g.log.snapshot().none { "reconnecting" in it }, "the idle tunnel was reconnected")
        assertVia("10.9.1.", ::appPath, "after the quiet time")
    }

    /**
     * Android takes the old tun's routes away before it adds those of the new one. Only its own
     * "block connections without VPN" (e2e/device.sh) covers that moment; the app keeps it short.
     */
    @Test
    fun switchingConfigsLeavesNoGap() {
        val a = add(config("wg"), "a")
        val b = add(config("awg1"), "b")
        connect(a)
        val outside = OutsideWatch()
        repeat(3) { connect(b); connect(a) }
        val longest = outside.stop()
        note("longest moment outside the VPN while switching: $longest ms, paths ${outside.seen}")
        // Android 13 needs one route where older versions need up to 2000.
        assertTrue(longest < if (Build.VERSION.SDK_INT >= 33) 1500 else 3000, "requests left the VPN for $longest ms while switching")
    }

    /** Asks for its own address all the time and measures for how long it is not the VPN's. */
    private inner class OutsideWatch {
        val seen: MutableSet<String> = java.util.Collections.synchronizedSet(LinkedHashSet())
        private var longest = 0L
        @Volatile private var stopped = false
        private val thread = kotlin.concurrent.thread {
            var since = 0L
            while (!stopped) {
                val asked = SystemClock.elapsedRealtime()
                val path = runCatching { http(ABROAD, "/ip", timeoutMs = 1000).decodeToString() }.getOrDefault("-")
                seen += path
                if (path == ABROAD) {
                    if (since == 0L) since = asked
                    longest = maxOf(longest, SystemClock.elapsedRealtime() - since)
                } else since = 0
            }
        }

        /** The longest time in milliseconds; 0 when nothing ever left the VPN. */
        fun stop(): Long {
            stopped = true
            thread.join()
            return longest
        }
    }

    @Test
    fun quickOnOffLeavesNothingBehind() {
        val c = add(config("awg1").replace(host, "10-0-2-2.sslip.io"), "named")
        for (pause in listOf(0L, 20, 60, 150, 300, 600)) {
            g.vpn.connect(app, c.id)
            Thread.sleep(pause)
            g.vpn.disconnect(app)
            // Whatever the timing, the last tap wins.
            Thread.sleep(1500)
            eventually("off after a tap $pause ms later", 10, { status to tunnelUp() }) { (s, up) -> !s.isActive && !up }
            Thread.sleep(1000)
            assertEquals(false, status.isActive || tunnelUp(), "the VPN came back by itself ($pause ms)")
        }
        connect(c)
        assertVia("10.9.2.", ::appPath, "a normal connection afterwards")
    }

    @Test
    fun deletingTheConnectedConfigOrSubscription() {
        val other = add(config("awg1"), "other")
        val sub = runBlocking { g.configs.addSubscription("s", "http://$ABROAD:8099/sub.zip") }
        runBlocking { g.configs.replaceSubscriptionConfigs(sub, g.importer.fetchSubscription("http://$ABROAD:8099/sub.zip").imported) }
        val c = g.configs.list().first { it.name == "wg" }
        connect(c)
        runBlocking { g.configs.deleteSubscription(sub, withConfigs = true) }
        http(ABROAD, "/bytes?n=500000")
        Thread.sleep(8000)
        val s = status
        assertTrue(s.activeConfig?.id != other.id, "the VPN jumped to another config")
        assertTrue(s is VpnStatus.Connected || s is VpnStatus.Idle, "unexpected $s")
    }

    @Test
    fun shortSessionsAreCounted() {
        val c = add(config("wg"))
        connect(c)
        http(ABROAD, "/bytes?n=2000000", timeoutMs = 20_000)
        disconnect()
        eventually("the last seconds are counted too", 5, { g.monthTotals()[c.id]?.rx ?: 0 }) { it >= 2_000_000 }
    }

    private companion object {
        const val SHELL = "com.android.shell"
    }
}
