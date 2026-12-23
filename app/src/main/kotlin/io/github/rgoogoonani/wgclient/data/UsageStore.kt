package io.github.rgoogoonani.wgclient.data

import android.database.sqlite.SQLiteDatabase
import io.github.rgoogoonani.wgclient.core.stats.UsageBuckets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Traffic counted per config: 5-minute buckets (kept 3 days) and days (kept forever). */
class UsageStore(private val db: Db, private val zone: () -> ZoneId = { ZoneId.systemDefault() }) {

    data class Point(val start: Long, val rx: Long, val tx: Long) {
        val total: Long get() = rx + tx
    }

    data class DayPoint(val day: LocalDate, val rx: Long, val tx: Long) {
        val total: Long get() = rx + tx
    }

    data class Total(val configId: Long, val rx: Long, val tx: Long) {
        val total: Long get() = rx + tx
    }

    suspend fun add(configId: Long, rx: Long, tx: Long, now: Long = System.currentTimeMillis()) = withContext(Dispatchers.IO) {
        if (rx <= 0 && tx <= 0) return@withContext
        val bucket = UsageBuckets.bucketStart(now)
        val day = UsageBuckets.dayKey(now, zone())
        db.write {
            // The config can be deleted (or dropped by its subscription) while it is connected.
            val known = rawQuery("SELECT 1 FROM configs WHERE id = ?", arrayOf(configId.toString())).use { it.moveToFirst() }
            if (!known) return@write
            addTo("usage", "bucket", configId, bucket, rx, tx)
            addTo("usage_daily", "day", configId, day.toLong(), rx, tx)
        }
    }

    /** Not "ON CONFLICT DO UPDATE": SQLite only knows that since 3.24, which is Android 11. */
    private fun SQLiteDatabase.addTo(table: String, key: String, configId: Long, at: Long, rx: Long, tx: Long) {
        execSQL("INSERT OR IGNORE INTO $table(config_id, $key, rx, tx) VALUES(?,?,0,0)", arrayOf<Any>(configId, at))
        execSQL("UPDATE $table SET rx = rx + ?, tx = tx + ? WHERE config_id = ? AND $key = ?", arrayOf<Any>(rx, tx, configId, at))
    }

    /** Hourly points for the last 24 hours (oldest first, 24 entries, zeros filled). */
    fun last24h(configId: Long?, now: Long = System.currentTimeMillis()): List<Point> {
        val hour = 3_600_000L
        // Whole hours on the user's clock: Iran is half an hour off UTC.
        val offset = zone().rules.getOffset(Instant.ofEpochMilli(now)).totalSeconds * 1000L
        val end = Math.floorDiv(now + offset, hour) * hour + hour - offset
        val start = end - 24 * hour
        val sums = LongArray(24 * 2)
        val (where, args) = filter(configId, "bucket >= ? AND bucket < ?", start, end)
        db.readableDatabase.rawQuery("SELECT bucket, rx, tx FROM usage WHERE $where", args).use { c ->
            while (c.moveToNext()) {
                val i = ((c.getLong(0) - start) / hour).toInt().coerceIn(0, 23)
                sums[i * 2] += c.getLong(1)
                sums[i * 2 + 1] += c.getLong(2)
            }
        }
        return (0 until 24).map { Point(start + it * hour, sums[it * 2], sums[it * 2 + 1]) }
    }

    /** One point per day in [from]..[to], zeros filled. */
    fun days(configId: Long?, from: LocalDate, to: LocalDate): List<DayPoint> {
        val (where, args) = filter(configId, "day >= ? AND day <= ?", UsageBuckets.dayKey(from).toLong(), UsageBuckets.dayKey(to).toLong())
        val map = HashMap<Int, Pair<Long, Long>>()
        db.readableDatabase.rawQuery("SELECT day, SUM(rx), SUM(tx) FROM usage_daily WHERE $where GROUP BY day", args).use { c ->
            while (c.moveToNext()) map[c.getInt(0)] = c.getLong(1) to c.getLong(2)
        }
        return UsageBuckets.denseDays(map, from, to).map { (d, rx, tx) -> DayPoint(d, rx, tx) }
    }

    /** Totals per calendar month for the last [months] months, oldest first. */
    fun months(configId: Long?, months: Int, today: LocalDate = LocalDate.now(zone())): List<DayPoint> {
        val first = today.withDayOfMonth(1).minusMonths((months - 1).toLong())
        val days = days(configId, first, today)
        return days.groupBy { it.day.withDayOfMonth(1) }.map { (m, list) -> DayPoint(m, list.sumOf { it.rx }, list.sumOf { it.tx }) }
            .sortedBy { it.day }
    }

    /** Totals per config since [from] (inclusive). */
    fun totalsSince(from: LocalDate): Map<Long, Total> {
        val out = HashMap<Long, Total>()
        db.readableDatabase.rawQuery(
            "SELECT config_id, SUM(rx), SUM(tx) FROM usage_daily WHERE day >= ? GROUP BY config_id",
            arrayOf(UsageBuckets.dayKey(from).toString())
        ).use { c -> while (c.moveToNext()) out[c.getLong(0)] = Total(c.getLong(0), c.getLong(1), c.getLong(2)) }
        return out
    }

    fun monthTotals(today: LocalDate = LocalDate.now(zone())) = totalsSince(today.withDayOfMonth(1))
    fun allTimeTotals() = totalsSince(LocalDate.of(2000, 1, 1))

    suspend fun prune(now: Long = System.currentTimeMillis()) = withContext(Dispatchers.IO) {
        db.write { delete("usage", "bucket < ?", arrayOf((now - 3L * 86_400_000).toString())) }
    }

    suspend fun clear(configId: Long?) = withContext(Dispatchers.IO) {
        db.write {
            if (configId == null) {
                delete("usage", null, null); delete("usage_daily", null, null)
            } else {
                delete("usage", "config_id = ?", arrayOf(configId.toString()))
                delete("usage_daily", "config_id = ?", arrayOf(configId.toString()))
            }
        }
    }

    private fun filter(configId: Long?, cond: String, a: Long, b: Long): Pair<String, Array<String>> =
        if (configId == null) cond to arrayOf(a.toString(), b.toString())
        else "config_id = ? AND $cond" to arrayOf(configId.toString(), a.toString(), b.toString())
}
