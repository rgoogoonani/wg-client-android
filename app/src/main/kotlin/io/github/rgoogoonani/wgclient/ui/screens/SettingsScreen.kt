package io.github.rgoogoonani.wgclient.ui.screens

import io.github.rgoogoonani.wgclient.ui.uiLang
import io.github.rgoogoonani.wgclient.util.AppLanguage
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.automirrored.rounded.Subject
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rgoogoonani.wgclient.BuildConfig
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.core.net.IpAddress
import io.github.rgoogoonani.wgclient.data.AppSettings
import io.github.rgoogoonani.wgclient.data.SplitMode
import io.github.rgoogoonani.wgclient.data.ThemeMode
import io.github.rgoogoonani.wgclient.ui.LocalActions
import io.github.rgoogoonani.wgclient.ui.MainViewModel
import io.github.rgoogoonani.wgclient.ui.Nav
import io.github.rgoogoonani.wgclient.ui.Sub
import io.github.rgoogoonani.wgclient.ui.components.BottomBarSpace
import io.github.rgoogoonani.wgclient.ui.components.ClickRow
import io.github.rgoogoonani.wgclient.ui.components.GlassCard
import io.github.rgoogoonani.wgclient.ui.components.ScreenTitle
import io.github.rgoogoonani.wgclient.ui.components.SectionTitle
import io.github.rgoogoonani.wgclient.ui.components.SwitchRow
import io.github.rgoogoonani.wgclient.ui.glass.GlassSegmented
import io.github.rgoogoonani.wgclient.ui.theme.Brand
import io.github.rgoogoonani.wgclient.ui.theme.LocalGlass

const val RELEASES_URL = "https://github.com/rgoogoonani/wg-client/releases"

@Composable
fun SettingsScreen(vm: MainViewModel, nav: Nav) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val s = settings ?: return
    val actions = LocalActions.current
    val glass = LocalGlass.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var dnsDialog by remember { mutableStateOf(false) }
    var licenses by remember { mutableStateOf(false) }
    fun set(f: (AppSettings) -> AppSettings) = vm.updateSettings(f)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenTitle(stringResource(R.string.tab_settings))

        SectionTitle(stringResource(R.string.section_connection))
        Card {
            SwitchRow(stringResource(R.string.smart_connect), stringResource(R.string.smart_connect_hint), s.smartConnect, { v -> set { it.copy(smartConnect = v) } })
            SwitchRow(stringResource(R.string.failover), stringResource(R.string.failover_hint), s.failover, { v -> set { it.copy(failover = v) } })
            SwitchRow(stringResource(R.string.auto_reconnect), stringResource(R.string.auto_reconnect_hint), s.autoReconnect, { v -> set { it.copy(autoReconnect = v) } })
            SwitchRow(stringResource(R.string.connect_on_boot), null, s.connectOnBoot, { v -> set { it.copy(connectOnBoot = v) } })
            ClickRow(stringResource(R.string.kill_switch), stringResource(R.string.kill_switch_hint), Icons.Rounded.Lock, onClick = actions.openVpnSettings)
        }

        SectionTitle(stringResource(R.string.section_routing))
        Card {
            val count = s.splitApps.size + s.splitPresets.size
            val summary = when {
                s.splitMode == SplitMode.ALL || count == 0 -> stringResource(R.string.split_all)
                s.splitMode == SplitMode.ONLY_SELECTED -> stringResource(R.string.split_summary_only, s.splitApps.size) +
                    presetSummary(s.splitPresets)
                else -> stringResource(R.string.split_summary_except, s.splitApps.size) + presetSummary(s.splitPresets)
            }
            ClickRow(stringResource(R.string.split_apps), summary, Icons.Rounded.Apps) { nav.open(Sub.APPS) }
            SwitchRow(stringResource(R.string.iran_direct), stringResource(R.string.iran_direct_hint), s.iranDirect, { v -> set { it.copy(iranDirect = v) } })
            SwitchRow(stringResource(R.string.bypass_lan), stringResource(R.string.bypass_lan_hint), s.bypassLan, { v -> set { it.copy(bypassLan = v) } })
            ClickRow(
                stringResource(R.string.custom_dns),
                s.customDns.joinToString(", ").ifEmpty { stringResource(R.string.custom_dns_hint) },
                Icons.Rounded.Dns,
            ) { dnsDialog = true }
            Text(
                stringResource(R.string.apps_reconnect_note), color = glass.textDim, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }

        SectionTitle(stringResource(R.string.section_gaming))
        Card {
            ClickRow(
                stringResource(R.string.game_apps),
                if (s.gameApps.isEmpty()) stringResource(R.string.game_apps_all) else stringResource(R.string.selected_n, s.gameApps.size),
                Icons.Rounded.SportsEsports,
            ) { nav.open(Sub.GAMES) }
            SwitchRow(stringResource(R.string.with_discord), stringResource(R.string.mode_gaming_hint), s.gamingDiscord, { v -> set { it.copy(gamingDiscord = v) } })
        }

        SectionTitle(stringResource(R.string.section_data))
        Card {
            SwitchRow(stringResource(R.string.cap_alerts), null, s.capAlerts, { v -> set { it.copy(capAlerts = v) } })
            SwitchRow(stringResource(R.string.auto_update_data), null, s.autoUpdateData, { v -> set { it.copy(autoUpdateData = v) } })
            ClickRow(stringResource(R.string.update_now), null, Icons.Rounded.Refresh) { vm.refreshSharedData() }
        }

        SectionTitle(stringResource(R.string.section_appearance))
        Card {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.language), color = glass.textDim, style = MaterialTheme.typography.labelLarge)
                GlassSegmented(
                    listOf(stringResource(R.string.lang_fa), stringResource(R.string.lang_en)),
                    if (uiLang() == "fa") 0 else 1,
                    { i -> AppLanguage.set(context, if (i == 0) "fa" else "en") },
                )
                Text(stringResource(R.string.theme), color = glass.textDim, style = MaterialTheme.typography.labelLarge)
                GlassSegmented(
                    listOf(stringResource(R.string.theme_system), stringResource(R.string.theme_dark), stringResource(R.string.theme_light)),
                    s.theme.ordinal,
                    { i -> set { it.copy(theme = ThemeMode.entries[i]) } },
                )
            }
        }

        SectionTitle(stringResource(R.string.section_backup))
        Card {
            ClickRow(stringResource(R.string.backup_export), stringResource(R.string.backup_hint), Icons.Rounded.Backup, onClick = actions.exportBackup)
            ClickRow(stringResource(R.string.backup_import), null, Icons.Rounded.Restore, onClick = actions.importBackup)
        }

        SectionTitle(stringResource(R.string.section_help))
        Card {
            ClickRow(stringResource(R.string.logs), stringResource(R.string.logs_hint), Icons.AutoMirrored.Rounded.Subject) { nav.open(Sub.LOGS) }
            ClickRow(stringResource(R.string.downloads), RELEASES_URL.removePrefix("https://"), Icons.Rounded.Download) { actions.openUrl(RELEASES_URL) }
            ClickRow(stringResource(R.string.licenses), null, Icons.Rounded.Gavel) { licenses = true }
            ClickRow(
                stringResource(R.string.about),
                stringResource(R.string.version, BuildConfig.VERSION_NAME) + "\n" + stringResource(R.string.about_text),
                Icons.Rounded.Info,
            ) { }
        }
        Spacer(Modifier.height(BottomBarSpace))
    }

    if (dnsDialog) {
        TextDialog(
            stringResource(R.string.custom_dns), stringResource(R.string.custom_dns_hint), s.customDns.joinToString(", "),
            keyboard = KeyboardType.Uri, onDismiss = { dnsDialog = false },
        ) { text ->
            val parts = toLatinDigits(text).split(',', ' ', '،').map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.all { IpAddress.parse(it) != null }) {
                set { it.copy(customDns = parts) }
                dnsDialog = false
            } else vm.say(R.string.invalid_dns)
        }
    }
    if (licenses) LicensesDialog { licenses = false }
}

