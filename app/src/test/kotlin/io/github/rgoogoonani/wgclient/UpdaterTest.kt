package io.github.rgoogoonani.wgclient

import androidx.test.core.app.ApplicationProvider
import io.github.rgoogoonani.wgclient.core.update.Releases
import io.github.rgoogoonani.wgclient.core.update.Version
import io.github.rgoogoonani.wgclient.update.UpdateProblem
import io.github.rgoogoonani.wgclient.update.Updater
import io.github.rgoogoonani.wgclient.util.LogStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UpdaterTest {
    /** A server that has no answer to the first [refuse] requests and then has one release. */
    private fun check(refuse: Int): Pair<Updater, Int> {
        val asked = AtomicInteger()
        val body = """[{"tag_name":"android-v1.0.0-beta.9","assets":[{"name":"Green-Ping-Client-1.0.0-beta.9-arm64-v8a.apk"},{"name":"SHA256SUMS.txt"}]}]"""
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    while (true) server.accept().use { s ->
                        val request = s.getInputStream().bufferedReader()
                        while (!request.readLine().isNullOrEmpty()) { }
                        val status = if (asked.incrementAndGet() <= refuse) "502 Bad Gateway" else "200 OK"
                        s.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                    }
                }
            }
            val here = "http://127.0.0.1:${server.localPort}"
            val dir = createTempDirectory("update").toFile()
            val u = Updater(
                ApplicationProvider.getApplicationContext(), CoroutineScope(Dispatchers.IO), LogStore(),
                Releases.Source("$here/api", "$here/releases"), Version.parse("1.0.0-beta.5"), listOf("arm64-v8a"),
                stateFile = dir.resolve("update.json"), dir = dir.resolve("files"),
            )
            runBlocking { u.check() }
            return u to asked.get()
        }
    }

    @Test
    fun aMomentWithoutNetworkIsNotAFailedCheck() {
        val (u, asked) = check(refuse = 2)
        assertEquals(3, asked)
        assertEquals("1.0.0-beta.9", u.status.value.available?.version.toString())
        assertEquals(null, u.status.value.problem)
    }

    @Test
    fun noAnswerAtAllIsReportedAndTriedAgainLater() {
        val (u, asked) = check(refuse = Int.MAX_VALUE)
        assertEquals(UpdateProblem.CHECK, u.status.value.problem)
        assertEquals(4, asked)
        assertTrue(!u.due(), "not right away")
        assertTrue(u.due(System.currentTimeMillis() + Updater.RETRY_MS))
    }
}
