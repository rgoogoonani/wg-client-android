package io.github.rgoogoonani.wgclient.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.core.config.Protocol
import io.github.rgoogoonani.wgclient.data.Subscription
import io.github.rgoogoonani.wgclient.data.UsageStore
import io.github.rgoogoonani.wgclient.data.VpnConfig
import io.github.rgoogoonani.wgclient.ui.LocalActions
import io.github.rgoogoonani.wgclient.ui.MainViewModel
import io.github.rgoogoonani.wgclient.ui.Nav
import io.github.rgoogoonani.wgclient.ui.bytesText
import io.github.rgoogoonani.wgclient.ui.color
import io.github.rgoogoonani.wgclient.ui.components.BottomBarSpace
import io.github.rgoogoonani.wgclient.ui.components.ClickRow
import io.github.rgoogoonani.wgclient.ui.components.GlassIconButton
import io.github.rgoogoonani.wgclient.ui.components.Meter
import io.github.rgoogoonani.wgclient.ui.components.ScreenTitle
import io.github.rgoogoonani.wgclient.ui.components.SectionTitle
import io.github.rgoogoonani.wgclient.ui.components.rememberFullSheetState
import io.github.rgoogoonani.wgclient.ui.dot
import io.github.rgoogoonani.wgclient.ui.glass.GlassButton
import io.github.rgoogoonani.wgclient.ui.glass.GlassSurface
import io.github.rgoogoonani.wgclient.ui.glass.GlassTile
import io.github.rgoogoonani.wgclient.ui.glass.Pill
import io.github.rgoogoonani.wgclient.ui.label
import io.github.rgoogoonani.wgclient.ui.msText
import io.github.rgoogoonani.wgclient.ui.number
import io.github.rgoogoonani.wgclient.ui.qr.Qr
import io.github.rgoogoonani.wgclient.ui.theme.Brand
import io.github.rgoogoonani.wgclient.ui.theme.LocalGlass
import io.github.rgoogoonani.wgclient.vpn.VpnStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class ConfigDialog { ACTIONS, RENAME, CAP, CREDENTIALS, QR, DELETE }

