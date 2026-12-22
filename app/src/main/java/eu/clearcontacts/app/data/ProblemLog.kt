package eu.clearcontacts.app.data

import android.util.Log

/** Logs what kind of [problem] it was and where, but not its message: that may quote contact data. */
internal fun logProblem(what: String, problem: Exception) {
    Log.w("clearcontacts", "$what: ${problem.javaClass.name}\n" + problem.stackTrace.joinToString("\n") { "    at $it" })
}
