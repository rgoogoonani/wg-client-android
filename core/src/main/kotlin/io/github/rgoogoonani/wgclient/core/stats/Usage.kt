package io.github.rgoogoonani.wgclient.core.stats

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Turns cumulative engine counters into deltas. Engines reset their counters
 * when a tunnel is recreated, so a value smaller than the previous one is
 * treated as a fresh start instead of a negative delta.
 */
class CounterTracker {
    private var lastRx = -1L
    private var lastTx = -1L

    data class Delta(val rx: Long, val tx: Long) {
        val isZero: Boolean get() = rx == 0L && tx == 0L
    }

    fun update(rx: Long, tx: Long): Delta {
        val dRx = when {
            lastRx < 0 -> rx
            rx >= lastRx -> rx - lastRx
            else -> rx
        }
        val dTx = when {
            lastTx < 0 -> tx
            tx >= lastTx -> tx - lastTx
            else -> tx
        }
        lastRx = rx
        lastTx = tx
        return Delta(maxOf(0, dRx), maxOf(0, dTx))
    }

    fun reset() {
        lastRx = -1; lastTx = -1
    }
}

/** Bucket helpers shared by the usage database and charts. */
object UsageBuckets {
    /** Fine grained bucket size. 5 minutes keeps every time zone (incl. +3:30, +5:45) exact. */
    const val BUCKET_MILLIS = 5 * 60 * 1000L

    fun bucketStart(epochMillis: Long): Long = Math.floorDiv(epochMillis, BUCKET_MILLIS) * BUCKET_MILLIS

    /** Local calendar day as yyyymmdd integer, e.g. 20261218. */
    fun dayKey(epochMillis: Long, zone: ZoneId): Int {
        val d = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()
        return d.year * 10000 + d.monthValue * 100 + d.dayOfMonth
    }

    fun dayKey(date: LocalDate): Int = date.year * 10000 + date.monthValue * 100 + date.dayOfMonth

    fun dayFromKey(key: Int): LocalDate = LocalDate.of(key / 10000, (key / 100) % 100, key % 100)

    fun startOfDayMillis(date: LocalDate, zone: ZoneId): Long = date.atStartOfDay(zone).toInstant().toEpochMilli()

    /**
     * Fills gaps so charts show zero bars for days without traffic.
     * [data] maps dayKey -> value.
     */
    fun denseDays(data: Map<Int, Pair<Long, Long>>, from: LocalDate, to: LocalDate): List<Triple<LocalDate, Long, Long>> {
        val out = ArrayList<Triple<LocalDate, Long, Long>>()
        var d = from
        while (!d.isAfter(to)) {
            val v = data[dayKey(d)]
            out += Triple(d, v?.first ?: 0L, v?.second ?: 0L)
            d = d.plusDays(1)
        }
        return out
    }
}

/** Human readable sizes. The unit is returned separately so the UI can localize it. */
object ByteFormat {
    enum class Unit { B, KB, MB, GB, TB }

    data class Value(val amount: Double, val unit: Unit) {
        /** Number with sensible precision: 0 decimals for B/KB, else up to 2. */
        fun amountText(locale: java.util.Locale = java.util.Locale.US): String {
            val nf = java.text.NumberFormat.getNumberInstance(locale)
            nf.maximumFractionDigits = when {
                unit == Unit.B || unit == Unit.KB -> 0
                amount >= 100 -> 0
                amount >= 10 -> 1
                else -> 2
            }
            nf.minimumFractionDigits = 0
            return nf.format(amount)
        }
    }

    fun of(bytes: Long): Value {
        val b = bytes.coerceAtLeast(0).toDouble()
        return when {
            b < 1024 -> Value(b, Unit.B)
            b < 1024.0 * 1024 -> Value(b / 1024, Unit.KB)
            b < 1024.0 * 1024 * 1024 -> Value(b / (1024 * 1024), Unit.MB)
            b < 1024.0 * 1024 * 1024 * 1024 -> Value(b / (1024.0 * 1024 * 1024), Unit.GB)
            else -> Value(b / (1024.0 * 1024 * 1024 * 1024), Unit.TB)
        }
    }

    fun format(bytes: Long, locale: java.util.Locale = java.util.Locale.US): String {
        val v = of(bytes)
        return v.amountText(locale) + " " + v.unit.name
    }
}

/**
 * Smooths per-second throughput for the live speed display: an exponential
 * moving average that reacts quickly to changes but does not flicker.
 */
class SpeedMeter(private val alpha: Double = 0.5) {
    var rxPerSec = 0.0
        private set
    var txPerSec = 0.0
        private set
    private var lastTime = -1L

    fun add(delta: CounterTracker.Delta, nowMillis: Long) {
        if (lastTime < 0) {
            lastTime = nowMillis
            return
        }
        val dt = (nowMillis - lastTime).coerceAtLeast(1) / 1000.0
        lastTime = nowMillis
        val rx = delta.rx / dt
        val tx = delta.tx / dt
        rxPerSec = alpha * rx + (1 - alpha) * rxPerSec
        txPerSec = alpha * tx + (1 - alpha) * txPerSec
    }

    fun reset() {
        rxPerSec = 0.0; txPerSec = 0.0; lastTime = -1
    }
}
