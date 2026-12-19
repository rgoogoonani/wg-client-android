package io.github.rgoogoonani.wgclient.tile

import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.rgoogoonani.wgclient.util.AppLanguage
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.graph
import io.github.rgoogoonani.wgclient.ui.MainActivity
import io.github.rgoogoonani.wgclient.vpn.VpnStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Quick Settings tile: one tap to connect the best config or disconnect. */
class VpnTileService : TileService() {
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    private var job: Job? = null

    override fun onStartListening() {
        job = CoroutineScope(Dispatchers.Main).launch { graph.vpn.status.collect { render(it) } }
    }

    override fun onStopListening() {
        job?.cancel()
    }

    override fun onClick() {
        val vpn = graph.vpn
        if (vpn.status.value.isActive) {
            vpn.disconnect(this)
            return
        }
        if (vpn.permissionIntent(this) != null) {
            // First use: the permission dialog needs an activity.
            val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(
                    android.app.PendingIntent.getActivity(this, 0, i, android.app.PendingIntent.FLAG_IMMUTABLE)
                )
            } else {
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(i)
            }
            return
        }
        vpn.connect(this)
    }

    private fun render(s: VpnStatus) {
        val t = qsTile ?: return
        t.state = when (s) {
            is VpnStatus.Connected -> Tile.STATE_ACTIVE
            is VpnStatus.Connecting, is VpnStatus.Reconnecting -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        t.label = getString(R.string.app_name)
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            t.subtitle = when (s) {
                is VpnStatus.Connected -> s.config.name
                is VpnStatus.Connecting, is VpnStatus.Reconnecting -> getString(R.string.status_connecting)
                else -> getString(R.string.status_off)
            }
        }
        t.updateTile()
    }
}
