package eu.clearcontacts.app.ui.trash

import eu.clearcontacts.app.data.BulkResult
import eu.clearcontacts.app.data.KEPT_FOR
import java.time.Duration
import java.time.Instant

/** How many days something that was deleted [at] stays in the Trash, counting the one that has begun. */
fun daysLeft(at: Instant, now: Instant): Int {
    val left = Duration.between(now, at.plus(KEPT_FOR))
    val days = left.toDays() + if (left > Duration.ofDays(left.toDays())) 1 else 0
    // The clock may have been wrong, then or now.
    return days.coerceIn(1, KEPT_FOR.toDays()).toInt()
}

/** Whether everything has worked and there is nothing that the user should know. */
fun isClean(result: BulkResult): Boolean = result.done > 0 && result == BulkResult(result.done, failed = emptyList())
