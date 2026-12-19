package io.github.rgoogoonani.wgclient.core.games

import io.github.rgoogoonani.wgclient.core.engine.MeasureTarget
import io.github.rgoogoonani.wgclient.core.engine.TargetResult
import io.github.rgoogoonani.wgclient.core.quality.Quality
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** game-servers.json, schema v1 (shared with the Windows client, see wg-client README). */
@Serializable
data class GameServerList(val version: Int, val updated: String = "", val games: List<Game> = emptyList()) {
    fun forPlatform(platform: String): List<Game> = games.filter { platform in it.platforms }
    fun game(id: String): Game? = games.firstOrNull { it.id == id }
}

@Serializable
data class Names(val en: String, val fa: String? = null) {
    fun pick(language: String): String = if (language == "fa" && !fa.isNullOrBlank()) fa else en
}

@Serializable
data class Processes(val android: List<String> = emptyList(), val windows: List<String> = emptyList())

@Serializable
data class DynamicSource(val type: String, val appid: Int? = null)

@Serializable
data class Game(
    val id: String,
    val name: Names,
    val platforms: List<String> = emptyList(),
    val icon: String? = null,
    val processes: Processes? = null,
    val dynamic: DynamicSource? = null,
    val regions: List<GameRegion> = emptyList(),
) {
    val androidPackages: List<String> get() = processes?.android.orEmpty()
    val isValveSdr: Boolean get() = dynamic?.type == "valve-sdr" && dynamic.appid != null
}

@Serializable
data class GameRegion(val id: String, val name: Names, val targets: List<GameTarget> = emptyList())

@Serializable
data class GameTarget(
    val host: String,
    val tcpPorts: List<Int> = emptyList(),
    val icmp: Boolean = false,
    val udpEcho: Int = 0,
    val note: String = "approx",
) {
    fun toMeasure() = MeasureTarget(host = host, tcpPorts = tcpPorts, icmp = icmp, udpEcho = udpEcho)
}

object GameServers {
    const val SUPPORTED_VERSION = 1
    const val URL = "https://raw.githubusercontent.com/rgoogoonani/wg-client/HEAD/game-servers.json"

    private val json = Json { ignoreUnknownKeys = true; isLenient = false }

    /** Parses and sanity-checks a list; null when unusable (then keep the bundled copy). */
    fun parse(text: String): GameServerList? {
        val list = try {
            json.decodeFromString(GameServerList.serializer(), text)
        } catch (e: Exception) {
            return null
        }
        if (list.version !in 1..SUPPORTED_VERSION) return null
        val games = list.games.mapNotNull { game -> clean(game) }
        return if (games.isEmpty()) null else list.copy(games = games)
    }

    private fun usable(t: GameTarget): Boolean =
        t.host.isNotBlank() && (t.icmp || t.udpEcho in 1..65535 || t.tcpPorts.any { it in 1..65535 })

    /** Drops targets nothing can measure and regions left empty. */
    private fun clean(game: Game): Game? {
        val regions = game.regions
            .map { r -> r.copy(targets = r.targets.filter(::usable)) }
            .filter { r -> r.targets.isNotEmpty() }
        return if (regions.isEmpty() && !game.isValveSdr) null else game.copy(regions = regions)
    }

    /** Newer wins; equal dates keep the current list. */
    fun newer(current: GameServerList?, candidate: GameServerList?): GameServerList? = when {
        candidate == null -> current
        current == null -> candidate
        candidate.updated > current.updated -> candidate
        else -> current
    }

    fun valveSdrUrl(appid: Int) = "https://api.steampowered.com/ISteamApps/GetSDRConfig/v1/?appid=$appid"