@Composable
fun ConfigsScreen(vm: MainViewModel, nav: Nav) {
    val configs by vm.configs.collectAsStateWithLifecycle()
    val subs by vm.subscriptions.collectAsStateWithLifecycle()
    val testing by vm.testing.collectAsStateWithLifecycle()
    val usage by vm.monthUsage.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val glass = LocalGlass.current
    var sortBest by rememberSaveable { mutableStateOf(true) }
    var dialog by remember { mutableStateOf<Pair<ConfigDialog, VpnConfig>?>(null) }
    var deleteSub by remember { mutableStateOf<Subscription?>(null) }

    val shown = if (sortBest) configs.sortedWith(compareBy<VpnConfig> { it.lastTest?.score ?: Double.MAX_VALUE }.thenByDescending { it.favorite }) else configs

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = BottomBarSpace)) {
        item {
            ScreenTitle(stringResource(R.string.tab_configs)) {
                GlassIconButton(Icons.Rounded.Add, stringResource(R.string.add_config), nav.showImport)
            }
        }
        if (configs.isEmpty()) {
            item {
                Column(Modifier.padding(16.dp)) {
                    Text(stringResource(R.string.welcome_text), color = glass.textDim)
                    Spacer(Modifier.height(16.dp))
                    GlassButton(stringResource(R.string.add_config), nav.showImport, Modifier.fillMaxWidth(), accent = Brand.Green)
                }
            }
        } else {
            item {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val t = testing
                    if (t == null) {
                        GlassButton(
                            stringResource(R.string.test_all), vm::testAll, Modifier.weight(1f), accent = Brand.Teal,
                            leading = { Icon(Icons.Rounded.Speed, null, tint = glass.text) },
                        )
                    } else {
                        GlassButton(stringResource(R.string.stop), vm::cancelTests, Modifier.weight(1f))
                    }
                    GlassButton(
                        stringResource(R.string.sort_best), { sortBest = !sortBest }, Modifier.weight(1f),
                        accent = if (sortBest) Brand.Green else null,
                    )
                }
            }
            testing?.let { t ->
                item {
                    Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                        Text(stringResource(R.string.testing_n, t.done, t.total), color = glass.textDim, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(6.dp))
                        Meter(if (t.total == 0) 0f else t.done.toFloat() / t.total, Brand.Teal)
                    }
                }
            }
            if (testing == null && configs.none { it.lastTest != null }) {
                item {
                    Text(
                        stringResource(R.string.never_tested), color = glass.textDim, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
                    )
                }
            }
            items(shown, key = { it.id }) { c ->
                ConfigRow(
                    c, usage[c.id], active = status.activeConfig?.id == c.id,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp),
                ) { dialog = ConfigDialog.ACTIONS to c }
            }
        }
        if (subs.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.subscriptions)) }
            items(subs, key = { "s" + it.id }) { sub ->
                GlassTile(
                    Modifier.padding(horizontal = 16.dp, vertical = 5.dp).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.RssFeed, null, tint = Brand.Teal)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(sub.name, color = glass.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (sub.lastError != null) Text(stringResource(R.string.subscription_error), color = Brand.Error, style = MaterialTheme.typography.bodySmall)
                        }
                        GlassIconButton(Icons.Rounded.Refresh, stringResource(R.string.update), vm::refreshSubscriptions)
                        Spacer(Modifier.width(8.dp))
                        GlassIconButton(Icons.Rounded.Delete, stringResource(R.string.delete), { deleteSub = sub }, tint = Brand.Error)
                    }
                }
            }
        }
    }

    dialog?.let { (kind, c) ->
        val close = { dialog = null }
        when (kind) {
            ConfigDialog.ACTIONS -> ConfigActions(vm, c, status, onPick = { dialog = it to c }, onDismiss = close)
            ConfigDialog.RENAME -> TextDialog(stringResource(R.string.rename), stringResource(R.string.name), c.name, onDismiss = close) {
                if (it.isNotBlank()) vm.rename(c, it)
                close()
            }
            ConfigDialog.CAP -> {
                val gb = c.capBytes?.let { number(it / (1024.0 * 1024 * 1024), java.util.Locale.US, 2) }.orEmpty()
                TextDialog(
                    stringResource(R.string.data_cap), stringResource(R.string.data_cap_hint), gb,
                    keyboard = KeyboardType.Decimal, onDismiss = close,
                ) { text ->
                    val v = text.trim().replace('٫', '.').replace(',', '.').let(::toLatinDigits).toDoubleOrNull()
                    vm.setCap(c, v)
                    close()
                }
            }
            ConfigDialog.CREDENTIALS -> CredentialsDialog(c, onDismiss = close) { u, p -> vm.setCredentials(c, u, p); close() }
            ConfigDialog.QR -> QrDialog(c, onDismiss = close)
            ConfigDialog.DELETE -> ConfirmDialog(stringResource(R.string.delete_confirm, c.name), stringResource(R.string.delete), onDismiss = close) {
                vm.delete(listOf(c.id)); close()
            }
        }
    }
    deleteSub?.let { sub ->
        ConfirmDialog(stringResource(R.string.delete_confirm, sub.name), stringResource(R.string.delete), onDismiss = { deleteSub = null }) {
            vm.deleteSubscription(sub.id); deleteSub = null
        }
    }
}

/** Persian/Arabic digits typed on a Persian keyboard, as ASCII. */
fun toLatinDigits(s: String): String = buildString {
    s.forEach { ch ->
        append(
            when (ch) {
                in '۰'..'۹' -> '0' + (ch - '۰')
                in '٠'..'٩' -> '0' + (ch - '٠')
                else -> ch
            }
        )
    }
}

