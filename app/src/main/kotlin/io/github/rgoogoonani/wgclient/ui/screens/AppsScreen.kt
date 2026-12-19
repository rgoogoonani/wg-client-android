package io.github.rgoogoonani.wgclient.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.core.apps.AppPreset
import io.github.rgoogoonani.wgclient.data.AppCatalog
import io.github.rgoogoonani.wgclient.data.SplitMode
import io.github.rgoogoonani.wgclient.ui.MainViewModel
import io.github.rgoogoonani.wgclient.ui.components.GlassIconButton
import io.github.rgoogoonani.wgclient.ui.components.ScreenTitle
import io.github.rgoogoonani.wgclient.ui.components.SectionTitle
import io.github.rgoogoonani.wgclient.ui.components.SwitchRow
import io.github.rgoogoonani.wgclient.ui.glass.GlassSegmented
import io.github.rgoogoonani.wgclient.ui.glass.GlassSurface
import io.github.rgoogoonani.wgclient.ui.theme.Brand
import io.github.rgoogoonani.wgclient.ui.theme.LocalGlass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Per-app split tunneling for everyday mode: mode, one-tap groups, and the app list. */
@Composable
fun AppsScreen(vm: MainViewModel, onBack: () -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val s = settings ?: return
    val glass = LocalGlass.current
    var query by remember { mutableStateOf("") }
    var showSystem by remember { mutableStateOf(false) }
    val apps by produceState<List<AppCatalog.App>?>(null) { value = vm.g.apps.apps() }

    val list = apps.orEmpty()
        .filter { showSystem || !it.isSystem || it.packageName in s.splitApps }
        .filter { query.isBlank() || it.label.contains(query.trim(), ignoreCase = true) || it.packageName.contains(query.trim(), ignoreCase = true) }
        .sortedByDescending { it.packageName in s.splitApps }

    fun toggle(pkg: String) = vm.updateSettings { st ->
        val next = if (pkg in st.splitApps) st.splitApps - pkg else st.splitApps + pkg
        // Picking an app while "all apps" is on means "only these".
        st.copy(splitApps = next, splitMode = if (st.splitMode == SplitMode.ALL && next.isNotEmpty()) SplitMode.ONLY_SELECTED else st.splitMode)
    }

    fun togglePreset(id: String) = vm.updateSettings { st ->
        val next = if (id in st.splitPresets) st.splitPresets - id else st.splitPresets + id
        st.copy(splitPresets = next, splitMode = if (st.splitMode == SplitMode.ALL && next.isNotEmpty()) SplitMode.ONLY_SELECTED else st.splitMode)
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            ScreenTitle(stringResource(R.string.apps_title)) {
                GlassIconButton(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back), onBack)
            }
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassSegmented(
                    listOf(stringResource(R.string.split_all), stringResource(R.string.split_only), stringResource(R.string.split_except)),
                    s.splitMode.ordinal,
                    { i -> vm.updateSettings { it.copy(splitMode = SplitMode.entries[i]) } },
                )
                Text(stringResource(R.string.apps_gaming_note), color = glass.textDim, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (s.splitMode != SplitMode.ALL) {
            item { SectionTitle(stringResource(R.string.presets)) }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppPreset.entries.forEach { p ->
                        val on = p.id in s.splitPresets
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .background(if (on) Brand.Violet.copy(alpha = 0.40f) else glass.surfaceTint)
                                .border(0.7.dp, if (on) Brand.Violet else glass.stroke, RoundedCornerShape(18.dp))
                                .clickable(role = Role.Checkbox) { togglePreset(p.id) }
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Text(presetName(p.id)?.let { stringResource(it) } ?: p.id, color = glass.text, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium)
                        }
                    }
                }
            }
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    OutlinedTextField(
                        query, { query = it },
                        leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        placeholder = { Text(stringResource(R.string.search_apps)) },
                        singleLine = true,
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SwitchRow(stringResource(R.string.show_system), null, showSystem, { showSystem = it })
                    Text(stringResource(R.string.selected_n, s.splitApps.size), color = glass.textDim, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (apps == null) {
                item { Text(stringResource(R.string.measuring), color = glass.textDim, modifier = Modifier.padding(24.dp)) }
            }
            items(list, key = { it.packageName }) { app ->
                AppRow(vm, app, checked = app.packageName in s.splitApps) { toggle(app.packageName) }
            }
        }
        item { Spacer(Modifier.navigationBarsPadding().height(16.dp)) }
    }
}

@Composable
private fun AppRow(vm: MainViewModel, app: AppCatalog.App, checked: Boolean, onToggle: () -> Unit) {
    val glass = LocalGlass.current
    val icon by produceState<ImageBitmap?>(null, app.packageName) {
        value = withContext(Dispatchers.IO) { runCatching { vm.g.apps.icon(app.packageName)?.toBitmap(96, 96)?.asImageBitmap() }.getOrNull() }
    }
    GlassSurface(
        Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth(),
        tint = if (checked) Brand.Violet.copy(alpha = 0.18f) else null,
        onClick = onToggle,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                icon?.let { Image(it, null, Modifier.size(40.dp)) }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(app.label, color = glass.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(app.packageName, color = glass.textDim, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Checkbox(
                checked = checked, onCheckedChange = { onToggle() },
                colors = CheckboxDefaults.colors(checkedColor = Brand.Violet, uncheckedColor = glass.textDim),
            )
        }
    }
}
