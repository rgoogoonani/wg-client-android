package io.github.rgoogoonani.wgclient.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.core.games.ConfigGameResult
import io.github.rgoogoonani.wgclient.core.quality.Band
import io.github.rgoogoonani.wgclient.core.quality.Hop
import io.github.rgoogoonani.wgclient.core.quality.Scale
import io.github.rgoogoonani.wgclient.data.UsageMode
import io.github.rgoogoonani.wgclient.data.VpnConfig
import io.github.rgoogoonani.wgclient.quality.HopState
import io.github.rgoogoonani.wgclient.ui.LocalActions
import io.github.rgoogoonani.wgclient.ui.MainViewModel
import io.github.rgoogoonani.wgclient.ui.Nav
import io.github.rgoogoonani.wgclient.ui.color
import io.github.rgoogoonani.wgclient.ui.dot
import io.github.rgoogoonani.wgclient.ui.components.BottomBarSpace
import io.github.rgoogoonani.wgclient.ui.components.Dot
import io.github.rgoogoonani.wgclient.ui.components.GlassCard
import io.github.rgoogoonani.wgclient.ui.components.Meter
import io.github.rgoogoonani.wgclient.ui.components.Metric
import io.github.rgoogoonani.wgclient.ui.components.ScreenTitle
import io.github.rgoogoonani.wgclient.ui.components.Sparkline
import io.github.rgoogoonani.wgclient.ui.glass.GlassButton
import io.github.rgoogoonani.wgclient.ui.glass.GlassSegmented
import io.github.rgoogoonani.wgclient.ui.glass.GlassSurface
import io.github.rgoogoonani.wgclient.ui.glass.GlassTile
import io.github.rgoogoonani.wgclient.ui.glass.Pill
import io.github.rgoogoonani.wgclient.ui.label
import io.github.rgoogoonani.wgclient.ui.msText
import io.github.rgoogoonani.wgclient.ui.noteLabel
import io.github.rgoogoonani.wgclient.ui.number
import io.github.rgoogoonani.wgclient.ui.pctText
import io.github.rgoogoonani.wgclient.ui.text
import io.github.rgoogoonani.wgclient.ui.theme.Brand
import io.github.rgoogoonani.wgclient.ui.theme.LocalGlass
import io.github.rgoogoonani.wgclient.ui.title
import io.github.rgoogoonani.wgclient.ui.uiLang
import io.github.rgoogoonani.wgclient.ui.uiLocale
import io.github.rgoogoonani.wgclient.vpn.VpnStatus

@Composable
fun QualityScreen(vm: MainViewModel, nav: Nav) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenTitle(stringResource(R.string.tab_quality))
        GlassSegmented(
            listOf(stringResource(R.string.tab_line), stringResource(R.string.tab_games)),
            nav.qualityPage, nav.setQualityPage,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(14.dp))
        if (nav.qualityPage == 0) LinePage(vm) else GamesPage(vm)
        Spacer(Modifier.height(BottomBarSpace))
    }
}

// ---------------------------------------------------------------- line

@Composable
private fun LinePage(vm: MainViewModel) {
    val line by vm.line.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val glass = LocalGlass.current

    DisposableEffect(Unit) {
        vm.startMonitor()
        onDispose { vm.stopMonitor() }
    }

    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Verdict in plain words.
        val d = line.diagnosis
        GlassCard(tint = d.color().copy(alpha = 0.16f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Dot(d.color(), 14)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(d.title()), color = glass.text, style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(6.dp))
            Text(stringResource(d.text()), color = glass.textDim, style = MaterialTheme.typography.bodyMedium)
        }

        // The path, hop by hop.
        val connected = status is VpnStatus.Connected
        val gaming = settings?.mode == UsageMode.GAMING
        Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
            PathNode(
                icon = if (line.onWifi) Icons.Rounded.Wifi else Icons.Rounded.SignalCellularAlt,
                color = Brand.Cyan,
                title = stringResource(R.string.hop_you),
                subtitle = stringResource(if (line.onWifi) R.string.on_wifi else R.string.on_mobile),
                first = true,
                last = false,
            )
            val order = listOf(Hop.ROUTER, Hop.IRAN, Hop.VPN_SERVER, Hop.VIA_VPN, Hop.GAME)
            val shown = order.filter { h ->
                h in line.hops || (h == Hop.VIA_VPN && !connected) || (h == Hop.GAME && gaming && !connected) || (h == Hop.VPN_SERVER)
            }
            shown.forEachIndexed { i, h ->
                HopNode(h, line.hops[h], connected, last = i == shown.lastIndex)
            }
        }

        Legend()
    }
    // Restart with the right targets when the connection or game changes.
    LaunchedEffect(status::class, status.activeConfig?.id, settings?.gameId, settings?.gameRegionId, settings?.mode) {
        vm.g.lineMonitor.update(vm.monitorTargets())
    }
}

