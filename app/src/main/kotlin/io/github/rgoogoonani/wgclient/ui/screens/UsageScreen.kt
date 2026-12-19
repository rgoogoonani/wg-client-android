package io.github.rgoogoonani.wgclient.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.ui.MainViewModel
import io.github.rgoogoonani.wgclient.ui.bytesText
import io.github.rgoogoonani.wgclient.ui.dot
import io.github.rgoogoonani.wgclient.ui.components.BottomBarSpace
import io.github.rgoogoonani.wgclient.ui.components.GlassCard
import io.github.rgoogoonani.wgclient.ui.components.GlassIconButton
import io.github.rgoogoonani.wgclient.ui.components.Meter
import io.github.rgoogoonani.wgclient.ui.components.Metric
import io.github.rgoogoonani.wgclient.ui.components.ScreenTitle
import io.github.rgoogoonani.wgclient.ui.components.SectionTitle
import io.github.rgoogoonani.wgclient.ui.components.UsageBars
import io.github.rgoogoonani.wgclient.ui.glass.GlassSegmented
import io.github.rgoogoonani.wgclient.ui.glass.GlassSurface
import io.github.rgoogoonani.wgclient.ui.glass.GlassTile
import io.github.rgoogoonani.wgclient.ui.number
import io.github.rgoogoonani.wgclient.ui.theme.Brand
import io.github.rgoogoonani.wgclient.ui.theme.LocalGlass
import io.github.rgoogoonani.wgclient.ui.uiLocale
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** One bar of the chart. */
private data class Bar(val label: String, val detail: String, val rx: Long, val tx: Long)

@Composable
fun UsageScreen(vm: MainViewModel) {
    val glass = LocalGlass.current
    val configs by vm.configs.collectAsStateWithLifecycle()
    val month by vm.monthUsage.collectAsStateWithLifecycle()
    var configId by rememberSaveable { mutableStateOf<Long?>(null) }
    var range by rememberSaveable { mutableStateOf(0) }
    var selected by remember(configId, range) { mutableStateOf<Int?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val locale = uiLocale()
    val months = vm.g.months()

    // Recomputed whenever usage is written (every few seconds while connected).
    val bars by produceState(emptyList<Bar>(), configId, range, month, locale) {
        value = vm.io {
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            when (range) {
                0 -> vm.g.usage.last24h(configId).map { p ->
                    val h = Instant.ofEpochMilli(p.start).atZone(zone).hour
                    Bar(number(h.toDouble(), locale), String.format(locale, "%02d:00", h), p.rx, p.tx)
                }
                1 -> vm.g.usage.days(configId, today.minusDays(29), today).map { d ->
                    Bar(months.dayOfMonth(d.day, locale), months.dayAndMonth(d.day, locale), d.rx, d.tx)
                }
                else -> months.lastN(12, today).map { (from, to) ->
                    val days = vm.g.usage.days(configId, from, to)
                    Bar(months.monthName(from, locale), months.monthName(from, locale), days.sumOf { it.rx }, days.sumOf { it.tx })
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenTitle(stringResource(R.string.tab_usage)) {
            GlassIconButton(Icons.Rounded.DeleteSweep, stringResource(R.string.clear_usage), { confirmClear = true })
        }
        // Which config.
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(stringResource(R.string.all_configs), configId == null) { configId = null }
            configs.forEach { c -> FilterChip(c.name, configId == c.id) { configId = c.id } }
        }
        Spacer(Modifier.height(12.dp))
        GlassSegmented(
            listOf(stringResource(R.string.range_24h), stringResource(R.string.range_30d), stringResource(R.string.range_12m)),
            range, { range = it }, Modifier.padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(12.dp))
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            GlassCard {
                val sel = selected?.let { bars.getOrNull(it) }
                val rx = sel?.rx ?: bars.sumOf { it.rx }
                val tx = sel?.tx ?: bars.sumOf { it.tx }
                Text(sel?.detail ?: stringResource(R.string.total), color = glass.textDim, style = MaterialTheme.typography.labelLarge)
                Text(bytesText(rx + tx), color = glass.text, style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth()) {
                    LegendMetric(stringResource(R.string.download), bytesText(rx), Brand.Cyan, Modifier.weight(1f))
                    LegendMetric(stringResource(R.string.upload), bytesText(tx), Brand.Violet, Modifier.weight(1f))
                }
                Spacer(Modifier.height(12.dp))
                if (bars.all { it.rx + it.tx == 0L }) {
                    Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.no_usage), color = glass.textDim)
                    }
                } else {
                    UsageBars(bars.map { it.rx }, bars.map { it.tx }, selected, { selected = it })
                    AxisLabels(bars.map { it.label })
                }
            }
            Text(stringResource(R.string.usage_note), color = glass.textDim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 8.dp))
        }

        // This month, per config, with data limits.
        if (configs.isNotEmpty()) {
            SectionTitle(stringResource(R.string.this_month) + dot() + stringResource(R.string.by_config))
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val total = month.values.sumOf { it.total }.coerceAtLeast(1)
                configs.sortedByDescending { month[it.id]?.total ?: 0 }.forEach { c ->
                    val used = month[c.id]?.total ?: 0
                    GlassTile(
                        Modifier.fillMaxWidth(), onClick = { configId = c.id },
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(14.dp),
                    ) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(c.name, color = glass.text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(bytesText(used), color = glass.text, fontWeight = FontWeight.Bold)
                            }
                            Spacer(Modifier.height(6.dp))
                            val cap = c.capBytes
                            if (cap != null && cap > 0) {
                                val f = used.toFloat() / cap
                                Meter(f, if (f >= 1f) Brand.Error else if (f >= 0.8f) Brand.Connecting else Brand.Connected)
                                Text(
                                    stringResource(R.string.of_cap, bytesText(used), bytesText(cap)) + dot() +
                                        stringResource(R.string.left, bytesText((cap - used).coerceAtLeast(0))),
                                    color = glass.textDim, style = MaterialTheme.typography.labelSmall,
                                )
                            } else {
                                Meter(used.toFloat() / total, Brand.Cyan)
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(BottomBarSpace))
    }

    if (confirmClear) {
        val name = configs.firstOrNull { it.id == configId }?.name ?: stringResource(R.string.all_configs)
        ConfirmDialog(stringResource(R.string.clear_usage_confirm, name), stringResource(R.string.clear), onDismiss = { confirmClear = false }) {
            vm.clearUsage(configId); confirmClear = false
        }
    }
}

@Composable
private fun LegendMetric(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(8.dp))
        Metric(label, value)
    }
}

/** A few evenly spaced labels under the bars (first, quarters, last). */
@Composable
private fun AxisLabels(labels: List<String>) {
    val glass = LocalGlass.current
    if (labels.isEmpty()) return
    val n = labels.size
    val picks = if (n <= 12) (0 until n).toList() else listOf(0, n / 4, n / 2, 3 * n / 4, n - 1)
    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        for (i in 0 until n) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                if (i in picks) Text(labels[i], color = glass.textDim, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun FilterChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val glass = LocalGlass.current
    Box(
        Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) Brand.Violet.copy(alpha = 0.40f) else glass.surfaceTint)
            .border(0.7.dp, if (selected) Brand.Violet else glass.stroke, RoundedCornerShape(18.dp))
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(text, color = glass.text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}
