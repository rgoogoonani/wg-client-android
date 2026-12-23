package io.github.rgoogoonani.wgclient.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.ui.glass.AuroraBackground
import io.github.rgoogoonani.wgclient.ui.glass.GlassSurface
import io.github.rgoogoonani.wgclient.ui.glass.LocalBackdrop
import io.github.rgoogoonani.wgclient.ui.screens.AppsScreen
import io.github.rgoogoonani.wgclient.ui.screens.GamePickerScreen
import io.github.rgoogoonani.wgclient.ui.screens.ConfigsScreen
import io.github.rgoogoonani.wgclient.ui.screens.ConfirmDialog
import io.github.rgoogoonani.wgclient.ui.screens.HomeScreen
import io.github.rgoogoonani.wgclient.ui.screens.ImportSheet
import io.github.rgoogoonani.wgclient.ui.screens.LogsScreen
import io.github.rgoogoonani.wgclient.ui.screens.QrScanScreen
import io.github.rgoogoonani.wgclient.ui.screens.QualityScreen
import io.github.rgoogoonani.wgclient.ui.screens.SettingsScreen
import io.github.rgoogoonani.wgclient.ui.screens.UpdateSheet
import io.github.rgoogoonani.wgclient.ui.screens.UsageScreen
import io.github.rgoogoonani.wgclient.ui.theme.Brand
import io.github.rgoogoonani.wgclient.ui.theme.LocalGlass
import io.github.rgoogoonani.wgclient.vpn.VpnStatus
import kotlinx.coroutines.delay

enum class Tab(val label: Int, val icon: ImageVector) {
    HOME(R.string.tab_home, Icons.Rounded.Home),
    CONFIGS(R.string.tab_configs, Icons.Rounded.Storage),
    QUALITY(R.string.tab_quality, Icons.Rounded.Insights),
    USAGE(R.string.tab_usage, Icons.Rounded.BarChart),
    SETTINGS(R.string.tab_settings, Icons.Rounded.Settings),
}

/** Full-screen pages opened on top of the tabs. */
enum class Sub { APPS, GAMES, LOGS, SCAN }

/** Navigation shared by the screens. */
class Nav(
    val tab: Tab,
    val goTab: (Tab) -> Unit,
    val open: (Sub) -> Unit,
    val showImport: () -> Unit,
    /** 0 = line, 1 = game servers. */
    val qualityPage: Int,
    val setQualityPage: (Int) -> Unit,
)

@Composable
fun AppRoot(vm: MainViewModel) {
    val backdrop = rememberLayerBackdrop()
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    var sub by rememberSaveable { mutableStateOf<Sub?>(null) }
    var importOpen by rememberSaveable { mutableStateOf(false) }
    var qualityPage by rememberSaveable { mutableStateOf(0) }
    val status by vm.status.collectAsStateWithLifecycle()
    val energy by animateFloatAsState(if (status is VpnStatus.Connected) 1f else 0f, tween(1200), label = "energy")

    val nav = Nav(
        tab = tab,
        goTab = { tab = it },
        open = { sub = it },
        showImport = { importOpen = true },
        qualityPage = qualityPage,
        setQualityPage = { qualityPage = it },
    )

    Box(Modifier.fillMaxSize()) {
        AuroraBackground(
            backdrop, energy = energy,
            moving = status is VpnStatus.Connecting || status is VpnStatus.Reconnecting,
        )
        CompositionLocalProvider(LocalBackdrop provides backdrop) {
            // Screens stop at the status bar, so scrolled content never runs under the clock.
            AnimatedContent(
                modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars),
                targetState = sub?.name ?: tab.name,
                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
                label = "screen",
            ) { key ->
                when (key) {
                    Sub.APPS.name -> AppsScreen(vm, onBack = { sub = null })
                    Sub.GAMES.name -> GamePickerScreen(vm, onBack = { sub = null })
                    Sub.LOGS.name -> LogsScreen(vm, onBack = { sub = null })
                    Sub.SCAN.name -> QrScanScreen(vm, onDone = { sub = null })
                    Tab.HOME.name -> HomeScreen(vm, nav)
                    Tab.CONFIGS.name -> ConfigsScreen(vm, nav)
                    Tab.QUALITY.name -> QualityScreen(vm, nav)
                    Tab.USAGE.name -> UsageScreen(vm)
                    else -> SettingsScreen(vm, nav)
                }
            }
            if (sub == null) BottomBar(tab, onSelect = { tab = it }, modifier = Modifier.align(Alignment.BottomCenter))
            Toasts(vm, Modifier.align(Alignment.TopCenter))
            if (importOpen) ImportSheet(vm, nav, onDismiss = { importOpen = false })
            val updateOpen by vm.updateOpen.collectAsStateWithLifecycle()
            if (updateOpen) UpdateSheet(vm)
            val link by vm.link.collectAsStateWithLifecycle()
            link?.let {
                val from = if (it.startsWith("vpn:")) "" else "\n\n$it"
                ConfirmDialog(stringResource(R.string.link_confirm) + from, stringResource(R.string.link_add), onDismiss = { vm.answerLink(false) }, destructive = false) {
                    vm.answerLink(true)
                }
            }
        }
    }
    BackHandler(sub != null) { sub = null }
    BackHandler(sub == null && tab != Tab.HOME) { tab = Tab.HOME }
}

@Composable
private fun BottomBar(selected: Tab, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier) {
    val glass = LocalGlass.current
    GlassSurface(
        modifier
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .fillMaxWidth()
            .height(68.dp),
        shape = RoundedCornerShape(34.dp),
        refraction = 22.dp,
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 6.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            Tab.entries.forEach { t ->
                val on = t == selected
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(26.dp))
                        .then(if (on) Modifier.background(Brand.Green.copy(alpha = 0.22f)) else Modifier)
                        .clickable(role = Role.Tab) { onSelect(t) }
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(t.icon, null, tint = if (on) glass.text else glass.textDim, modifier = Modifier.size(24.dp))
                    Text(
                        stringResource(t.label),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (on) glass.text else glass.textDim,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** Short messages from the view model, shown as a glass pill at the top. */
@Composable
private fun Toasts(vm: MainViewModel, modifier: Modifier = Modifier) {
    var message by remember { mutableStateOf<String?>(null) }
    var last by remember { mutableStateOf("") }
    var serial by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        vm.events.collect { message = it; last = it; serial++ }
    }
    LaunchedEffect(serial) {
        if (message != null) {
            delay(3500)
            message = null
        }
    }
    AnimatedVisibility(
        visible = message != null,
        enter = slideInVertically { -it } + fadeIn(),
        exit = slideOutVertically { -it } + fadeOut(),
        modifier = modifier.statusBarsPadding().padding(16.dp),
    ) {
        GlassSurface(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            tint = Brand.Green.copy(alpha = 0.30f),
            onClick = { message = null },
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 18.dp, vertical = 14.dp),
        ) {
            Text(last, color = LocalGlass.current.text, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
    }
}
