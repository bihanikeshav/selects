package app.selects.mobile.util

import java.time.format.DateTimeFormatter
import java.util.Locale

/** "1 photo", "3 photos". [many] for words that do not just take an s. */
fun count(n: Int, one: String, many: String = one + "s"): String = "%,d %s".format(n, if (n == 1) one else many)

/** "3 Mar 2025", in English like the rest of the app. */
val DayMonthYear: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

/** "3 Mar". */
val DayMonth: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
