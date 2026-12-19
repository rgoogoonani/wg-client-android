package io.github.rgoogoonani.wgclient.data

import android.content.Context
import io.github.rgoogoonani.wgclient.core.games.GameServerList
import io.github.rgoogoonani.wgclient.core.games.GameServers
import io.github.rgoogoonani.wgclient.core.net.IpNetwork
import io.github.rgoogoonani.wgclient.core.net.IranRanges
import io.github.rgoogoonani.wgclient.util.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * game-servers.json and iran-ips.txt, shared with the Windows client: the
 * copy bundled in the APK, replaced by a newer download when one parses.
 */
class SharedData(private val context: Context) {
    private val dir = File(context.filesDir, "data").apply { mkdirs() }
    private val gamesFile = File(dir, "game-servers.json")
    private val iranFile = File(dir, "iran-ips.txt")

    private val _games = MutableStateFlow(loadGames())
    val games: StateFlow<GameServerList> = _games.asStateFlow()

    @Volatile
    private var iranCache: List<IpNetwork>? = null

    /** Iranian ranges, parsed once (about 2300 networks). */
    fun iranRanges(): List<IpNetwork> = iranCache ?: synchronized(this) {
        iranCache ?: (readIfValid(iranFile) ?: IranRanges.parse(asset("iran-ips.txt"))).also { iranCache = it }
    }

    private fun readIfValid(f: File): List<IpNetwork>? =
        runCatching { IranRanges.parse(f.readText()) }.getOrNull()?.takeIf { IranRanges.looksValid(it) }

    private fun asset(name: String) = context.assets.open(name).bufferedReader().use { it.readText() }

    private fun loadGames(): GameServerList {
        val bundled = GameServers.parse(asset("game-servers.json")) ?: error("bundled game-servers.json is broken")
        val saved = runCatching { GameServers.parse(gamesFile.readText()) }.getOrNull()
        return GameServers.newer(bundled, saved) ?: bundled
    }

    /** Downloads both files; keeps the current copies on any failure. */
    suspend fun refresh(): Boolean = withContext(Dispatchers.IO) {
        var ok = true
        runCatching { Http.getText(GameServers.URL) }.onSuccess { text ->
            val parsed = GameServers.parse(text)
            if (parsed != null && GameServers.newer(_games.value, parsed) === parsed) {
                gamesFile.writeText(text)
                _games.value = parsed
            }
        }.onFailure { ok = false }
        runCatching { Http.getText(IranRanges.URL) }.onSuccess { text ->
            val nets = IranRanges.parse(text)
            if (IranRanges.looksValid(nets)) {
                iranFile.writeText(text)
                iranCache = nets
            }
        }.onFailure { ok = false }
        ok
    }

    /** Valve SDR regions for CS2-style games, cached for a day. */
    suspend fun valveSdr(appid: Int): String? = withContext(Dispatchers.IO) {
        val f = File(dir, "sdr-$appid.json")
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < 86_400_000) return@withContext f.readText()
        runCatching { Http.getText(GameServers.valveSdrUrl(appid)) }.getOrNull()
            ?.takeIf { GameServers.regionsFromValveSdr(it).isNotEmpty() }
            ?.also { f.writeText(it) }
            ?: f.takeIf { it.exists() }?.readText()
    }
}
