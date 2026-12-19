package io.github.rgoogoonani.wgclient.vpn

import io.github.rgoogoonani.wgclient.AppGraph
import io.github.rgoogoonani.wgclient.core.apps.AppPreset
import io.github.rgoogoonani.wgclient.core.apps.AppPresetMatcher
import io.github.rgoogoonani.wgclient.core.games.Game
import io.github.rgoogoonani.wgclient.core.games.GameServerList
import io.github.rgoogoonani.wgclient.data.AppSettings

/** Which apps go through the VPN in Gaming mode, and what to call them. */
object GamingApps {
    /**
     * The apps the user picked, if any is still installed; else the catalog
     * game's packages; else every installed game. Discord joins when asked.
     */
    suspend fun choose(
        picked: Set<String>,
        catalogPackages: List<String>,
        installedGames: suspend () -> Set<String>,
        isInstalled: (String) -> Boolean,
        withDiscord: Boolean,
    ): Set<String> {
        val apps = picked.filter(isInstalled).ifEmpty { catalogPackages.filter(isInstalled) }.toMutableSet()
            .ifEmpty { installedGames().toMutableSet() }
        if (apps.isNotEmpty() && withDiscord) apps += AppPresetMatcher.DISCORD.filter(isInstalled)
        return apps
    }

    /** The catalog game an installed package belongs to (for ping tests). */
    fun catalogGame(list: GameServerList, pkg: String): Game? = list.games.firstOrNull { pkg in it.androidPackages }

    suspend fun resolve(graph: AppGraph, s: AppSettings): Set<String> {
        val game = s.gameId?.let { graph.sharedData.games.value.game(it) }
        return choose(
            picked = s.gameApps,
            catalogPackages = game?.androidPackages.orEmpty(),
            installedGames = { graph.apps.expandPresets(setOf(AppPreset.GAMES.id)) },
            isInstalled = graph.apps::isInstalled,
            withDiscord = s.gamingDiscord,
        )
    }

    /** Name for the status line: the picked app's catalog name, else its label, else the catalog game. */
    fun label(graph: AppGraph, s: AppSettings, language: String): String? {
        val list = graph.sharedData.games.value
        val first = s.gameApps.firstOrNull { graph.apps.isInstalled(it) }
        if (first != null) {
            return catalogGame(list, first)?.name?.pick(language) ?: graph.apps.label(first)
        }
        return s.gameId?.let { list.game(it)?.name?.pick(language) }
    }
}
