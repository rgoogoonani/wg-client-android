package io.github.rgoogoonani.wgclient.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.core.quality.Hop
import io.github.rgoogoonani.wgclient.data.AppSettings
import io.github.rgoogoonani.wgclient.data.UsageMode
import io.github.rgoogoonani.wgclient.data.VpnConfig
import io.github.rgoogoonani.wgclient.ui.LocalActions
import io.github.rgoogoonani.wgclient.ui.MainViewModel
import io.github.rgoogoonani.wgclient.ui.Nav
import io.github.rgoogoonani.wgclient.ui.Tab
import io.github.rgoogoonani.wgclient.ui.color
import io.github.rgoogoonani.wgclient.ui.dot
import io.github.rgoogoonani.wgclient.ui.components.BottomBarSpace
import io.github.rgoogoonani.wgclient.ui.components.rememberFullSheetState
import io.github.rgoogoonani.wgclient.ui.components.GlassCard
import io.github.rgoogoonani.wgclient.ui.components.Metric
import io.github.rgoogoonani.wgclient.ui.components.ScreenTitle
import io.github.rgoogoonani.wgclient.ui.components.SwitchRow
import io.github.rgoogoonani.wgclient.ui.durationText
import io.github.rgoogoonani.wgclient.ui.glass.GlassButton
import io.github.rgoogoonani.wgclient.ui.glass.GlassSegmented
import io.github.rgoogoonani.wgclient.ui.glass.GlassSurface
import io.github.rgoogoonani.wgclient.ui.glass.GlassTile
import io.github.rgoogoonani.wgclient.ui.glass.Pill
import io.github.rgoogoonani.wgclient.ui.label
import io.github.rgoogoonani.wgclient.ui.message
import io.github.rgoogoonani.wgclient.ui.msText
import io.github.rgoogoonani.wgclient.ui.bytesText
import io.github.rgoogoonani.wgclient.ui.speedText
import io.github.rgoogoonani.wgclient.ui.theme.Brand
import io.github.rgoogoonani.wgclient.ui.theme.LocalGlass
import io.github.rgoogoonani.wgclient.ui.uiLang
import io.github.rgoogoonani.wgclient.ui.uiLocale
import io.github.rgoogoonani.wgclient.vpn.VpnStatus
import kotlinx.coroutines.delay
import io.github.rgoogoonani.wgclient.ui.Sub
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.rounded.Public
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image

@Composable
fun HomeScreen(vm: MainViewModel, nav: Nav) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val configs by vm.configs.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val s = settings ?: return
    val actions = LocalActions.current
    var picker by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenTitle(stringResource(R.string.app_name))
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            UpdateCard(vm)
            GlassSegmented(
                options = listOf(stringResource(R.string.mode_everyday), stringResource(R.string.mode_gaming)),
                selected = if (s.mode == UsageMode.GAMING) 1 else 0,
                onSelect = { i -> vm.setMode(if (i == 1) UsageMode.GAMING else UsageMode.EVERYDAY) },
            )
            Text(
                stringResource(if (s.mode == UsageMode.GAMING) R.string.mode_gaming_hint else R.string.mode_everyday_hint),
                color = LocalGlass.current.textDim,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )

            if (configs.isEmpty()) {
                WelcomeCard(onAdd = nav.showImport)
            } else {
                ConnectOrb(status) {
                    if (status.isActive) vm.disconnect() else actions.connect(null)
                }
                StatusLine(status)
                if (status is VpnStatus.Connected) LiveCard(vm, s, nav)
                ConfigCard(s, configs, status, onClick = { picker = true })
                if (s.mode == UsageMode.GAMING) GameCard(vm, s, nav)
            }
            Spacer(Modifier.height(BottomBarSpace))
        }
    }

    if (picker) ConfigPicker(vm, s, configs, status, onDismiss = { picker = false })
}

@Composable
private fun WelcomeCard(onAdd: () -> Unit) {
    val glass = LocalGlass.current
    GlassCard(padding = androidx.compose.foundation.layout.PaddingValues(24.dp)) {
        Icon(Icons.Rounded.AutoAwesome, null, tint = Brand.Teal, modifier = Modifier.size(40.dp).align(Alignment.CenterHorizontally))
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.welcome_title), style = MaterialTheme.typography.headlineSmall, color = glass.text,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.welcome_text), color = glass.textDim, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(20.dp))
        GlassButton(stringResource(R.string.add_config), onAdd, Modifier.fillMaxWidth(), accent = Brand.Green)
    }
}

