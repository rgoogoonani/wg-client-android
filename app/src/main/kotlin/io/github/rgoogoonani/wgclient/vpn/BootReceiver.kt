package io.github.rgoogoonani.wgclient.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import io.github.rgoogoonani.wgclient.graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** "Connect at startup", and going on where an app update interrupted a connection. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val g = context.graph
                val s = g.settings.current()
                val last = s.lastConnectedConfigId
                val wanted = if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) last != null else s.connectOnBoot
                // Nobody is watching, and right after the start there may be no network yet.
                if (wanted && VpnService.prepare(context) == null) g.vpn.connect(context, last, unattended = true)
            } finally {
                pending.finish()
            }
        }
    }
}