@Composable
private fun presetSummary(presets: Set<String>): String {
    if (presets.isEmpty()) return ""
    return " + " + presets.mapNotNull { presetName(it)?.let { id -> stringResource(id) } }.joinToString("، ")
}

fun presetName(id: String): Int? = when (id) {
    "games" -> R.string.preset_games
    "discord" -> R.string.preset_discord
    "browsers" -> R.string.preset_browsers
    "telegram" -> R.string.preset_telegram
    "social" -> R.string.preset_social
    else -> null
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    GlassCard(Modifier.padding(horizontal = 16.dp), padding = androidx.compose.foundation.layout.PaddingValues(4.dp)) { content() }
}

private val LICENSES = listOf(
    "AmneziaWG (amneziawg-go)" to "MIT",
    "WireGuard-go" to "MIT",
    "gVisor netstack" to "Apache-2.0",
    "OpenVPN 2.7" to "GPL-2.0",
    "OpenSSL 3.5" to "Apache-2.0",
    "LZ4" to "BSD-2-Clause",
    "LZO" to "GPL-2.0",
    "Vazirmatn font" to "OFL-1.1",
    "ZXing" to "Apache-2.0",
    "Kyant Backdrop" to "Apache-2.0",
    "AndroidX, Jetpack Compose, Kotlin" to "Apache-2.0",
    "Iran IP ranges (ipverse/rir-ip)" to "CC0-1.0",
)

@Composable
private fun LicensesDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.licenses)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LICENSES.forEach { (name, license) ->
                    Text("$name — $license", style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "OpenVPN and LZO are GPL-2.0: their source and build scripts are published with each release.",
                    style = MaterialTheme.typography.bodySmall, color = Brand.Idle,
                )
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
