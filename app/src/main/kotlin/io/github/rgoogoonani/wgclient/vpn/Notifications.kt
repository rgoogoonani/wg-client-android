package io.github.rgoogoonani.wgclient.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.core.stats.ByteFormat
import io.github.rgoogoonani.wgclient.ui.MainActivity

object Notifications {
    const val CHANNEL_VPN = "vpn"
    const val CHANNEL_ALERTS = "alerts"
    const val ID_VPN = 1
    const val ID_UPDATE = 2
    private const val ID_ALERT_BASE = 1000

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_VPN, context.getString(R.string.channel_vpn), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, context.getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun openApp(context: Context) = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun disconnectAction(context: Context) = PendingIntent.getService(
        context, 1, Intent(context, TunnelService::class.java).setAction(TunnelService.ACTION_DISCONNECT),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun vpn(context: Context, title: String, text: String, connected: Boolean): Notification =
        NotificationCompat.Builder(context, CHANNEL_VPN)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp(context))
            .setColor(if (connected) 0xFF34D399.toInt() else 0xFFFBBF24.toInt())
            .addAction(0, context.getString(R.string.action_disconnect), disconnectAction(context))
            .build()

    fun speedText(context: Context, rxBps: Double, txBps: Double, pingMs: Double?): String {
        val down = ByteFormat.format(rxBps.toLong()) + "/s"
        val up = ByteFormat.format(txBps.toLong()) + "/s"
        val base = context.getString(R.string.notif_speed, down, up)
        return if (pingMs != null && pingMs >= 0) base + " · " + context.getString(R.string.notif_ping, pingMs.toInt()) else base
    }

    fun alert(context: Context, key: Int, title: String, text: String) = post(context, ID_ALERT_BASE + key, title, text, openApp(context))

    /** A newer version of the app; opens its page. */
    fun update(context: Context, version: String) {
        val open = Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_UPDATE).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        post(
            context, ID_UPDATE, context.getString(R.string.update_available, version), context.getString(R.string.update_notification_text),
            PendingIntent.getActivity(context, 2, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
        )
    }

    fun cancelUpdate(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(ID_UPDATE)

    private fun post(context: Context, id: Int, title: String, text: String, open: PendingIntent) {
        val n = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java).notify(id, n) }
    }
}
