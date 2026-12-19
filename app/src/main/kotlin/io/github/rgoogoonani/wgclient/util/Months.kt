package io.github.rgoogoonani.wgclient.util

import android.icu.text.SimpleDateFormat
import android.icu.util.Calendar
import android.icu.util.TimeZone
import android.icu.util.ULocale
import java.time.LocalDate
import java.util.Date

/**
 * Calendar months for usage totals and data caps. Persian users get Solar
 * Hijri months (data cap resets on the 1st of Farvardin, Ordibehesht, ...),
 * everyone else Gregorian months. Dates are local calendar days.
 */
class Months(private val persian: Boolean) {
    private val calLocale = if (persian) ULocale("fa_IR@calendar=persian") else ULocale("en_US@calendar=gregorian")

    private fun cal(date: LocalDate): Calendar = Calendar.getInstance(TimeZone.GMT_ZONE, calLocale).apply {
        timeInMillis = date.toEpochDay() * DAY + DAY / 2
    }

    private fun Calendar.toLocalDate(): LocalDate = LocalDate.ofEpochDay(Math.floorDiv(timeInMillis, DAY))

    /** First day of the month containing [date]. */
    fun startOf(date: LocalDate): LocalDate = cal(date).apply { set(Calendar.DAY_OF_MONTH, 1) }.toLocalDate()

    /** The last [n] months up to the one containing [today], oldest first, as (first day, last day). */
    fun lastN(n: Int, today: LocalDate): List<Pair<LocalDate, LocalDate>> {
        val out = ArrayList<Pair<LocalDate, LocalDate>>(n)
        val c = cal(today).apply { set(Calendar.DAY_OF_MONTH, 1) }
        repeat(n) {
            val first = c.toLocalDate()
            val next = (c.clone() as Calendar).apply { add(Calendar.MONTH, 1) }.toLocalDate()
            out += first to minOf(next.minusDays(1), today)
            c.add(Calendar.MONTH, -1)
        }
        return out.reversed()
    }

    /** Stable key for "this month" (cap alerts fire once per month). */
    fun key(today: LocalDate): String = startOf(today).toString()

    private fun format(pattern: String, date: LocalDate, uiLocale: ULocale): String {
        val f = SimpleDateFormat(pattern, if (persian) ULocale("fa_IR@calendar=persian") else uiLocale)
        f.timeZone = TimeZone.GMT_ZONE
        return f.format(Date(date.toEpochDay() * DAY + DAY / 2))
    }

    fun monthName(date: LocalDate, uiLocale: java.util.Locale): String = format("MMM", date, ULocale.forLocale(uiLocale))
    fun dayOfMonth(date: LocalDate, uiLocale: java.util.Locale): String = format("d", date, ULocale.forLocale(uiLocale))
    fun dayAndMonth(date: LocalDate, uiLocale: java.util.Locale): String = format("d MMM", date, ULocale.forLocale(uiLocale))

    private companion object {
        const val DAY = 86_400_000L
    }
}