private fun Hop.icon(): ImageVector = when (this) {
    Hop.ROUTER -> Icons.Rounded.Router
    Hop.IRAN -> Icons.Rounded.Flag
    Hop.VPN_SERVER -> Icons.Rounded.Dns
    Hop.VIA_VPN -> Icons.Rounded.Public
    Hop.GAME -> Icons.Rounded.SportsEsports
}

/** One step of the timeline: an icon on a vertical line, and a card beside it. */
@Composable
private fun PathNode(
    icon: ImageVector,
    color: Color,
    title: String,
    subtitle: String?,
    first: Boolean,
    last: Boolean,
    content: @Composable () -> Unit = {},
) {
    val glass = LocalGlass.current
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Box(Modifier.width(44.dp).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
            Canvas(Modifier.fillMaxSize()) {
                val x = size.width / 2
                val stroke = 2.dp.toPx()
                if (!first) drawLine(glass.stroke, Offset(x, 0f), Offset(x, 24.dp.toPx()), stroke)
                if (!last) drawLine(glass.stroke, Offset(x, 24.dp.toPx()), Offset(x, size.height), stroke)
            }
            Box(
                Modifier.padding(top = 6.dp).size(36.dp).clip(CircleShape).background(color.copy(alpha = 0.22f)).border(1.5.dp, color, CircleShape),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, tint = color, modifier = Modifier.size(20.dp)) }
        }
        Column(Modifier.weight(1f).padding(start = 8.dp, bottom = 10.dp)) {
            GlassSurface(Modifier.fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
                Column {
                    Text(title, color = glass.text, style = MaterialTheme.typography.titleMedium)
                    if (subtitle != null) Text(subtitle, color = glass.textDim, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    content()
                }
            }
        }
    }
}

@Composable
private fun HopNode(hop: Hop, state: HopState?, connected: Boolean, last: Boolean) {
    val glass = LocalGlass.current
    val stats = state?.stats
    val q = stats?.takeIf { it.received > 0 }?.hop(state.remote)
    val color = when {
        q != null -> q.band.color()
        state?.unreachable == true || (stats != null && stats.sent >= 5 && stats.received == 0) -> Brand.Error
        else -> Brand.Idle
    }
    val subtitle = when {
        state == null && (hop == Hop.VIA_VPN || hop == Hop.GAME) && !connected -> stringResource(R.string.connect_to_measure)
        state == null -> stringResource(R.string.measuring)
        state.unreachable -> stringResource(R.string.no_answer)
        state.probe == null -> stringResource(R.string.measuring)
        else -> buildString {
            append(state.probe.label)
            if (state.probe.viaTunnel && hop == Hop.VPN_SERVER) append(dot()).append(stringResource(R.string.via_tunnel))
        }
    }
    PathNode(hop.icon(), color, stringResource(hop.label()), subtitle, first = false, last = last) {
        if (q != null) {
            val stats = state.stats
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Metric(stringResource(R.string.ping), msText(stats.medianMs), q.pingBand.color(), Modifier.weight(1f))
                Metric(stringResource(R.string.jitter), msText(stats.jitterMs), q.jitterBand.color(), Modifier.weight(1f))
                Metric(stringResource(R.string.loss), pctText(stats.lossPct), q.lossBand.color(), Modifier.weight(1f))
                Metric(stringResource(R.string.swing), msText(stats.fluctuationMs), fluctuationColor(stats.fluctuationMs, state.remote), Modifier.weight(1f))
            }
            Spacer(Modifier.height(6.dp))
            Sparkline(state.samples, q.pingBand.color())
            if (stats.spikes > 0) {
                Text(stringResource(R.string.spikes_n, stats.spikes), color = glass.textDim, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

/** Swing (max - min) uses the jitter scale doubled for local hops, the remote ping steps otherwise. */
private fun fluctuationColor(ms: Double, remote: Boolean): Color =
    (if (remote) Scale(20.0, 40.0, 80.0, 120.0) else Scale(4.0, 10.0, 20.0, 40.0)).band(ms).color()

@Composable
private fun Legend() {
    val glass = LocalGlass.current
    val locale = uiLocale()
    fun n(v: Int) = number(v.toDouble(), locale)
    GlassCard {
        Text(stringResource(R.string.legend_title), color = glass.text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        val steps = listOf(
            Band.GREEN to "< ${n(10)}",
            Band.LIME to "${n(10)}–${n(20)}",
            Band.YELLOW to "${n(20)}–${n(30)}",
            Band.ORANGE to "${n(30)}–${n(40)}",
            Band.RED to "> ${n(40)}",
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            steps.forEach { (b, label) ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(b.color()))
                    Spacer(Modifier.height(4.dp))
                    Text(label, color = glass.text, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(stringResource(R.string.legend_jitter), color = glass.textDim, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.legend_remote), color = glass.textDim, style = MaterialTheme.typography.bodySmall)
    }
}

// ---------------------------------------------------------------- games

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GamesPage(vm: MainViewModel) {
    val glass = LocalGlass.current
    val actions = LocalActions.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val gamesList by vm.games.collectAsStateWithLifecycle()
    val regions by vm.regions.collectAsStateWithLifecycle()
    val test by vm.gameTest.collectAsStateWithLifecycle()
    val configs by vm.configs.collectAsStateWithLifecycle()
    val lang = uiLang()
    val games = remember(gamesList) { vm.gamesForAndroid() }
    val s = settings ?: return
    val game = games.firstOrNull { it.id == s.gameId } ?: games.firstOrNull() ?: return
    val gameRegions = regions[game.id]
    val region = gameRegions?.firstOrNull { it.id == s.gameRegionId } ?: gameRegions?.firstOrNull()

    LaunchedEffect(game.id) { vm.loadRegions(game) }

    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.game), color = glass.textDim, style = MaterialTheme.typography.labelLarge)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            games.forEach { g ->
                Chip(g.name.pick(lang), selected = g.id == game.id) { vm.chooseGame(g.id, null) }
            }
        }
        Text(stringResource(R.string.region), color = glass.textDim, style = MaterialTheme.typography.labelLarge)
        when {
            gameRegions == null -> Text(stringResource(R.string.loading_regions), color = glass.textDim)
            gameRegions.isEmpty() -> Text(stringResource(R.string.regions_unavailable), color = Brand.Error)
            else -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                gameRegions.forEach { r ->
                    Chip(r.name.pick(lang), selected = r.id == region?.id) { vm.chooseGame(game.id, r.id) }
                }
            }
        }
        region?.targets?.firstOrNull()?.let { t ->
            Text(stringResource(noteLabel(t.note)), color = glass.textDim, style = MaterialTheme.typography.bodySmall)
        }

        val current = test?.takeIf { it.gameId == game.id && it.regionId == region?.id }
        if (region != null) {
            if (current?.running == true) {
                GlassButton(stringResource(R.string.stop), vm::cancelTests, Modifier.fillMaxWidth())
                Text(stringResource(R.string.testing_n, current.done, current.total), color = glass.textDim, style = MaterialTheme.typography.bodySmall)
                Meter(if (current.total == 0) 0f else current.done.toFloat() / current.total, Brand.Pink)
            } else {
                GlassButton(
                    stringResource(R.string.test_game),
                    onClick = { if (configs.isEmpty()) vm.say(R.string.add_configs_first) else vm.testGame(game, region) },
                    modifier = Modifier.fillMaxWidth(),
                    accent = Brand.Pink,
                )
            }
        }

        current?.results?.takeIf { it.isNotEmpty() }?.let { results ->
            Text(stringResource(R.string.ranking_note), color = glass.textDim, style = MaterialTheme.typography.bodySmall)
            results.forEachIndexed { i, r ->
                ResultRow(i, r, best = i == 0 && r.result?.reachable == true) {
                    vm.connectGaming(game, region!!, r.config.id, actions.connect)
                }
            }
        }
    }
}

@Composable
private fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    val glass = LocalGlass.current
    Box(
        Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) Brand.Violet.copy(alpha = 0.40f) else glass.surfaceTint)
            .border(0.7.dp, if (selected) Brand.Violet else glass.stroke, RoundedCornerShape(18.dp))
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(text, color = glass.text, style = MaterialTheme.typography.labelLarge, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
    }
}

