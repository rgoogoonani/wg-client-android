package io.github.rgoogoonani.wgclient.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import io.github.rgoogoonani.wgclient.graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** "Connect when the phone starts": reconnects the last config after boot or an app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val g = context.graph
                val s = g.settings.current()
                val id = s.lastConnectedConfigId
                if (s.connectOnBoot && id != null && VpnService.prepare(context) == null) g.vpn.connect(context, id)
            } finally {
                pending.finish()
            }
        }
    }
}