@Composable
private fun ConfigRow(c: VpnConfig, used: UsageStore.Total?, active: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val glass = LocalGlass.current
    GlassTile(
        modifier.fillMaxWidth(),
        tint = if (active) Brand.Connected.copy(alpha = 0.16f) else null,
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (c.favorite) {
                    Icon(Icons.Rounded.Star, null, tint = Brand.Connecting, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(c.name, color = glass.text, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val usedText = used?.let { stringResource(R.string.used_this_month, bytesText(it.total)) }
                    val line = listOfNotNull(
                        c.protocol.label(),
                        if (active) stringResource(R.string.config_active) else null,
                        usedText,
                    ).joinToString(dot())
                    Text(line, color = glass.textDim, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val t = c.lastTest
                if (t != null) {
                    Column(horizontalAlignment = Alignment.End) {
                        Pill(if (t.ok) msText(t.medianMs) else stringResource(R.string.no_answer), t.grade.color())
                        Text(stringResource(t.grade.label()), color = t.grade.color(), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            val cap = c.capBytes
            if (cap != null && cap > 0) {
                Spacer(Modifier.height(8.dp))
                val usedBytes = used?.total ?: 0
                val f = usedBytes.toFloat() / cap
                Meter(f, if (f >= 1f) Brand.Error else if (f >= 0.8f) Brand.Connecting else Brand.Connected)
                Text(stringResource(R.string.of_cap, bytesText(usedBytes), bytesText(cap)), color = glass.textDim, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConfigActions(vm: MainViewModel, c: VpnConfig, status: VpnStatus, onPick: (ConfigDialog) -> Unit, onDismiss: () -> Unit) {
    val actions = LocalActions.current
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberFullSheetState()) {
        Column(Modifier.padding(horizontal = 12.dp).padding(bottom = 32.dp)) {
            Text(
                c.name, style = MaterialTheme.typography.titleLarge, color = LocalGlass.current.text,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            val connected = status.activeConfig?.id == c.id
            ActionRow(Icons.Rounded.PowerSettingsNew, stringResource(if (connected) R.string.disconnect else R.string.connect), Brand.Connected) {
                if (connected) vm.disconnect() else {
                    vm.updateSettings { it.copy(selectedConfigId = c.id, smartConnect = false) }
                    actions.connect(c.id)
                }
                onDismiss()
            }
            ActionRow(if (c.favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder, stringResource(R.string.favorite)) {
                vm.toggleFavorite(c); onDismiss()
            }
            ActionRow(Icons.Rounded.Edit, stringResource(R.string.rename)) { onPick(ConfigDialog.RENAME) }
            ActionRow(Icons.Rounded.Tune, stringResource(R.string.data_cap)) { onPick(ConfigDialog.CAP) }
            if (c.protocol == Protocol.OPENVPN) ActionRow(Icons.Rounded.Key, stringResource(R.string.credentials)) { onPick(ConfigDialog.CREDENTIALS) }
            ActionRow(Icons.Rounded.QrCode2, stringResource(R.string.show_qr)) { onPick(ConfigDialog.QR) }
            ActionRow(Icons.Rounded.ContentCopy, stringResource(R.string.copy_config)) {
                actions.copy(c.body, true); onDismiss()
            }
            ActionRow(Icons.Rounded.Delete, stringResource(R.string.delete), Brand.Error) { onPick(ConfigDialog.DELETE) }
        }
    }
}

@Composable
private fun ActionRow(icon: ImageVector, title: String, tint: Color? = null, onClick: () -> Unit) =
    ClickRow(title = title, icon = icon, tint = tint, onClick = onClick)

@Composable
fun TextDialog(
    title: String,
    label: String,
    initial: String,
    keyboard: KeyboardType = KeyboardType.Text,
    singleLine: Boolean = true,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                text, { text = it }, label = { Text(label) }, singleLine = singleLine,
                keyboardOptions = KeyboardOptions(keyboardType = keyboard),
                // Links, numbers and config text read left to right; names follow what is typed.
                textStyle = LocalTextStyle.current.copy(
                    textDirection = if (keyboard == KeyboardType.Text && singleLine) TextDirection.Content else TextDirection.Ltr,
                ),
                modifier = Modifier.fillMaxWidth().then(if (singleLine) Modifier else Modifier.height(180.dp)),
            )
        },
        confirmButton = { TextButton({ onSave(text) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun ConfirmDialog(text: String, confirm: String, onDismiss: () -> Unit, destructive: Boolean = true, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(text) },
        confirmButton = { TextButton(onConfirm) { Text(confirm, color = if (destructive) Brand.Error else Color.Unspecified) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun CredentialsDialog(c: VpnConfig, onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    var user by remember { mutableStateOf(c.username.orEmpty()) }
    val pass = rememberTextFieldState(c.password.orEmpty())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.credentials)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(user, { user = it }, label = { Text(stringResource(R.string.username)) }, singleLine = true)
                OutlinedSecureTextField(state = pass, label = { Text(stringResource(R.string.password)) })
            }
        },
        confirmButton = { TextButton({ onSave(user, pass.text.toString()) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun QrDialog(c: VpnConfig, onDismiss: () -> Unit) {
    var tooBig by remember { mutableStateOf(false) }
    val image by produceState<ImageBitmap?>(null, c.body) {
        value = withContext(Dispatchers.Default) { Qr.encode(c.body) }
        tooBig = value == null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(c.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (tooBig) Text(stringResource(R.string.qr_too_big))
                else {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)).background(Color.White)) {
                        image?.let { Image(it, stringResource(R.string.show_qr), Modifier.fillMaxSize()) }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(stringResource(R.string.secret_warning), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
