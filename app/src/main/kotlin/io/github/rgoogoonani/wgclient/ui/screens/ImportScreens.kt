package io.github.rgoogoonani.wgclient.ui.screens

import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.ui.LocalActions
import io.github.rgoogoonani.wgclient.ui.MainViewModel
import io.github.rgoogoonani.wgclient.ui.Nav
import io.github.rgoogoonani.wgclient.ui.Sub
import io.github.rgoogoonani.wgclient.ui.components.GlassIconButton
import io.github.rgoogoonani.wgclient.ui.components.rememberFullSheetState
import io.github.rgoogoonani.wgclient.ui.glass.GlassButton
import io.github.rgoogoonani.wgclient.ui.glass.GlassSurface
import io.github.rgoogoonani.wgclient.ui.qr.QrCamera
import io.github.rgoogoonani.wgclient.ui.theme.Brand
import io.github.rgoogoonani.wgclient.ui.theme.LocalGlass

private enum class ImportInput { NONE, SUBSCRIPTION, TEXT }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportSheet(vm: MainViewModel, nav: Nav, onDismiss: () -> Unit) {
    val actions = LocalActions.current
    var input by remember { mutableStateOf(ImportInput.NONE) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberFullSheetState()) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.import_title), style = MaterialTheme.typography.titleLarge, color = LocalGlass.current.text,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
            ImportOption(Icons.Rounded.FolderZip, R.string.import_file, R.string.import_file_hint, Brand.Violet) {
                actions.pickFiles(); onDismiss()
            }
            ImportOption(Icons.Rounded.QrCodeScanner, R.string.import_qr, R.string.import_qr_hint, Brand.Cyan) {
                actions.requestCamera { nav.open(Sub.SCAN) }
                onDismiss()
            }
            ImportOption(Icons.Rounded.ContentPaste, R.string.import_clipboard, R.string.import_clipboard_hint, Brand.Pink) {
                val text = actions.pasteClipboard()
                if (text == null) vm.say(R.string.clipboard_empty) else vm.importText(text, "clipboard")
                onDismiss()
            }
            ImportOption(Icons.Rounded.RssFeed, R.string.import_subscription, R.string.import_subscription_hint, Brand.Connected) {
                input = ImportInput.SUBSCRIPTION
            }
            ImportOption(Icons.Rounded.Keyboard, R.string.import_text, R.string.import_text_hint, Brand.Connecting) {
                input = ImportInput.TEXT
            }
        }
    }
    when (input) {
        ImportInput.SUBSCRIPTION -> TextDialog(
            stringResource(R.string.import_subscription), stringResource(R.string.link), "https://",
            keyboard = KeyboardType.Uri, onDismiss = { input = ImportInput.NONE },
        ) { url ->
            val u = url.trim()
            if (u.startsWith("http://") || u.startsWith("https://")) vm.addSubscription(u) else vm.say(R.string.import_nothing)
            input = ImportInput.NONE
            onDismiss()
        }
        ImportInput.TEXT -> TextDialog(
            stringResource(R.string.import_text), stringResource(R.string.import_text_hint), "",
            singleLine = false, onDismiss = { input = ImportInput.NONE },
        ) { text ->
            if (text.isNotBlank()) vm.importText(text, "text")
            input = ImportInput.NONE
            onDismiss()
        }
        ImportInput.NONE -> Unit
    }
}

@Composable
private fun ImportOption(icon: ImageVector, title: Int, hint: Int, color: Color, onClick: () -> Unit) {
    val glass = LocalGlass.current
    GlassSurface(Modifier.fillMaxWidth(), onClick = onClick, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = color, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(16.dp))
            Column {
                Text(stringResource(title), color = glass.text, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(hint), color = glass.textDim, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** Full-screen camera that imports the first QR code it sees. */
@Composable
fun QrScanScreen(vm: MainViewModel, onDone: () -> Unit) {
    val actions = LocalActions.current
    Box(Modifier.fillMaxSize()) {
        QrCamera(onResult = { text -> vm.importText(text, "qr"); onDone() }, modifier = Modifier.fillMaxSize())
        Box(
            Modifier
                .align(Alignment.Center)
                .size(260.dp)
                .border(3.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(28.dp))
        )
        Row(Modifier.statusBarsPadding().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassIconButton(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back), onDone)
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.scan_hint), color = Color.White, style = MaterialTheme.typography.titleMedium)
        }
        GlassButton(
            stringResource(R.string.import_qr_hint),
            onClick = { actions.pickQrImage(); onDone() },
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(24.dp).fillMaxWidth(),
            leading = { Icon(Icons.Rounded.Image, null, tint = LocalGlass.current.text) },
        )
        Spacer(Modifier.height(0.dp))
    }
}
