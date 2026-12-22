package eu.clearcontacts.app.data

import android.util.Log

private const val TAG = "clearcontacts"

/** Logs [what], which must not hold contact data. */
internal fun logNote(what: String) {
    Log.w(TAG, what)
}

/** Logs what kind of [problem] it was and where, but not its message: that may quote contact data. */
internal fun logProblem(what: String, problem: Exception) {
    Log.w(TAG, "$what: ${problem.javaClass.name}\n" + problem.stackTrace.joinToString("\n") { "    at $it" })
}
