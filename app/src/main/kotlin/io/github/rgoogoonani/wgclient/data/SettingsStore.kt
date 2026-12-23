package io.github.rgoogoonani.wgclient.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Everyday: whole phone through the VPN, Iranian sites direct. Gaming: only the game (and Discord). */
enum class UsageMode { EVERYDAY, GAMING }

enum class SplitMode { ALL, ONLY_SELECTED, EXCEPT_SELECTED }

enum class ThemeMode { SYSTEM, DARK, LIGHT }

data class AppSettings(
    val selectedConfigId: Long? = null,
    val mode: UsageMode = UsageMode.EVERYDAY,
    val splitMode: SplitMode = SplitMode.ALL,
    val splitApps: Set<String> = emptySet(),
    val splitPresets: Set<String> = emptySet(),
    val iranDirect: Boolean = true,
    val bypassLan: Boolean = true,
    val customDns: List<String> = emptyList(),
    val autoReconnect: Boolean = true,
    val failover: Boolean = true,
    val smartConnect: Boolean = true,
    val gameId: String? = null,
    val gameRegionId: String? = null,
    /** Apps the user picked for Gaming mode; empty means every installed game. */
    val gameApps: Set<String> = emptySet(),
    val gamingDiscord: Boolean = true,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val capAlerts: Boolean = true,
    val autoUpdateData: Boolean = true,
    val autoUpdateCheck: Boolean = true,
    val connectOnBoot: Boolean = false,
    val onboardingDone: Boolean = false,
    /** Config that was connected when the app/phone stopped; used by always-on and boot. */
    val lastConnectedConfigId: Long? = null,
)

private val Context.dataStore by preferencesDataStore("settings")

class SettingsStore(private val context: Context) {
    private object K {
        val selected = longPreferencesKey("selected_config")
        val mode = stringPreferencesKey("mode")
        val splitMode = stringPreferencesKey("split_mode")
        val splitApps = stringSetPreferencesKey("split_apps")
        val splitPresets = stringSetPreferencesKey("split_presets")
        val iranDirect = booleanPreferencesKey("iran_direct")
        val bypassLan = booleanPreferencesKey("bypass_lan")
        val customDns = stringPreferencesKey("custom_dns")
        val autoReconnect = booleanPreferencesKey("auto_reconnect")
        val failover = booleanPreferencesKey("failover")
        val smartConnect = booleanPreferencesKey("smart_connect")
        val gameId = stringPreferencesKey("game_id")
        val gameRegion = stringPreferencesKey("game_region")
        val gameApps = stringSetPreferencesKey("game_apps")
        val gamingDiscord = booleanPreferencesKey("gaming_discord")
        val theme = stringPreferencesKey("theme")
        val capAlerts = booleanPreferencesKey("cap_alerts")
        val autoUpdateData = booleanPreferencesKey("auto_update_data")
        val autoUpdateCheck = booleanPreferencesKey("auto_update_check")
        val connectOnBoot = booleanPreferencesKey("connect_on_boot")
        val onboardingDone = booleanPreferencesKey("onboarding_done")
        val lastConnected = longPreferencesKey("last_connected")
    }

    val flow: Flow<AppSettings> = context.dataStore.data.map(::read)

    suspend fun current(): AppSettings = flow.first()

    suspend fun update(f: (AppSettings) -> AppSettings) {
        context.dataStore.edit { p ->
            val s = f(read(p))
            fun <T> set(k: Preferences.Key<T>, v: T?) = if (v == null) p.remove(k) else p[k] = v
            set(K.selected, s.selectedConfigId)
            p[K.mode] = s.mode.name
            p[K.splitMode] = s.splitMode.name
            p[K.splitApps] = s.splitApps
            p[K.splitPresets] = s.splitPresets
            p[K.iranDirect] = s.iranDirect
            p[K.bypassLan] = s.bypassLan
            p[K.customDns] = s.customDns.joinToString(",")
            p[K.autoReconnect] = s.autoReconnect
            p[K.failover] = s.failover
            p[K.smartConnect] = s.smartConnect
            set(K.gameId, s.gameId)
            set(K.gameRegion, s.gameRegionId)
            p[K.gameApps] = s.gameApps
            p[K.gamingDiscord] = s.gamingDiscord
            p[K.theme] = s.theme.name
            p[K.capAlerts] = s.capAlerts
            p[K.autoUpdateData] = s.autoUpdateData
            p[K.autoUpdateCheck] = s.autoUpdateCheck
            p[K.connectOnBoot] = s.connectOnBoot
            p[K.onboardingDone] = s.onboardingDone
            set(K.lastConnected, s.lastConnectedConfigId)
        }
    }

    private fun read(p: Preferences): AppSettings {
        val d = AppSettings()
        return AppSettings(
            selectedConfigId = p[K.selected],
            mode = p[K.mode]?.let { runCatching { UsageMode.valueOf(it) }.getOrNull() } ?: d.mode,
            splitMode = p[K.splitMode]?.let { runCatching { SplitMode.valueOf(it) }.getOrNull() } ?: d.splitMode,
            splitApps = p[K.splitApps] ?: d.splitApps,
            splitPresets = p[K.splitPresets] ?: d.splitPresets,
            iranDirect = p[K.iranDirect] ?: d.iranDirect,
            bypassLan = p[K.bypassLan] ?: d.bypassLan,
            customDns = p[K.customDns]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: d.customDns,
            autoReconnect = p[K.autoReconnect] ?: d.autoReconnect,
            failover = p[K.failover] ?: d.failover,
            smartConnect = p[K.smartConnect] ?: d.smartConnect,
            gameId = p[K.gameId],
            gameRegionId = p[K.gameRegion],
            gameApps = p[K.gameApps] ?: d.gameApps,
            gamingDiscord = p[K.gamingDiscord] ?: d.gamingDiscord,
            theme = p[K.theme]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: d.theme,
            capAlerts = p[K.capAlerts] ?: d.capAlerts,
            autoUpdateData = p[K.autoUpdateData] ?: d.autoUpdateData,
            autoUpdateCheck = p[K.autoUpdateCheck] ?: d.autoUpdateCheck,
            connectOnBoot = p[K.connectOnBoot] ?: d.connectOnBoot,
            onboardingDone = p[K.onboardingDone] ?: d.onboardingDone,
            lastConnectedConfigId = p[K.lastConnected],
        )
    }
}
