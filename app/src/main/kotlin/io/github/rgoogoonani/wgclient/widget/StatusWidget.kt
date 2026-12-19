package io.github.rgoogoonani.wgclient.widget

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.graph
import io.github.rgoogoonani.wgclient.util.AppLanguage
import io.github.rgoogoonani.wgclient.vpn.VpnStatus
import androidx.glance.layout.width
import androidx.glance.layout.size
import androidx.glance.layout.Spacer
import androidx.glance.layout.Row
import androidx.glance.layout.ContentScale
import androidx.glance.ImageProvider
import androidx.glance.Image

/** Home screen widget: status and one-tap connect. */
class StatusWidget : GlanceAppWidget() {
    override suspend fun provideGlance(appContext: Context, id: GlanceId) {
        val context = AppLanguage.wrap(appContext)
        val s = context.graph.vpn.status.value
        val (title, color) = when (s) {
            is VpnStatus.Connected -> context.getString(R.string.status_connected) to Color(0xFF34D399)
            is VpnStatus.Connecting, is VpnStatus.Reconnecting -> context.getString(R.string.status_connecting) to Color(0xFFFBBF24)
            else -> context.getString(R.string.status_off) to Color(0xFF94A3B8)
        }
        val sub = s.activeConfig?.name ?: context.getString(R.string.widget_tap)
        provideContent {
            Row(
                modifier = GlanceModifier.fillMaxSize().background(Color(0xE6000000)).cornerRadius(24.dp).padding(12.dp)
                    .clickable(actionRunCallback<ToggleAction>()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    ImageProvider(R.drawable.logo), contentDescription = null,
                    modifier = GlanceModifier.size(44.dp), contentScale = ContentScale.Fit,
                )
                Spacer(GlanceModifier.width(8.dp))
                Column(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = TextStyle(color = ColorProvider(color), fontSize = 16.sp, fontWeight = FontWeight.Bold))
                    Text(sub, style = TextStyle(color = ColorProvider(Color(0xCCFFFFFF)), fontSize = 12.sp), maxLines = 1)
                }
            }
        }
    }

    companion object {
        suspend fun refresh(context: Context) = runCatching { StatusWidget().updateAll(context) }
    }
}

class ToggleAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val vpn = context.graph.vpn
        if (vpn.permissionIntent(context) != null) {
            context.startActivity(
                android.content.Intent(context, io.github.rgoogoonani.wgclient.ui.MainActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } else vpn.toggle(context)
    }
}

class StatusWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = StatusWidget()
}
