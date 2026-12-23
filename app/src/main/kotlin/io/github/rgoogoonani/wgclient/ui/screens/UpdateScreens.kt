package io.github.rgoogoonani.wgclient.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import io.github.rgoogoonani.wgclient.BuildConfig
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.core.update.Releases
import io.github.rgoogoonani.wgclient.data.AppSettings
import io.github.rgoogoonani.wgclient.ui.LocalActions
import io.github.rgoogoonani.wgclient.ui.MainViewModel
import io.github.rgoogoonani.wgclient.ui.bytesText
import io.github.rgoogoonani.wgclient.ui.components.ClickRow
import io.github.rgoogoonani.wgclient.ui.components.GlassCard
import io.github.rgoogoonani.wgclient.ui.components.Meter
import io.github.rgoogoonani.wgclient.ui.components.SwitchRow
import io.github.rgoogoonani.wgclient.ui.components.rememberFullSheetState
import io.github.rgoogoonani.wgclient.ui.dot
import io.github.rgoogoonani.wgclient.ui.glass.GlassButton
import io.github.rgoogoonani.wgclient.ui.pctText
import io.github.rgoogoonani.wgclient.ui.theme.Brand
import io.github.rgoogoonani.wgclient.ui.theme.LocalGlass
import io.github.rgoogoonani.wgclient.ui.uiLang
import io.github.rgoogoonani.wgclient.update.UpdateProblem

/** On the home page while there is a newer version, until "Later". */
@Composable
fun UpdateCard(vm: MainViewModel) {
    val u by vm.update.collectAsStateWithLifecycle()
    val new = u.available
    if (!BuildConfig.UPDATES || new == null || u.later) return
    val glass = LocalGlass.current
    GlassCard(onClick = { vm.showUpdate(true) }, tint = Brand.Green.copy(alpha = 0.22f), padding = PaddingValues(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Download, null, tint = Brand.Green, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.update_available, new.version), color = glass.text, style = MaterialTheme.typography.bodyLarge)
                Text(
                    u.progress?.let { stringResource(R.string.update_downloading) + " " + pctText(it * 100.0) } ?: stringResource(R.string.update_card_hint),
                    color = glass.textDim, style = MaterialTheme.typography.bodySmall,
                )
            }
            TextButton(onClick = vm::updateLater) { Text(stringResource(R.string.update_later), color = glass.textDim) }
        }
    }
}

/** The rows of the settings page. */
@Composable
fun UpdateSettings(vm: MainViewModel, s: AppSettings) {
    val u by vm.update.collectAsStateWithLifecycle()
    val actions = LocalActions.current
    SwitchRow(
        stringResource(R.string.update_auto), stringResource(R.string.update_auto_hint), s.autoUpdateCheck,
        { v -> vm.updateSettings { it.copy(autoUpdateCheck = v) } },
    )
    val new = u.available
    if (new != null) {
        ClickRow(stringResource(R.string.update_available, new.version), stringResource(R.string.update_card_hint), Icons.Rounded.Download, tint = Brand.Green) {
            vm.showUpdate(true)
        }
    } else {
        ClickRow(
            stringResource(R.string.update_check),
            when {
                u.checking -> stringResource(R.string.update_checking)
                u.problem == UpdateProblem.CHECK -> stringResource(R.string.update_check_failed)
                u.checkedAt > 0 -> stringResource(R.string.update_latest)
                else -> null
            },
            Icons.Rounded.Refresh,
        ) { vm.checkForUpdate() }
    }
    ClickRow(stringResource(R.string.downloads), RELEASES_URL.removePrefix("https://")) { actions.openUrl(RELEASES_URL) }
}

/** What is new, and the button that downloads and installs it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateSheet(vm: MainViewModel) {
    val u by vm.update.collectAsStateWithLifecycle()
    val new = u.available ?: return
    val glass = LocalGlass.current
    val actions = LocalActions.current
    val lang = uiLang()
    ModalBottomSheet(onDismissRequest = { vm.showUpdate(false) }, sheetState = rememberFullSheetState()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column {
                Text(stringResource(R.string.update_title, new.version), style = MaterialTheme.typography.headlineSmall, color = glass.text)
                val size = vm.g.updater.size(new)?.let { dot() + bytesText(it) }.orEmpty()
                Text(stringResource(R.string.update_installed, BuildConfig.VERSION_NAME) + size, color = glass.textDim, style = MaterialTheme.typography.bodySmall)
            }
            val changes = remember(new, lang) { markdown(Releases.changes(new.notes, lang)) }
            if (changes.isNotEmpty()) {
                Text(changes, color = glass.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()))
            }
            val problem = when (u.problem) {
                UpdateProblem.DOWNLOAD -> R.string.update_download_failed
                UpdateProblem.DAMAGED -> R.string.update_damaged
                UpdateProblem.CHECK, null -> null
            }
            if (problem != null) Text(stringResource(problem), color = Brand.Error, style = MaterialTheme.typography.bodyMedium)
            val progress = u.progress
            if (progress != null) {
                Text(stringResource(R.string.update_downloading) + " " + pctText(progress * 100.0), color = glass.textDim, style = MaterialTheme.typography.bodyMedium)
                Meter(progress, Brand.Green)
                GlassButton(stringResource(R.string.cancel), { vm.g.updater.cancel() }, Modifier.fillMaxWidth())
            } else {
                GlassButton(
                    stringResource(if (u.file != null) R.string.update_install_ready else R.string.update_install),
                    { vm.g.updater.download() }, Modifier.fillMaxWidth(), accent = Brand.Green,
                )
                // Android asks this once per app that installs others.
                val context = LocalContext.current
                // Asked again after a visit to Android's settings.
                val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
                if (remember(lifecycle) { !context.packageManager.canRequestPackageInstalls() }) {
                    Text(stringResource(R.string.update_allow), color = glass.textDim, style = MaterialTheme.typography.bodySmall)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = vm::updateLater) { Text(stringResource(R.string.update_later)) }
                    TextButton(onClick = { actions.openUrl(vm.g.updater.page(new)) }) { Text(stringResource(R.string.update_browser)) }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** The little Markdown the release notes use: lists, bold text, code and links. */
internal fun markdown(text: String): AnnotatedString = buildAnnotatedString {
    text.lines().forEachIndexed { i, raw ->
        if (i > 0) append('\n')
        val heading = raw.startsWith("#")
        val line = raw.trimStart('#').let { if (heading) it.trim() else it }
            .replace(Regex("""^(\s*)[-*] """), "$1• ")
            .replace(Regex("""\[([^]]+)]\([^)]*\)"""), "$1")
            .replace("`", "")
        line.split("**").forEachIndexed { n, part ->
            if (heading || n % 2 == 1) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(part) } else append(part)
        }
    }
}
