package eu.clearcontacts.app.ui.permission

// Android has no "refused for good" answer; it has to be told apart from its rationale flag, which is
// true only between the first and the second refusal.

/**
 * Whether a request that did not grant access was a refusal. A dismissed first dialog has the flag
 * false before and after; the final refusal had it true before.
 */
fun isRefusal(rationaleBefore: Boolean, rationaleAfter: Boolean): Boolean = rationaleBefore || rationaleAfter

/** True once Android no longer shows the dialog, so only the app's settings lead further. */
fun leadsToSettings(refusedBefore: Boolean, rationale: Boolean): Boolean = refusedBefore && !rationale