private fun statusColor(s: VpnStatus): Color = when (s) {
    is VpnStatus.Connected -> Brand.Connected
    is VpnStatus.Connecting, is VpnStatus.Reconnecting -> Brand.Connecting
    is VpnStatus.Failed -> Brand.Error
    VpnStatus.Idle -> Brand.Idle
}

/** The big round connect button with a glowing, breathing ring. */
@Composable
private fun ConnectOrb(status: VpnStatus, onClick: () -> Unit) {
    val glass = LocalGlass.current
    val color by animateColorAsState(statusColor(status), tween(600), label = "orb")
    val busy = status is VpnStatus.Connecting || status is VpnStatus.Reconnecting
    val t = rememberInfiniteTransition(label = "orb")
    val pulse by t.animateFloat(0f, 1f, infiniteRepeatable(tween(if (busy) 1100 else 3200, easing = LinearEasing), RepeatMode.Reverse), label = "pulse")
    val spin by t.animateFloat(0f, 360f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "spin")
    Box(Modifier.fillMaxWidth().height(250.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(250.dp)) {
            val r = size.minDimension / 2
            drawCircle(
                Brush.radialGradient(listOf(color.copy(alpha = 0.40f + 0.20f * pulse), Color.Transparent), center, r),
                radius = r,
            )
            val ring = Stroke(width = 3.dp.toPx())
            if (busy) {
                drawArc(color, spin, 100f, false, Offset(center.x - r * 0.78f, center.y - r * 0.78f), androidx.compose.ui.geometry.Size(r * 1.56f, r * 1.56f), style = ring)
            } else {
                drawCircle(color.copy(alpha = 0.55f + 0.35f * pulse), radius = r * 0.78f, style = ring)
            }
        }
        GlassSurface(Modifier.size(170.dp), shape = CircleShape, tint = color.copy(alpha = 0.18f), refraction = 28.dp, onClick = onClick) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.PowerSettingsNew, null, tint = glass.text, modifier = Modifier.size(56.dp))
                Text(
                    stringResource(if (status.isActive) R.string.disconnect else R.string.connect),
                    color = glass.text, fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun StatusLine(status: VpnStatus) {
    val glass = LocalGlass.current
    val locale = uiLocale()
    val title = when (status) {
        is VpnStatus.Connected -> status.gameName?.let { stringResource(R.string.status_connected_game, it) } ?: stringResource(R.string.status_connected)
        is VpnStatus.Connecting -> stringResource(R.string.status_connecting)
        is VpnStatus.Reconnecting -> stringResource(R.string.status_reconnecting)
        is VpnStatus.Failed -> stringResource(R.string.status_failed)
        VpnStatus.Idle -> stringResource(R.string.status_off)
    }
    val since = (status as? VpnStatus.Connected)?.since
    val elapsed by produceState(0L, since) {
        while (since != null) {
            value = System.currentTimeMillis() - since
            delay(1000)
        }
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = statusColor(status))
        val sub = when (status) {
            is VpnStatus.Connected -> stringResource(R.string.connected_for, durationText(elapsed, locale)) + dot() + status.config.name
            is VpnStatus.Connecting -> if (status.attempt > 1) stringResource(R.string.attempt_n, status.config.name, status.attempt) else status.config.name
            is VpnStatus.Reconnecting -> status.config.name
            is VpnStatus.Failed -> stringResource(status.error.message())
            VpnStatus.Idle -> stringResource(R.string.tap_to_connect)
        }
        Text(sub, color = glass.textDim, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp))
    }
}