@Composable
private fun ResultRow(index: Int, r: ConfigGameResult<VpnConfig>, best: Boolean, onConnect: () -> Unit) {
    val glass = LocalGlass.current
    val locale = uiLocale()
    val res = r.result?.takeIf { it.reachable }
    val ok = res != null
    GlassTile(
        Modifier.fillMaxWidth(),
        tint = if (best) Brand.Connected.copy(alpha = 0.16f) else null,
        onClick = if (ok) onConnect else null,
        contentPadding = PaddingValues(14.dp),
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(number((index + 1).toDouble(), locale), color = glass.textDim, style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(28.dp))
                Column(Modifier.weight(1f)) {
                    Text(r.config.name, color = glass.text, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (best) Text(stringResource(R.string.best_for_game), color = Brand.Connected, style = MaterialTheme.typography.labelMedium)
                }
                if (res != null) Pill(msText(res.medianMs), Scale.REMOTE_PING.band(res.medianMs).color())
                else Pill(stringResource(R.string.no_answer), Brand.Error)
            }
            if (res != null) {
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Metric(stringResource(R.string.jitter), msText(res.jitterMs), Scale.JITTER.band(res.jitterMs).color(), Modifier.weight(1f))
                    Metric(stringResource(R.string.loss), pctText(res.lossPct), Scale.LOSS.band(res.lossPct).color(), Modifier.weight(1f))
                    Metric("", stringResource(res.grade.label()), res.grade.color(), Modifier.weight(1f))
                }
                res.best?.method?.let { m ->
                    Text(stringResource(R.string.method_note, m.uppercase()), color = glass.textDim, style = MaterialTheme.typography.labelSmall)
                }
                if (best) {
                    Spacer(Modifier.height(8.dp))
                    GlassButton(stringResource(R.string.connect_gaming), onConnect, Modifier.fillMaxWidth(), accent = Brand.Connected)
                }
            }
        }
    }
}
