package io.github.rgoogoonani.wgclient.data

import android.content.Context
import android.net.Uri
import io.github.rgoogoonani.wgclient.core.config.Protocol
import io.github.rgoogoonani.wgclient.core.importer.ImportedConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Backup file: configs (with keys), subscriptions and settings. Configs that
 * come from a subscription are not stored; the subscription brings them back.
 */
@Serializable
data class BackupFile(
    /** Required, so that any other JSON file is rejected. */
    val format: String,
    val version: Int = 1,
    val created: Long = 0,
    val configs: List<BackupConfig> = emptyList(),
    val subscriptions: List<BackupSubscription> = emptyList(),
    val settings: BackupSettings? = null,
) {
    companion object {
        /** Kept from the app's first name, so older backups still restore. */
        const val FORMAT = "wg-client-backup"
    }
}

@Serializable
data class BackupConfig(
    val name: String,
    val protocol: String,
    val body: String,
    val username: String? = null,
    val password: String? = null,
    val favorite: Boolean = false,
    val capBytes: Long? = null,
)

@Serializable
data class BackupSubscription(val name: String, val url: String)

@Serializable
data class BackupSettings(
    val mode: String? = null,
    val splitMode: String? = null,
    val splitApps: Set<String> = emptySet(),
    val splitPresets: Set<String> = emptySet(),
    val iranDirect: Boolean = true,
    val bypassLan: Boolean = true,
    val customDns: List<String> = emptyList(),
    val autoReconnect: Boolean = true,
    val failover: Boolean = true,
    val smartConnect: Boolean = true,
    /** Null in backups made before it was stored. */
    val connectOnBoot: Boolean? = null,
    val gameId: String? = null,
    val gameRegionId: String? = null,
    val gameApps: Set<String> = emptySet(),
    val gamingDiscord: Boolean = true,
    val theme: String? = null,
    val capAlerts: Boolean = true,
    val autoUpdateData: Boolean = true,
    val autoUpdateCheck: Boolean = true,
)

class BackupManager(
    private val context: Context,
    private val configs: ConfigStore,
    private val settings: SettingsStore,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    suspend fun export(uri: Uri) = withContext(Dispatchers.IO) {
        val s = settings.current()
        val file = BackupFile(
            format = BackupFile.FORMAT,
            created = System.currentTimeMillis(),
            configs = configs.list().filter { it.subscriptionId == null }.map {
                BackupConfig(it.name, it.protocol.id, it.body, it.username, it.password, it.favorite, it.capBytes)
            },
            subscriptions = configs.listSubscriptions().map { BackupSubscription(it.name, it.url) },
            settings = BackupSettings(
                mode = s.mode.name, splitMode = s.splitMode.name, splitApps = s.splitApps, splitPresets = s.splitPresets,
                iranDirect = s.iranDirect, bypassLan = s.bypassLan, customDns = s.customDns,
                autoReconnect = s.autoReconnect, failover = s.failover, smartConnect = s.smartConnect,
                connectOnBoot = s.connectOnBoot,
                gameId = s.gameId, gameRegionId = s.gameRegionId, gameApps = s.gameApps, gamingDiscord = s.gamingDiscord,
                theme = s.theme.name, capAlerts = s.capAlerts, autoUpdateData = s.autoUpdateData, autoUpdateCheck = s.autoUpdateCheck,
            ),
        )
        val out = context.contentResolver.openOutputStream(uri, "wt") ?: error("cannot write")
        out.use { it.write(json.encodeToString(BackupFile.serializer(), file).toByteArray()) }
    }

    /** Parses a backup; null when the file is not one. */
    fun parse(text: String): BackupFile? = runCatching { json.decodeFromString(BackupFile.serializer(), text) }
        .getOrNull()?.takeIf { it.format == BackupFile.FORMAT }

    /** Restores configs that are not already present (same text), subscriptions and settings. Returns configs added. */
    suspend fun restore(uri: Uri): Int? = withContext(Dispatchers.IO) {
        val text = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_BYTES) return@withContext null
            }
            out.toString(Charsets.UTF_8.name())
        } ?: return@withContext null
        val file = parse(text) ?: return@withContext null
        val existing = configs.list().map { it.body.trim() }.toHashSet()
        val fresh = file.configs.filter { it.body.trim() !in existing && Protocol.entries.any { p -> p.id == it.protocol } }
        val ids = configs.addAll(fresh.map { c ->
            ImportedConfig(c.name, Protocol.entries.first { it.id == c.protocol }, c.body, "backup", username = c.username, password = c.password)
        })
        ids.zip(fresh).forEach { (id, c) ->
            if (c.favorite || c.capBytes != null) configs.get(id)?.let { configs.update(it.copy(favorite = c.favorite, capBytes = c.capBytes)) }
        }
        file.subscriptions.forEach { configs.addSubscription(it.name, it.url) }
        file.settings?.let { b ->
            settings.update { s ->
                s.copy(
                    mode = b.mode?.let { runCatching { UsageMode.valueOf(it) }.getOrNull() } ?: s.mode,
                    splitMode = b.splitMode?.let { runCatching { SplitMode.valueOf(it) }.getOrNull() } ?: s.splitMode,
                    splitApps = b.splitApps, splitPresets = b.splitPresets, iranDirect = b.iranDirect, bypassLan = b.bypassLan,
                    customDns = b.customDns, autoReconnect = b.autoReconnect, failover = b.failover, smartConnect = b.smartConnect,
                    connectOnBoot = b.connectOnBoot ?: s.connectOnBoot,
                    gameId = b.gameId, gameRegionId = b.gameRegionId, gameApps = b.gameApps, gamingDiscord = b.gamingDiscord,
                    theme = b.theme?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: s.theme,
                    capAlerts = b.capAlerts, autoUpdateData = b.autoUpdateData, autoUpdateCheck = b.autoUpdateCheck,
                )
            }
        }
        ids.size
    }

    private companion object {
        const val MAX_BYTES = 20 * 1024 * 1024
    }
}
