package io.github.rgoogoonani.wgclient.core.quality

import kotlin.math.abs
import kotlin.math.sqrt

/** Five color bands, best first. Colors are shared with the Windows client. */
enum class Band(val argb: Long) {
    GREEN(0xFF34D399),
    LIME(0xFFA3E635),
    YELLOW(0xFFFACC15),
    ORANGE(0xFFFB923C),
    RED(0xFFF87171),
}

/**
 * A five-step scale: green when below [green] (or equal to it if [greenInclusive]),
 * lime below [lime], yellow below [yellow], orange up to and including [orange], else red.
 */
data class Scale(
    val green: Double,
    val lime: Double,
    val yellow: Double,
    val orange: Double,
    val greenInclusive: Boolean = false,
) {
    fun band(value: Double): Band = when {
        value.isNaN() -> Band.RED
        value < green || (greenInclusive && value <= green) -> Band.GREEN
        value < lime -> Band.LIME
        value < yellow -> Band.YELLOW
        value <= orange -> Band.ORANGE
        else -> Band.RED
    }

    companion object {
        /** The user's own scale for hops inside Iran (router, ISP, Iranian relay). */
        val LOCAL_PING = Scale(10.0, 20.0, 30.0, 40.0)

        /** Hops abroad (internet via the VPN, game servers). */
        val REMOTE_PING = Scale(60.0, 100.0, 150.0, 200.0)
        val JITTER = Scale(2.0, 5.0, 10.0, 20.0)
        val LOSS = Scale(0.0, 1.0, 3.0, 5.0, greenInclusive = true)
    }
}

/** Ping, jitter and loss of one hop, colored with the right scale. */
data class HopQuality(val pingMs: Double, val jitterMs: Double, val lossPct: Double, val remote: Boolean) {
    val pingBand: Band get() = (if (remote) Scale.REMOTE_PING else Scale.LOCAL_PING).band(pingMs)
    val jitterBand: Band get() = Scale.JITTER.band(jitterMs)
    val lossBand: Band get() = Scale.LOSS.band(lossPct)

    /** The hop's color is the worst of the three. */
    val band: Band get() = maxOf(pingBand, jitterBand, lossBand)
}

/** Overall connection grade used by smart connect and the config list. */
enum class Grade { EXCELLENT, GOOD, FAIR, POOR }

object Quality {
    /** Lower is better; unreachable configs should be sorted after any score. */
    fun score(medianMs: Double, jitterMs: Double, lossPct: Double): Double = medianMs + 2 * jitterMs + 10 * lossPct

    fun grade(medianMs: Double, jitterMs: Double, lossPct: Double): Grade {
        if (medianMs < 0 || lossPct >= 20) return Grade.POOR
        val base = when {
            medianMs < 60 && lossPct == 0.0 && jitterMs < 10 -> Grade.EXCELLENT
            medianMs < 120 -> Grade.GOOD
            medianMs < 200 -> Grade.FAIR
            else -> Grade.POOR
        }
        return if (lossPct > 5) Grade.entries[minOf(base.ordinal + 1, Grade.POOR.ordinal)] else base
    }
}

/** Summary of a rolling window of round-trip samples. */
data class WindowStats(
    val sent: Int,
    val received: Int,
    val lossPct: Double,
    val lastMs: Double?,
    val minMs: Double,
    val medianMs: Double,
    val avgMs: Double,
    val maxMs: Double,
    val jitterMs: Double,
    val stdDevMs: Double,
    /** Max minus min: how much the ping swings. */
    val fluctuationMs: Double,
    /** Samples above twice the median. */
    val spikes: Int,
) {
    fun hop(remote: Boolean) = HopQuality(medianMs, jitterMs, lossPct, remote)

    companion object {
        val EMPTY = WindowStats(0, 0, 0.0, null, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0)
    }
}

/**
 * Fixed-size window of samples (live monitor: one per second, 60 kept).
 * A null sample is a lost one.
 */
class RollingWindow(private val capacity: Int = 60) {
    private val samples = ArrayDeque<Double?>(capacity)

    init {
        require(capacity > 0)
    }

    @Synchronized
    fun add(rttMs: Double?) {
        if (samples.size == capacity) samples.removeFirst()
        samples.addLast(rttMs?.takeIf { it >= 0 })
    }

