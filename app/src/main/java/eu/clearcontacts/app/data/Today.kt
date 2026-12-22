package eu.clearcontacts.app.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest

/** The current date, and each new one at midnight. [changes] tells that the clock was set or the time zone is another one. */
@OptIn(ExperimentalCoroutinesApi::class)
fun today(changes: Flow<Unit>, now: () -> ZonedDateTime = ZonedDateTime::now): Flow<LocalDate> = changes.onStart { emit(Unit) }.transformLatest {
    while (true) {
        val time = now()
        val today = time.toLocalDate()
        emit(today)
        // Rounded up, or it could wake up just before.
        delay(Duration.between(time, today.plusDays(1).atStartOfDay(time.zone)).toMillis() + 1)
    }
}.distinctUntilChanged()

/** Emits whenever Android's clock, date or time zone is changed, for as long as it is collected. */
fun Context.clockChanges(): Flow<Unit> = callbackFlow {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            trySend(Unit)
        }
    }
    val filter = IntentFilter().apply {
        addAction(Intent.ACTION_TIME_CHANGED)
        addAction(Intent.ACTION_TIMEZONE_CHANGED)
        // Waiting for midnight stands still while the phone sleeps.
        addAction(Intent.ACTION_DATE_CHANGED)
    }
    ContextCompat.registerReceiver(this@clockChanges, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    awaitClose { unregisterReceiver(receiver) }
}.conflate()
