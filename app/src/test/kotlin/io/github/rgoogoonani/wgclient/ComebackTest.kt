package io.github.rgoogoonani.wgclient

import android.app.Service
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.github.rgoogoonani.wgclient.vpn.ComebackService
import io.github.rgoogoonani.wgclient.vpn.TunnelService
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowVpnService
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the system does after the app's process died: it starts the sticky service without an intent. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ComebackTest {
    private val app get() = ApplicationProvider.getApplicationContext<App>()

    private fun eventually(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!ok()) {
            assertTrue(System.currentTimeMillis() < end, what)
            Thread.sleep(20)
        }
    }

    @Test
    fun startsTheVpnAgainOnlyWhenItWasConnected() {
        val service = Robolectric.buildService(ComebackService::class.java).create().get()

        runBlocking { app.graph.settings.update { it.copy(lastConnectedConfigId = null) } }
        assertEquals(Service.START_STICKY, service.onStartCommand(null, 0, 1))
        eventually("stops when there is nothing to bring back") { shadowOf(service).isStoppedBySelf }
        assertNull(shadowOf(app).nextStartedService)

        runBlocking { app.graph.settings.update { it.copy(lastConnectedConfigId = 7) } }
        ShadowVpnService.setPrepareResult(null) // the permission is granted
        service.onStartCommand(null, 0, 2)
        var started: Intent? = null
        eventually("starts the VPN") { shadowOf(app).nextStartedService?.also { started = it } != null }
        assertEquals(TunnelService::class.java.name, started?.component?.className)
        assertNull(started?.action)
    }
}
