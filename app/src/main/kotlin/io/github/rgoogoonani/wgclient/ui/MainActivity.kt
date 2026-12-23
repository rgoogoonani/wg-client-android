package io.github.rgoogoonani.wgclient.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.provider.Settings
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.rgoogoonani.wgclient.BuildConfig
import io.github.rgoogoonani.wgclient.R
import io.github.rgoogoonani.wgclient.data.ThemeMode
import io.github.rgoogoonani.wgclient.ui.qr.Qr
import io.github.rgoogoonani.wgclient.ui.theme.WgTheme
import io.github.rgoogoonani.wgclient.ui.theme.isDark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Things only the activity can do (permissions, pickers, other apps). */
class UiActions(
    val connect: (Long?) -> Unit,
    val pickFiles: () -> Unit,
    val pickQrImage: () -> Unit,
    val requestCamera: (onGranted: () -> Unit) -> Unit,
    val pasteClipboard: () -> String?,
    val copy: (text: String, sensitive: Boolean) -> Unit,
    val shareText: (text: String) -> Unit,
    val exportBackup: () -> Unit,
    val importBackup: () -> Unit,
    val openUrl: (String) -> Unit,
    val openVpnSettings: () -> Unit,
    /** Hands a downloaded update to Android's installer. */
    val install: (File) -> Unit,
)

val LocalActions = staticCompositionLocalOf<UiActions> { error("UiActions not provided") }

class MainActivity : AppCompatActivity() {
    private val vm: MainViewModel by viewModels()

    private var cameraGranted: (() -> Unit)? = null

    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK) vm.connect(vm.pendingConnect) else vm.say(R.string.error_permission)
        vm.pendingConnect = null
    }

    /** Connecting goes on whatever the answer is. */
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { askForVpn() }

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) cameraGranted?.invoke() else vm.say(R.string.camera_denied)
        cameraGranted = null
    }

    private val openFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.importUris(uris)
    }

    private val openQrImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) lifecycleScope.launch {
            val text = withContext(Dispatchers.Default) { Qr.decodeImage(this@MainActivity, uri) }
            if (text == null) vm.say(R.string.import_nothing) else vm.importText(text, "qr")
        }
    }

    private val createBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) vm.exportBackup(uri)
    }

    private val openBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importBackup(uri)
    }

    private val actions by lazy {
        UiActions(
            connect = ::requestConnect,
            pickFiles = { openFiles.launch(arrayOf("*/*")) },
            pickQrImage = { openQrImage.launch("image/*") },
            requestCamera = { onGranted ->
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) onGranted()
                else {
                    cameraGranted = onGranted
                    cameraPermission.launch(Manifest.permission.CAMERA)
                }
            },
            pasteClipboard = ::clipboardText,
            copy = ::copy,
            shareText = { text ->
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                startActivity(Intent.createChooser(send, null))
            },
            exportBackup = { createBackup.launch("green-ping-backup.json") },
            importBackup = { openBackup.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) },
            openUrl = { url -> runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } },
            openVpnSettings = {
                runCatching { startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }
                    .onFailure { runCatching { startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) } }
            },
            install = ::install,
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleIntent(intent)
        if (BuildConfig.UPDATES) lifecycleScope.launch {
            // Android opens the installer only from a window the user is looking at.
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch { vm.g.updater.installs.collect(::install) }
                // The background job may be held back for days by the phone's battery saver.
                delay(UPDATE_CHECK_DELAY_MS)
                vm.checkForUpdateIfDue()
            }
        }
        setContent {
            val settings by vm.settings.collectAsStateWithLifecycle()
            val theme = settings?.theme ?: ThemeMode.SYSTEM
            val dark = isDark(theme)
            // The clock and the navigation buttons follow the app's theme, not the phone's.
            LaunchedEffect(dark) {
                val none = android.graphics.Color.TRANSPARENT
                val bars = if (dark) SystemBarStyle.dark(none) else SystemBarStyle.light(none, none)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            WgTheme(theme) {
                androidx.compose.runtime.CompositionLocalProvider(LocalActions provides actions) {
                    AppRoot(vm)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** "Open with", share and vpn:// links. */
    private fun handleIntent(intent: Intent?) {
        intent ?: return
        when (intent.action) {
            ACTION_UPDATE -> vm.showUpdate(true)
            Intent.ACTION_VIEW -> {
                val data = intent.data ?: return
                when (data.scheme) {
                    // Any web page can open these, so the user is asked first.
                    "vpn" -> vm.offerLink(data.toString())
                    "wgclient" -> data.getQueryParameter("url")?.takeIf { it.startsWith("https://") }?.let(vm::offerLink)
                    else -> vm.importUris(listOf(data))
                }
            }
            Intent.ACTION_SEND -> {
                val stream = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                if (stream != null) vm.importUris(listOf(stream))
                else intent.getStringExtra(Intent.EXTRA_TEXT)?.let { vm.importText(it, "share") }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                if (!list.isNullOrEmpty()) vm.importUris(list)
            }
        }
        // Handled once: a recreated activity must not import it again.
        intent.action = null
    }

    /** One question at a time: notifications (Android 13+), then the VPN, then connect. */
    private fun requestConnect(configId: Long?) {
        vm.pendingConnect = configId
        if (Build.VERSION.SDK_INT >= 33 && !vm.askedForNotifications &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            vm.askedForNotifications = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else askForVpn()
    }

    private fun askForVpn() {
        val consent = vm.g.vpn.permissionIntent(this)
        if (consent == null) {
            vm.connect(vm.pendingConnect)
            vm.pendingConnect = null
        } else runCatching { vpnPermission.launch(consent) }.onFailure { vm.say(R.string.error_permission) }
    }

    private fun install(file: File) {
        val open = Intent(Intent.ACTION_VIEW)
            .setDataAndType(FileProvider.getUriForFile(this, "$packageName.files", file), "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(open) }.onFailure { vm.say(R.string.update_no_installer) }
    }

    private fun clipboardText(): String? {
        val cm = getSystemService(ClipboardManager::class.java) ?: return null
        val clip = cm.primaryClip ?: return null
        return (0 until clip.itemCount).joinToString("\n") { clip.getItemAt(it).coerceToText(this).toString() }.trim().ifEmpty { null }
    }

    private fun copy(text: String, sensitive: Boolean) {
        val cm = getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText(getString(R.string.app_name), text)
        if (sensitive) {
            // Keeps keys out of the clipboard preview on Android 13+.
            clip.description.extras = PersistableBundle().apply {
                if (Build.VERSION.SDK_INT >= 33) putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                else putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
        }
        cm.setPrimaryClip(clip)
        if (Build.VERSION.SDK_INT < 33) vm.say(R.string.copied)
    }

    companion object {
        /** Opens the page of the new version (from its notification). */
        const val ACTION_UPDATE = "io.github.rgoogoonani.wgclient.UPDATE"

        /** The first seconds belong to what the app was opened for. */
        private const val UPDATE_CHECK_DELAY_MS = 5_000L
    }
}