@Composable
private fun LiveCard(vm: MainViewModel, s: AppSettings, nav: Nav) {
    val live by vm.live.collectAsStateWithLifecycle()
    val line by vm.line.collectAsStateWithLifecycle()
    GlassCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Metric("↓ " + stringResource(R.string.download), speedText(live.rxBps), modifier = Modifier.weight(1f))
            Metric("↑ " + stringResource(R.string.upload), speedText(live.txBps), modifier = Modifier.weight(1f))
            Metric(stringResource(R.string.this_session), bytesText(live.sessionRx + live.sessionTx), modifier = Modifier.weight(1f))
        }
        val hop = if (s.mode == UsageMode.GAMING) line.hops[Hop.GAME] ?: line.hops[Hop.VPN_SERVER] else line.hops[Hop.VPN_SERVER]
        val st = hop?.stats
        if (hop != null && st != null && st.received > 0) {
            Spacer(Modifier.height(12.dp))
            val q = st.hop(hop.remote)
            GlassSurface(
                Modifier.fillMaxWidth(),
                tint = q.band.color().copy(alpha = 0.16f),
                onClick = { nav.setQualityPage(0); nav.goTab(Tab.QUALITY) },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    io.github.rgoogoonani.wgclient.ui.components.Dot(q.band.color())
                    Spacer(Modifier.width(10.dp))
                    Text(
                        stringResource(R.string.line_quality) + dot() + stringResource(R.string.ping) + " " + msText(st.medianMs) +
                            dot() + stringResource(R.string.jitter) + " " + msText(st.jitterMs),
                        color = LocalGlass.current.text,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = LocalGlass.current.textDim)
                }
            }
        }
    }
}

@Composable
private fun ConfigCard(s: AppSettings, configs: List<VpnConfig>, status: VpnStatus, onClick: () -> Unit) {
    val glass = LocalGlass.current
    val active = status.activeConfig
    val selected = configs.firstOrNull { it.id == s.selectedConfigId }
    GlassCard(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.choose_config), color = glass.textDim, style = MaterialTheme.typography.labelMedium)
                if (s.smartConnect) {
                    Text(stringResource(R.string.smart_connect), color = glass.text, style = MaterialTheme.typography.titleMedium)
                    Text(
                        active?.name ?: stringResource(R.string.smart_connect_best),
                        color = glass.textDim, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Text(
                        (active ?: selected ?: configs.first()).name, color = glass.text,
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val shown = if (s.smartConnect) active else active ?: selected
            shown?.lastTest?.let { t ->
                Pill(if (t.ok) msText(t.medianMs) else stringResource(R.string.no_answer), t.grade.color())
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = glass.textDim)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConfigPicker(vm: MainViewModel, s: AppSettings, configs: List<VpnConfig>, status: VpnStatus, onDismiss: () -> Unit) {
    val actions = LocalActions.current
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberFullSheetState()) {
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                PickerRow(
                    title = stringResource(R.string.smart_connect),
                    subtitle = stringResource(R.string.smart_connect_hint),
                    selected = s.smartConnect,
                    icon = { Icon(Icons.Rounded.AutoAwesome, null, tint = Brand.Teal) },
                ) {
                    vm.updateSettings { it.copy(smartConnect = true) }
                    onDismiss()
                }
            }
            items(configs, key = { it.id }) { c ->
                PickerRow(
                    title = c.name,
                    subtitle = c.protocol.label(),
                    selected = !s.smartConnect && c.id == s.selectedConfigId,
                    icon = { if (c.favorite) Icon(Icons.Rounded.Star, null, tint = Brand.Connecting) },
                    trailing = { c.lastTest?.let { t -> Pill(if (t.ok) msText(t.medianMs) else stringResource(R.string.no_answer), t.grade.color()) } },
                ) {
                    vm.updateSettings { it.copy(smartConnect = false, selectedConfigId = c.id) }
                    if (status.isActive && status.activeConfig?.id != c.id) actions.connect(c.id)
                    onDismiss()
                }
            }
            item { Spacer(Modifier.height(32.dp)) }
        }
    }
}

@Composable
fun PickerRow(
    title: String,
    subtitle: String?,
    selected: Boolean,
    icon: @Composable () -> Unit = {},
    trailing: @Composable () -> Unit = {},
    onClick: () -> Unit,
) {
    val glass = LocalGlass.current
    GlassTile(
        Modifier.fillMaxWidth(),
        tint = if (selected) Brand.Green.copy(alpha = 0.30f) else null,
        onClick = onClick,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { icon() }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = glass.text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle != null) Text(subtitle, color = glass.textDim, style = MaterialTheme.typography.bodySmall)
            }
            trailing()
        }
    }
}

