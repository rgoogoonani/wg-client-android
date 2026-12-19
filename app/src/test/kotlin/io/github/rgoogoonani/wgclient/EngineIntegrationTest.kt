package io.github.rgoogoonani.wgclient

import androidx.test.core.app.ApplicationProvider
import io.github.rgoogoonani.wgclient.core.config.Protocol
import io.github.rgoogoonani.wgclient.core.engine.MeasureTarget
import io.github.rgoogoonani.wgclient.core.quality.Grade
import io.github.rgoogoonani.wgclient.engine.awg.AwgNative
import io.github.rgoogoonani.wgclient.quality.Tester
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The app's Kotlin side against the real AmneziaWG engine (built for this
 * machine by native/build-host.sh) and a real server: import -> parse ->
 * UAPI -> JNI -> Go tunnel -> ICMP/TCP/UDP through it -> grade.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EngineIntegrationTest {
    private val g get() = ApplicationProvider.getApplicationContext<App>().graph
    private val servers = ArrayList<Process>()
    private val target = MeasureTarget("10.9.0.1", tcpPorts = listOf(80), icmp = true, udpEcho = 7770)

    @Before
    fun setUp() {
        assumeTrue("host engine not built (native/build-host.sh)", System.getProperty("awgTestServer")?.let { File(it).canExecute() } == true)
        g.lineMonitor.sampling = false
        assertTrue(AwgNative.loaded, "libawg loads and registers its JNI methods")
    }

    @After
    fun tearDown() {
        servers.forEach { it.outputStream.close(); it.waitFor(5, TimeUnit.SECONDS); it.destroyForcibly() }
    }

    /** Starts a server and returns the client config it prints. */
    private fun server(preset: String): String {
        val p = ProcessBuilder(System.getProperty("awgTestServer"), "-preset", preset).redirectErrorStream(false).start()
        servers += p
        val lines = ArrayList<String>()
        val reader = p.inputStream.bufferedReader()
        while (true) {
            val line = reader.readLine() ?: error("test server exited")
            if (line == "# ready") break
            lines += line
        }
        return lines.joinToString("\n")
    }

    private fun importOne(text: String) = runBlocking {
        val id = g.importer.importText(text, "test").savedIds.single()
        g.configs.get(id)!!
    }

    @Test
    fun engineReportsItsVersion() {
        assertTrue(AwgNative.version().isNotBlank())
    }

    @Test
    fun awg2ConfigIsTestedThroughTheRealTunnel() = runBlocking<Unit> {
        val c = importOne(server("awg2"))
        assertEquals(Protocol.AMNEZIAWG, c.protocol)
        val r = g.tester.test(c, listOf(target), isConnected = false, withDelay = false)
        assertTrue(r.ok, "probe failed: ${r.error}")
        assertTrue(r.handshakeMs in 0..8000)
        val t = r.targets.single()
        assertTrue(t.reachable, "10.9.0.1 not reachable: ${t.error}")
        assertEquals("udp", t.method, "the UDP beacon wins when it answers")
        assertTrue((t.udp?.received ?: 0) >= 3)
        assertNotNull(t.icmp)
        assertTrue((t.tcp?.received ?: 0) >= 1, "TCP 80 answers")
        val summary = Tester.summarize(r)
        assertTrue(summary.ok)
        assertEquals(Grade.EXCELLENT, summary.grade, "local tunnel: ${summary.medianMs} ms")
    }

    @Test
    fun plainWireGuardAndAwg1Work() = runBlocking<Unit> {
        for (preset in listOf("wg", "awg1")) {
            val c = importOne(server(preset))
            assertEquals(if (preset == "wg") Protocol.WIREGUARD else Protocol.AMNEZIAWG, c.protocol)
            val r = g.tester.test(c, listOf(target), isConnected = false, withDelay = false)
            assertTrue(r.ok && r.targets.single().reachable, "$preset: ${r.error} ${r.targets}")
        }
    }

    @Test
    fun wrongObfuscationFailsCleanly() = runBlocking<Unit> {
        // The server expects AWG 1.0 junk/headers; a plain WireGuard client cannot handshake.
        val text = server("awg1").lines().filterNot { it.matches(Regex("^(Jc|Jmin|Jmax|S1|S2|H[1-4]) = .*")) }.joinToString("\n")
        val c = importOne(text)
        val r = g.tester.test(c, listOf(target), isConnected = false, withDelay = false)
        assertTrue(!r.ok, "handshake must fail")
        assertTrue(!Tester.summarize(r).ok)
    }
}