    @Synchronized
    fun clear() = samples.clear()

    @Synchronized
    fun values(): List<Double?> = samples.toList()

    fun stats(): WindowStats = summarize(values())

    companion object {
        fun summarize(all: List<Double?>): WindowStats {
            if (all.isEmpty()) return WindowStats.EMPTY
            val got = all.filterNotNull()
            val loss = 100.0 * (all.size - got.size) / all.size
            if (got.isEmpty()) return WindowStats.EMPTY.copy(sent = all.size, lossPct = loss)
            val sorted = got.sorted()
            val median = if (sorted.size % 2 == 1) sorted[sorted.size / 2]
            else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2
            val avg = got.average()
            val jitter = if (got.size > 1) got.zipWithNext { a, b -> abs(b - a) }.average() else 0.0
            val sd = sqrt(got.sumOf { (it - avg) * (it - avg) } / got.size)
            return WindowStats(
                sent = all.size,
                received = got.size,
                lossPct = round1(loss),
                lastMs = all.last(),
                minMs = sorted.first(),
                medianMs = round1(median),
                avgMs = round1(avg),
                maxMs = sorted.last(),
                jitterMs = round1(jitter),
                stdDevMs = round1(sd),
                fluctuationMs = round1(sorted.last() - sorted.first()),
                spikes = got.count { it > 2 * median },
            )
        }

        private fun round1(v: Double) = Math.round(v * 10) / 10.0
    }
}

/** The hops of the line monitor, closest first. GAME is the chosen game server through the VPN. */
enum class Hop { ROUTER, IRAN, VPN_SERVER, VIA_VPN, GAME }

/** Plain-language verdict shown above the path view. */
enum class Diagnosis {
    MEASURING,
    ALL_GOOD,
    NO_NETWORK,
    WEAK_WIFI,
    ISP_PROBLEM,
    SERVER_UNREACHABLE,
    SERVER_ROUTE,
    SERVER_UPLINK,
    GAME_ROUTE,
    UNSTABLE,
}

object Diagnoser {
    private const val MIN_SAMPLES = 5

    /**
     * [hops] maps each measured hop to its window stats and whether it uses the
     * remote scale. A hop that is not measured (e.g. no router on mobile data,
     * VIA_VPN while disconnected) is simply absent.
     */
    fun diagnose(hops: Map<Hop, Pair<WindowStats, Boolean>>, onWifi: Boolean): Diagnosis {
        if (hops.values.all { it.first.sent < MIN_SAMPLES }) return Diagnosis.MEASURING
        fun dead(h: Hop) = hops[h]?.let { it.first.sent >= MIN_SAMPLES && it.first.received == 0 } ?: false
        fun bad(h: Hop) = hops[h]?.let { (s, remote) ->
            s.sent >= MIN_SAMPLES && s.received > 0 && s.hop(remote).band >= Band.ORANGE
        } ?: false
        fun shaky(h: Hop) = hops[h]?.let { (s, _) ->
            s.received >= MIN_SAMPLES && (s.spikes * 10 >= s.received || Scale.JITTER.band(s.jitterMs) >= Band.ORANGE)
        } ?: false

        return when {
            dead(Hop.ROUTER) || (dead(Hop.IRAN) && !hops.containsKey(Hop.ROUTER)) -> Diagnosis.NO_NETWORK
            onWifi && bad(Hop.ROUTER) -> Diagnosis.WEAK_WIFI
            dead(Hop.IRAN) || bad(Hop.IRAN) -> Diagnosis.ISP_PROBLEM
            dead(Hop.VPN_SERVER) && !hops.containsKey(Hop.VIA_VPN) -> Diagnosis.SERVER_UNREACHABLE
            bad(Hop.VPN_SERVER) -> Diagnosis.SERVER_ROUTE
            dead(Hop.VIA_VPN) || bad(Hop.VIA_VPN) -> Diagnosis.SERVER_UPLINK
            dead(Hop.GAME) || bad(Hop.GAME) -> Diagnosis.GAME_ROUTE
            Hop.entries.any { shaky(it) } -> Diagnosis.UNSTABLE
            else -> Diagnosis.ALL_GOOD
        }
    }
}
