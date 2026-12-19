package io.github.rgoogoonani.wgclient

import android.app.Application
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import io.github.rgoogoonani.wgclient.data.AppCatalog
import io.github.rgoogoonani.wgclient.data.ConfigStore
import io.github.rgoogoonani.wgclient.data.Db
import io.github.rgoogoonani.wgclient.data.SettingsStore
import io.github.rgoogoonani.wgclient.data.SharedData
import io.github.rgoogoonani.wgclient.data.UsageStore
import io.github.rgoogoonani.wgclient.importer.Importer
import io.github.rgoogoonani.wgclient.quality.LineMonitor
import io.github.rgoogoonani.wgclient.quality.Tester
import io.github.rgoogoonani.wgclient.util.LogStore
import io.github.rgoogoonani.wgclient.vpn.Notifications
import io.github.rgoogoonani.wgclient.vpn.VpnController
import io.github.rgoogoonani.wgclient.work.Jobs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Everything long-lived, created once per process. */
class AppGraph(val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val db = Db(context)
    val configs = ConfigStore(db)
    val usage = UsageStore(db)
    val settings = SettingsStore(context)
    val sharedData = SharedData(context)
    val apps = AppCatalog(context)
    val log = LogStore()
    val vpn = VpnController()
    val lineMonitor = LineMonitor(context) { sharedData.iranRanges() }
    val tester = Tester(context, log)
    val importer = Importer(context, configs, log)

    /** "fa" or "en", following the per-app language. */
    fun language(): String {
        val tags = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        return if (tags.isEmpty() || tags.startsWith("fa")) "fa" else "en"
    }
}

class App : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        // Persian first: until the user picks a language, the app speaks Persian.
        if (AppCompatDelegate.getApplicationLocales().isEmpty) {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("fa"))
        }
        Notifications.createChannels(this)
        Jobs.schedule(this)
        graph.log.add("app", "WG Client ${BuildConfig.VERSION_NAME} started")
    }
}

val Context.graph: AppGraph get() = (applicationContext as App).graph
