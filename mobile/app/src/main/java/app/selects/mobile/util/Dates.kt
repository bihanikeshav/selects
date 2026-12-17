package app.selects.mobile.util

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** The calendar day [ms] falls on in [zone]. */
fun localDate(ms: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

/** [localDate] as a day count, for day differences. */
fun epochDay(ms: Long, zone: ZoneId): Long = localDate(ms, zone).toEpochDay()

private val shortMonth = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)

private fun year(value: Int) = "’" + "%02d".format(Locale.ROOT, value % 100)

fun monthLabel(month: YearMonth): String =
    month.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + month.year

/** "Jun–Jul ’25", "Mar ’25", "Dec ’24–Jan ’25": a journey's months. */
fun monthRange(from: Long, to: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val a = localDate(from, zone)
    val b = localDate(to, zone)
    return when {
        a.year != b.year -> "${a.format(shortMonth)} ${year(a.year)}–${b.format(shortMonth)} ${year(b.year)}"
        a.month != b.month -> "${a.format(shortMonth)}–${b.format(shortMonth)} ${year(b.year)}"
        else -> "${a.format(shortMonth)} ${year(a.year)}"
    }
}

/** "17–26 Mar ’25", "28 Mar–4 Apr ’25", "30 Dec ’24–2 Jan ’25", "Mar ’25" for one day. */
fun dateRange(from: Long, to: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val a = localDate(from, zone)
    val b = localDate(to, zone)
    return when {
        a == b -> "${a.dayOfMonth} ${a.format(shortMonth)} ${year(a.year)}"
        a.year != b.year ->
            "${a.dayOfMonth} ${a.format(shortMonth)} ${year(a.year)}–${b.dayOfMonth} ${b.format(shortMonth)} ${year(b.year)}"
        a.month != b.month ->
            "${a.dayOfMonth} ${a.format(shortMonth)}–${b.dayOfMonth} ${b.format(shortMonth)} ${year(b.year)}"
        else -> "${a.dayOfMonth}–${b.dayOfMonth} ${a.format(shortMonth)} ${year(a.year)}"
    }
}
