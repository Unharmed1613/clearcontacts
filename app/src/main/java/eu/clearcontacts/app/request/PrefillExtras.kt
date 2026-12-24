package eu.clearcontacts.app.request

import android.content.ContentValues
import android.os.Bundle
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.Intents.Insert
import eu.clearcontacts.app.core.CUSTOM_TYPE
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.Prefill
import eu.clearcontacts.app.data.logProblem

/** The extras for one value, the one for its type, and the type it has in our form if none is given. */
private class ValueExtra(val mimeType: String, val value: String, val type: String, val usualType: Int)

private val VALUES = listOf(
    ValueExtra(MimeTypes.PHONE, Insert.PHONE, Insert.PHONE_TYPE, usualType = 2),
    ValueExtra(MimeTypes.PHONE, Insert.SECONDARY_PHONE, Insert.SECONDARY_PHONE_TYPE, usualType = 2),
    ValueExtra(MimeTypes.PHONE, Insert.TERTIARY_PHONE, Insert.TERTIARY_PHONE_TYPE, usualType = 2),
    ValueExtra(MimeTypes.EMAIL, Insert.EMAIL, Insert.EMAIL_TYPE, usualType = 1),
    ValueExtra(MimeTypes.EMAIL, Insert.SECONDARY_EMAIL, Insert.SECONDARY_EMAIL_TYPE, usualType = 1),
    ValueExtra(MimeTypes.EMAIL, Insert.TERTIARY_EMAIL, Insert.TERTIARY_EMAIL_TYPE, usualType = 1),
    ValueExtra(MimeTypes.ADDRESS, Insert.POSTAL, Insert.POSTAL_TYPE, usualType = 1),
)

/** Extras that the form has no place for. */
private val WITHOUT_PLACE = listOf(Insert.IM_HANDLE, Insert.PHONETIC_NAME)

/**
 * What another app wants to have saved, from the [extras] that Android has for that. They can hold anything: what is no text or
 * cannot be read is left out and makes the result incomplete. An account that the other app proposes is not looked at; where a
 * contact goes is up to the user.
 */
internal fun prefillOf(extras: Bundle?): Prefill {
    if (extras == null) return Prefill(emptyList())
    var isIncomplete = false

    fun any(key: String): Any? = try {
        // By the key alone, because the other app may have used another class than Android asks for.
        @Suppress("DEPRECATION") extras.get(key)
    } catch (e: RuntimeException) {
        logProblem("Reading what another app has sent failed", e)
        isIncomplete = true
        null
    }

    fun text(value: Any?): String? = when (value) {
        null -> null
        is CharSequence -> value.toString().trim().ifEmpty { null }
        else -> null.also { isIncomplete = true }
    }

    val rows = buildList {
        text(any(Insert.NAME))?.let { add(DataRow(0, MimeTypes.NAME, mapOf(1 to it))) }
        for (extra in VALUES) {
            val value = text(any(extra.value)) ?: continue
            add(DataRow(0, extra.mimeType, mapOf(1 to value) + typeColumns(any(extra.type), extra.usualType)))
        }
        val company = text(any(Insert.COMPANY))
        val jobTitle = text(any(Insert.JOB_TITLE))
        if (company != null || jobTitle != null) {
            add(DataRow(0, MimeTypes.ORGANIZATION, listOfNotNull(company?.let { 1 to it }, jobTitle?.let { 4 to it }).toMap()))
        }
        text(any(Insert.NOTES))?.let { add(DataRow(0, MimeTypes.NOTE, mapOf(1 to it))) }
        val data = any(Insert.DATA)
        if (data != null && data !is List<*>) isIncomplete = true
        for (item in data as? List<*> ?: emptyList<Any>()) {
            val row = (item as? ContentValues)?.let { values -> dataRow(values) { isIncomplete = true } }
            if (row == null) isIncomplete = true else add(row)
        }
    }
    if (WITHOUT_PLACE.any { any(it) != null }) isIncomplete = true
    // Some apps send the same both ways.
    return Prefill(rows.distinct(), isIncomplete)
}

/** Column 2 and 3 for a type that is given as one of Android's numbers or in words. */
private fun typeColumns(type: Any?, usualType: Int): Map<Int, String> {
    val label = (type as? CharSequence)?.toString()?.trim().orEmpty()
    val number = type as? Int ?: label.toIntOrNull()
    return when {
        // Without its name, the type of the user's own says nothing.
        number != null && number != CUSTOM_TYPE -> mapOf(2 to number.toString())
        number == null && label.isNotEmpty() -> mapOf(2 to CUSTOM_TYPE.toString(), 3 to label)
        else -> mapOf(2 to usualType.toString())
    }
}

/** [values] as a row, or null if they do not say of what kind; [onLeftOut] is called for each of them that is no text. */
private fun dataRow(values: ContentValues, onLeftOut: () -> Unit): DataRow? {
    val mimeType = (values.get(Data.MIMETYPE) as? CharSequence)?.toString()?.ifBlank { null } ?: return null
    val columns = buildMap {
        for (column in 1..14) when (val value = values.get("data$column")) {
            null -> Unit
            is CharSequence, is Number -> value.toString().trim().ifEmpty { null }?.let { put(column, it) }
            else -> onLeftOut()
        }
    }
    return DataRow(0, mimeType, columns)
}
