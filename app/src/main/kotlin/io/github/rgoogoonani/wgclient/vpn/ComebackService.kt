package io.github.rgoogoonani.wgclient.vpn

import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.IBinder
import androidx.core.content.ContextCompat
import io.github.rgoogoonani.wgclient.graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Runs next to [TunnelService] and starts it again when the app's process died while connected.
 *
 * [TunnelService] is sticky, but the system also binds to it. When it notices the closed tun
 * before the dead process, it fails to unbind, takes the service for finished and never restarts
 * it (seen on Android 16). Nothing binds to this service, so the system always restarts it.
 */
class ComebackService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // No intent: the system restarted the service after the process died.
        if (intent == null) scope.launch { comeBack(startId) }
        return START_STICKY
    }

    private suspend fun comeBack(startId: Int) {
        val wanted = graph.settings.current().lastConnectedConfigId != null
        if (!wanted || VpnService.prepare(this) != null) {
            stopSelf(startId)
            return
        }
        // Without an action, like the system's own restart: only one of the two counts.
        runCatching { ContextCompat.startForegroundService(this, Intent(this, TunnelService::class.java)) }
            .onSuccess { graph.log.add("vpn", "the app was closed while connected, connecting again") }
            .onFailure { graph.log.add("vpn", "cannot start the VPN again: ${it.message}") }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) {
            runCatching { context.startService(Intent(context, ComebackService::class.java)) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ComebackService::class.java))
        }
    }
}
