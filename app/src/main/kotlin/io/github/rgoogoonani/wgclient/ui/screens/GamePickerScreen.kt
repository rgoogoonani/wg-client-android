package io.github.rgoogoonani.wgclient.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.data.AppCatalog
import io.github.rgoogoonani.wgclient.ui.MainViewModel
import io.github.rgoogoonani.wgclient.ui.components.GlassIconButton
import io.github.rgoogoonani.wgclient.ui.components.ScreenTitle
import io.github.rgoogoonani.wgclient.ui.components.SectionTitle
import io.github.rgoogoonani.wgclient.ui.theme.LocalGlass
import io.github.rgoogoonani.wgclient.ui.uiLang
import io.github.rgoogoonani.wgclient.vpn.GamingApps

/**
 * Gaming mode's app picker: installed games first (Play's game category or a
 * game the server list knows), then every other app, for games Android does
 * not label as games.
 */
@Composable
fun GamePickerScreen(vm: MainViewModel, onBack: () -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val catalog by vm.games.collectAsStateWithLifecycle()
    val s = settings ?: return
    val glass = LocalGlass.current
    val lang = uiLang()
    var query by rememberSaveable { mutableStateOf("") }
    val apps by produceState<List<AppCatalog.App>?>(null) { value = vm.g.apps.apps() }

    // Split once per app list / catalog / query, not on every recomposition.
    val (games, others) = remember(apps, catalog, query) {
        val q = query.trim()
        val shown = apps.orEmpty().filter { q.isEmpty() || it.label.contains(q, ignoreCase = true) || it.packageName.contains(q, ignoreCase = true) }
        val isGame = { a: AppCatalog.App -> a.facts.isGameCategory || GamingApps.catalogGame(catalog, a.packageName) != null }
        shown.filter(isGame) to shown.filter { !isGame(it) && !it.isSystem }
    }
    // Apps picked before opening come first; the order then stays put while tapping.
    val pickedAtOpen = remember { s.gameApps }
    val gamesSorted = remember(games) { games.sortedByDescending { it.packageName in pickedAtOpen } }
    val othersSorted = remember(others) { others.sortedByDescending { it.packageName in pickedAtOpen } }

    @Composable
    fun PickRow(app: AppCatalog.App) {
        val known = GamingApps.catalogGame(catalog, app.packageName)
        AppRow(
            vm, app, checked = app.packageName in s.gameApps,
            subtitle = known?.let { stringResource(R.string.has_ping_test, it.name.pick(lang)) },
        ) { vm.toggleGameApp(app.packageName) }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            ScreenTitle(stringResource(R.string.pick_games)) {
                if (s.gameApps.isNotEmpty()) {
                    GlassIconButton(Icons.Rounded.ClearAll, stringResource(R.string.clear_selection), vm::clearGameApps)
                }
                GlassIconButton(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back), onBack)
            }
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(stringResource(R.string.pick_games_hint), color = glass.textDim, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    query, { query = it },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    placeholder = { Text(stringResource(R.string.search_apps)) },
                    singleLine = true,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (apps == null) {
            item { Text(stringResource(R.string.loading_apps), color = glass.textDim, modifier = Modifier.padding(24.dp)) }
        } else {
            item { SectionTitle(stringResource(R.string.installed_games)) }
            if (gamesSorted.isEmpty()) {
                item { Text(stringResource(R.string.no_games_installed), color = glass.textDim, modifier = Modifier.padding(horizontal = 24.dp)) }
            }
            items(gamesSorted, key = { "g:" + it.packageName }) { PickRow(it) }
            if (othersSorted.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.other_apps)) }
                items(othersSorted, key = { "o:" + it.packageName }) { PickRow(it) }
            }
        }
        item { Spacer(Modifier.navigationBarsPadding().height(16.dp)) }
    }
}
