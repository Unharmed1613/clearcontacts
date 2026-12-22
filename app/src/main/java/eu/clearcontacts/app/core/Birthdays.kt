package eu.clearcontacts.app.core

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/** A birthday; [year] is null if it is not known. */
data class Birthday(val month: Int, val day: Int, val year: Int?) {
    /** Years completed on [date], where 29 February counts on the 28th in other years; null if unknown. */
    fun ageOn(date: LocalDate): Int? {
        if (year == null) return null
        val thisYear = LocalDate.of(year, month, day).withYear(date.year)
        return (date.year - year - if (date < thisYear) 1 else 0).takeIf { it >= 0 }
    }

    /** The next time it comes round, [today] included; 29 February falls on the 28th in years without one. */
    internal fun nextFrom(today: LocalDate): LocalDate {
        // A leap year, or 29 February would not be possible.
        val inLeapYear = LocalDate.of(2000, month, day)
        return inLeapYear.withYear(today.year).takeIf { it >= today } ?: inLeapYear.withYear(today.year + 1)
    }

    /** As Android stores it: 1985-05-03 or --05-03. */
    fun stored(): String {
        val date = "%02d-%02d".format(Locale.ROOT, month, day)
        return if (year == null) "--$date" else "%04d-%s".format(Locale.ROOT, year, date)
    }
}

/** 1985-05-03, 19850503 or without a year --05-03; some apps add a time. */
private val DATE = Regex("""(?:(\d{4})-?|--)(\d{2})-?(\d{2})(?:T.*)?""")

/** Google and Android give the year 1604 to a birthday without one, other apps 0000. */
private val NO_YEAR = setOf(1604, 0)

/** The date in [text] as Android stores it; null if it is none. */
fun parseBirthday(text: String): Birthday? = parseWritten(text)?.let { if (it.year in NO_YEAR) it.copy(year = null) else it }

/** Like [parseBirthday], but with the year as it is written there, whatever it stands for. */
internal fun parseWritten(text: String): Birthday? {
    val (year, month, day) = DATE.matchEntire(text.trim())?.destructured ?: return null
    return try {
        // Without a year, 29 February has to be possible.
        val date = LocalDate.of(year.ifEmpty { "2000" }.toInt(), month.toInt(), day.toInt())
        Birthday(date.monthValue, date.dayOfMonth, if (year.isEmpty()) null else date.year)
    } catch (_: DateTimeException) {
        null
    }
}

/**
 * The next [birthday] of [contact], on [date]. [turns] is the age that is reached then; null if the year is not known, in the
 * future or that of the birth itself.
 */
data class Upcoming(val contact: Contact, val date: LocalDate, val turns: Int?, val birthday: Birthday)

/**
 * The next birthday of each of [contacts], the nearest first and those of one day in the order of [contacts].
 *
 * If the linked parts of a Contact have birthdays that fall on different dates, it appears once for each date, because
 * nobody knows which one is right. For one date it appears only once, without a year if several are given for it.
 */
fun upcoming(contacts: List<Contact>, today: LocalDate): List<Upcoming> = contacts.flatMap { contact ->
    contact.birthdayTexts.mapNotNull(::parseBirthday).groupBy { it.nextFrom(today) }.map { (date, birthdays) ->
        val year = birthdays.mapNotNull { it.year }.distinct().singleOrNull()
        val birthday = birthdays.firstOrNull { it.year == year } ?: birthdays.first().copy(year = null)
        Upcoming(contact, date, birthday.ageOn(date)?.takeIf { it > 0 }, birthday)
    }
}.sortedBy { it.date }

/** Those of [contacts] who have a birthday, but none that can be read, so that they are missing in [upcoming]. */
fun unreadableBirthdays(contacts: List<Contact>): List<Contact> =
    contacts.filter { contact -> contact.birthdayTexts.let { texts -> texts.isNotEmpty() && texts.all { parseBirthday(it) == null } } }

/** The birthdays of all parts as they are stored. */
val Contact.birthdayTexts: List<String>
    get() = raws.flatMap { it.rows }
        .filter { it.mimeType == MimeTypes.EVENT && it.values[2] == MimeTypes.EVENT_TYPE_BIRTHDAY }
        .mapNotNull { row -> row.values[1]?.takeIf { it.isNotBlank() } }

/** When the reminder of birthdays comes without a choice. */
val DEFAULT_REMINDER_TIME: LocalTime = LocalTime.of(9, 0)

/** The latest time for the reminder of birthdays: Android may bring it an hour late, and after midnight it would be too late. */
val LATEST_REMINDER_TIME: LocalTime = LocalTime.of(22, 0)

/**
 * Whether clearcontacts itself reminds of birthdays. It does not unless the user has chosen so, and what the user has chosen
 * counts whether cleardays is installed or not. So [clearDaysInstalled] changes nothing for as long as the reminder is off
 * at the start.
 */
@Suppress("UNUSED_PARAMETER")
fun ownReminderActive(userChoice: Boolean?, clearDaysInstalled: Boolean): Boolean = userChoice ?: false