    private val SDR_FA = mapOf(
        "ams" to "آمستردام", "fra" to "فرانکفورت", "sto" to "استکهلم", "sto2" to "استکهلم ۲", "vie" to "وین",
        "waw" to "ورشو", "lhr" to "لندن", "par" to "پاریس", "mad" to "مادرید", "hel" to "هلسینکی",
        "dxb" to "دبی", "bom" to "بمبئی", "bom2" to "بمبئی ۲", "maa" to "چنای", "maa2" to "چنای ۲",
        "sgp" to "سنگاپور", "hkg" to "هنگ‌کنگ", "tyo" to "توکیو", "tyo2" to "توکیو ۲", "seo" to "سئول",
        "iad" to "واشنگتن", "atl" to "آتلانتا", "ord" to "شیکاگو", "dfw" to "دالاس", "lax" to "لس‌آنجلس",
        "sea" to "سیاتل", "gru" to "سائوپائولو", "scl" to "سانتیاگو", "lim" to "لیما", "eze" to "بوینس‌آیرس",
        "jnb" to "ژوهانسبورگ", "syd" to "سیدنی",
    )

    /**
     * Builds regions from Steam's GetSDRConfig answer: one region per point
     * of presence that has relays, pinged (ICMP) at up to two relays.
     */
    fun regionsFromValveSdr(text: String): List<GameRegion> = runCatching {
        val pops = Json.parseToJsonElement(text).jsonObject["pops"]?.jsonObject ?: return emptyList()
        pops.mapNotNull { (code, el) ->
            val pop = el.jsonObject
            val relays = pop["relays"]?.jsonArray.orEmpty().mapNotNull { r ->
                r.jsonObject["ipv4"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            }
            if (relays.isEmpty()) return@mapNotNull null
            val desc = pop["desc"]?.jsonPrimitive?.content ?: code
            GameRegion(
                id = "sdr-$code",
                name = Names(en = desc, fa = SDR_FA[code] ?: desc),
                targets = relays.take(2).map { GameTarget(host = it, icmp = true, note = "official") },
            )
        }.sortedBy { it.name.en }
    }.getOrDefault(emptyList())

    /** SDR config revision, to skip reparsing an unchanged answer. */
    fun valveSdrRevision(text: String): Int? = runCatching {
        Json.parseToJsonElement(text).jsonObject["revision"]?.jsonPrimitive?.intOrNull
    }.getOrNull()
}

/** One region's measured outcome: the best target wins. */
data class RegionResult(val region: GameRegion, val targets: List<TargetResult>) {
    val best: TargetResult? = targets.filter { it.reachable }.minWithOrNull(
        compareBy<TargetResult> { it.scoreMs }.thenBy { it.chosen?.jitterMs ?: 0.0 }.thenBy { it.chosen?.lossPct ?: 0.0 }
    )
    val medianMs: Double get() = best?.scoreMs ?: -1.0
    val jitterMs: Double get() = best?.chosen?.jitterMs ?: 0.0
    val lossPct: Double get() = best?.chosen?.lossPct ?: 100.0
    val reachable: Boolean get() = best != null

    /** Smart score (lower is better), +infinity when unreachable. */
    val score: Double get() = if (reachable) Quality.score(medianMs, jitterMs, lossPct) else Double.POSITIVE_INFINITY
    val grade get() = Quality.grade(medianMs, jitterMs, lossPct)

    companion object {
        /** Splits a flat result list (targets of several regions in order) back into regions. */
        fun split(regions: List<GameRegion>, results: List<TargetResult>): List<RegionResult> {
            var i = 0
            return regions.map { r ->
                val slice = results.subList(minOf(i, results.size), minOf(i + r.targets.size, results.size))
                i += r.targets.size
                RegionResult(r, slice)
            }
        }
    }
}

/** A config's result for the chosen game region, for ranking. */
data class ConfigGameResult<K>(val config: K, val result: RegionResult?, val error: String? = null) {
    val score: Double get() = result?.score ?: Double.POSITIVE_INFINITY
}

object Ranking {
    /** Lowest smart score first; ties by jitter then loss; unreachable last. */
    fun <K> rank(results: List<ConfigGameResult<K>>): List<ConfigGameResult<K>> = results.sortedWith(
        compareBy<ConfigGameResult<K>> { it.score }
            .thenBy { it.result?.jitterMs ?: Double.MAX_VALUE }
            .thenBy { it.result?.lossPct ?: Double.MAX_VALUE }
    )
}