fun io.github.rgoogoonani.wgclient.core.config.Protocol.label(): String = when (this) {
    io.github.rgoogoonani.wgclient.core.config.Protocol.AMNEZIAWG -> "AmneziaWG"
    io.github.rgoogoonani.wgclient.core.config.Protocol.WIREGUARD -> "WireGuard"
    io.github.rgoogoonani.wgclient.core.config.Protocol.OPENVPN -> "OpenVPN"
}

/** Gaming mode: which game, which region, Discord, and a shortcut to the game test. */
@Composable
private fun GameCard(vm: MainViewModel, s: AppSettings, nav: Nav) {
    val glass = LocalGlass.current
    val games by vm.games.collectAsStateWithLifecycle()
    val lang = uiLang()
    val game = s.gameId?.let { games.game(it) }
    // The same default as on the game test page.
    val region = game?.regions?.let { list -> list.firstOrNull { it.id == s.gameRegionId } ?: list.firstOrNull() }
    val picked = s.gameApps.toList()
    val firstLabel by produceState<String?>(null, picked.firstOrNull()) {
        value = picked.firstOrNull()?.let { p -> vm.io { vm.g.apps.label(p) } }
    }
    GlassCard {
        // Which apps go through the VPN: tap to pick from installed apps.
        GameCardRow(
            icon = { GameAppIcons(vm, picked) },
            label = stringResource(R.string.game_apps),
            value = when {
                picked.isEmpty() -> stringResource(R.string.game_apps_all)
                picked.size == 1 -> firstLabel ?: picked[0]
                else -> stringResource(R.string.game_apps_more, firstLabel ?: picked[0], picked.size - 1)
            },
            onClick = { nav.open(Sub.GAMES) },
        )
        // Where the ping test measures.
        GameCardRow(
            icon = { Icon(Icons.Rounded.Public, null, tint = Brand.Teal) },
            label = stringResource(R.string.game_server_test),
            value = game?.name?.pick(lang)?.let { n -> region?.name?.pick(lang)?.let { "$n · $it" } ?: n } ?: "—",
            onClick = { nav.setQualityPage(1); nav.goTab(Tab.QUALITY) },
        )
        Spacer(Modifier.height(10.dp))
        GlassButton(
            stringResource(R.string.find_best),
            onClick = {
                // Open the game test and start it, so the button does what it says.
                nav.setQualityPage(1)
                nav.goTab(Tab.QUALITY)
                if (game != null && region != null) {
                    if (vm.configs.value.isEmpty()) vm.say(R.string.add_configs_first) else vm.testGame(game, region)
                }
            },
            modifier = Modifier.fillMaxWidth(),
            accent = Brand.Lime,
        )
        Spacer(Modifier.height(4.dp))
        SwitchRow(stringResource(R.string.with_discord), null, s.gamingDiscord, { v -> vm.updateSettings { it.copy(gamingDiscord = v) } })
    }
    LaunchedEffect(game?.id) { game?.let(vm::loadRegions) }
}

@Composable
private fun GameCardRow(icon: @Composable () -> Unit, label: String, value: String, onClick: () -> Unit) {
    val glass = LocalGlass.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(44.dp), contentAlignment = Alignment.CenterStart) { icon() }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = glass.textDim, style = MaterialTheme.typography.labelMedium)
            Text(value, color = glass.text, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = glass.textDim)
    }
}

/** Up to three icons of the picked apps, overlapping; a gamepad when none is picked. */
@Composable
private fun GameAppIcons(vm: MainViewModel, picked: List<String>) {
    val icons by produceState(emptyList<ImageBitmap>(), picked) {
        value = picked.take(3).mapNotNull { vm.g.apps.iconBitmap(it, 96)?.asImageBitmap() }
    }
    if (icons.isEmpty()) {
        Icon(Icons.Rounded.SportsEsports, null, tint = Brand.Lime)
        return
    }
    Box {
        icons.forEachIndexed { i, icon ->
            Image(icon, null, Modifier.padding(start = (i * 10).dp).size(28.dp).clip(CircleShape))
        }
    }
}
