package io.github.rgoogoonani.wgclient.data

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import io.github.rgoogoonani.wgclient.core.apps.AppFacts
import io.github.rgoogoonani.wgclient.core.apps.AppPreset
import io.github.rgoogoonani.wgclient.core.apps.AppPresetMatcher
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Installed apps that use the internet, for split tunneling and gaming mode. */
class AppCatalog(private val context: Context) {

    data class App(val facts: AppFacts, val isSystem: Boolean) {
        val packageName: String get() = facts.packageName
        val label: String get() = facts.label
    }

    @Volatile
    private var cache: List<App>? = null

    /** Call when an app was installed, updated or removed. */
    fun invalidate() {
        cache = null
    }

    suspend fun apps(refresh: Boolean = false): List<App> = withContext(Dispatchers.IO) {
        cache?.takeIf { !refresh } ?: load().also { cache = it }
    }

    private fun load(): List<App> {
        val pm = context.packageManager
        val browsers = pm.queryIntentActivities(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")),
            PackageManager.MATCH_ALL
        ).map { it.activityInfo.packageName }.toSet()
        val own = context.packageName
        @Suppress("DEPRECATION")
        val pkgs = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
        return pkgs.asSequence()
            .filter { it.packageName != own }
            .filter { p -> p.requestedPermissions?.contains(android.Manifest.permission.INTERNET) == true }
            .mapNotNull { p ->
                val ai = p.applicationInfo ?: return@mapNotNull null
                @Suppress("DEPRECATION")
                val isGame = (Build.VERSION.SDK_INT >= 26 && ai.category == ApplicationInfo.CATEGORY_GAME) ||
                    (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0
                App(
                    AppFacts(
                        packageName = p.packageName,
                        label = ai.loadLabel(pm).toString(),
                        isGameCategory = isGame,
                        isBrowser = p.packageName in browsers,
                    ),
                    isSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0 && (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0,
                )
            }
            .sortedBy { it.label.lowercase() }
            .toList()
    }

    /** Packages selected by preset ids (games, discord, ...), among installed apps. */
    suspend fun expandPresets(ids: Set<String>): Set<String> {
        if (ids.isEmpty()) return emptySet()
        val facts = apps().map { it.facts }
        return ids.mapNotNull { AppPreset.fromId(it) }.flatMap { AppPresetMatcher.select(it, facts) }.toSet()
    }

    fun isInstalled(pkg: String): Boolean = runCatching {
        context.packageManager.getApplicationInfo(pkg, 0); true
    }.getOrDefault(false)

    fun icon(pkg: String) = runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull()

    private val icons = android.util.LruCache<String, android.graphics.Bitmap>(256)

    /** App icon as a small bitmap, cached: lists scroll without decoding icons again. */
    suspend fun iconBitmap(pkg: String, sizePx: Int): android.graphics.Bitmap? = withContext(Dispatchers.IO) {
        val key = "$pkg@$sizePx"
        icons.get(key) ?: runCatching { icon(pkg)?.toBitmap(sizePx, sizePx) }.getOrNull()?.also { icons.put(key, it) }
    }

    /** Label of an installed app, from the cached list when it is loaded. */
    fun label(pkg: String): String? = cache?.firstOrNull { it.packageName == pkg }?.label
        ?: runCatching { context.packageManager.getApplicationInfo(pkg, 0).loadLabel(context.packageManager).toString() }.getOrNull()
}
