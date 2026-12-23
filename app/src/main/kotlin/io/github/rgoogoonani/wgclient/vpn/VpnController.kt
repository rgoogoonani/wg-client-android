package io.github.rgoogoonani.wgclient.vpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import io.github.rgoogoonani.wgclient.core.net.IpAddress
import io.github.rgoogoonani.wgclient.data.AppSettings
import io.github.rgoogoonani.wgclient.data.UsageMode
import io.github.rgoogoonani.wgclient.data.VpnConfig
import io.github.rgoogoonani.wgclient.engine.EngineError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface VpnStatus {
    data object Idle : VpnStatus
    data class Connecting(val config: VpnConfig, val attempt: Int) : VpnStatus
    data class Connected(val config: VpnConfig, val since: Long, val mode: UsageMode, val gameName: String?) : VpnStatus
    data class Reconnecting(val config: VpnConfig, val reason: String) : VpnStatus
    data class Failed(val config: VpnConfig?, val error: EngineError?, val detail: String?) : VpnStatus

    val activeConfig: VpnConfig?
        get() = when (this) {
            is Connecting -> config
            is Connected -> config
            is Reconnecting -> config
            else -> null
        }
    val isActive: Boolean get() = activeConfig != null
}

/** Live numbers for the home screen, notification, tile and widget. */
data class LiveStats(
    val rxBps: Double = 0.0,
    val txBps: Double = 0.0,
    val sessionRx: Long = 0,
    val sessionTx: Long = 0,
    val lastHandshakeMillis: Long = 0,
    val serverAddresses: List<IpAddress> = emptyList(),
)

/** Process-wide entry point to the VPN service. */
class VpnController {
    private val _status = MutableStateFlow<VpnStatus>(VpnStatus.Idle)
    val status: StateFlow<VpnStatus> = _status.asStateFlow()
    private val _live = MutableStateFlow(LiveStats())
    val live: StateFlow<LiveStats> = _live.asStateFlow()

    /** Asked to connect, but the service has not answered yet: a disconnect must reach it all the same. */
    @Volatile private var starting = false

    internal fun set(s: VpnStatus) {
        starting = false
        _status.value = s
    }

    internal fun setLive(l: LiveStats) {
        _live.value = l
    }

    /** Non-null when the user must first grant VPN permission (launch it for result). */
    fun permissionIntent(context: Context): Intent? = VpnService.prepare(context)

    /** [unattended]: nobody is watching (boot, app update), so keep trying until it works. */
    fun connect(context: Context, configId: Long? = null, unattended: Boolean = false) {
        val i = Intent(context, TunnelService::class.java).setAction(TunnelService.ACTION_CONNECT)
        if (configId != null) i.putExtra(TunnelService.EXTRA_CONFIG, configId)
        if (unattended) i.putExtra(TunnelService.EXTRA_UNATTENDED, true)
        starting = true
        ContextCompat.startForegroundService(context, i)
    }

    fun disconnect(context: Context) {
        if (!status.value.isActive && status.value !is VpnStatus.Failed && !starting) return
        context.startService(Intent(context, TunnelService::class.java).setAction(TunnelService.ACTION_DISCONNECT))
    }

    fun toggle(context: Context) = if (status.value.isActive) disconnect(context) else connect(context)
}

/** Which config to use, and which ones to fail over to. */
object ConnectPlanner {
    /** Tested within this window counts for smart connect. */
    private const val FRESH_MS = 6 * 3_600_000L
    private const val UNKNOWN = 1e9

    fun order(configs: List<VpnConfig>, settings: AppSettings, requested: Long?, now: Long = System.currentTimeMillis()): List<VpnConfig> {
        if (configs.isEmpty()) return emptyList()
        val first = requested?.let { id -> configs.firstOrNull { it.id == id } }
            ?: if (settings.smartConnect) null else settings.selectedConfigId?.let { id -> configs.firstOrNull { it.id == id } }
        // Tested ones by score, then the unknown ones; those that just failed come last.
        val ranked = configs.sortedWith(
            compareBy<VpnConfig> { c ->
                val t = c.lastTest
                if (t == null || now - t.at !in 0..FRESH_MS) UNKNOWN else if (t.ok) t.score else Double.MAX_VALUE
            }.thenBy { if (it.id == settings.selectedConfigId) 0 else 1 }
                .thenByDescending { it.favorite }
                .thenBy { it.sort }
        )
        return if (first != null) listOf(first) + (ranked - first) else ranked
    }
}
