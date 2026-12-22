package eu.clearcontacts.app.core

import java.time.DateTimeException
import java.time.LocalDate
import java.util.Locale

/** A birthday; [year] is null if it is not known. */
data class Birthday(val month: Int, val day: Int, val year: Int?) {
    /** Years completed on [date], where 29 February counts on the 28th in other years; null if unknown. */
    fun ageOn(date: LocalDate): Int? {
        if (year == null) return null
        val thisYear = LocalDate.of(year, month, day).withYear(date.year)
        return (date.year - year - if (date < thisYear) 1 else 0).takeIf { it >= 0 }
    }

    /** As Android stores it: 1985-05-03 or --05-03. */
    fun stored(): String {
        val date = "%02d-%02d".format(Locale.ROOT, month, day)
        return if (year == null) "--$date" else "%04d-%s".format(Locale.ROOT, year, date)
    }
}

/** 1985-05-03, 19850503 or without a year --05-03; some apps add a time. */
private val DATE = Regex("""(?:(\d{4})-?|--)(\d{2})-?(\d{2})(?:T.*)?""")

/** The date in [text] as Android stores it; null if it is none. */
fun parseBirthday(text: String): Birthday? {
    val (year, month, day) = DATE.matchEntire(text.trim())?.destructured ?: return null
    return try {
        // Without a year, 29 February has to be possible.
        val date = LocalDate.of(year.ifEmpty { "2000" }.toInt(), month.toInt(), day.toInt())
        Birthday(date.monthValue, date.dayOfMonth, if (year.isEmpty()) null else date.year)
    } catch (_: DateTimeException) {
        null
    }
}
