package com.qualityverifier.data.fixes

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The improvements a maker has marked fixed themselves (UI revamp, December 2026), kept on this
 * phone only: "Mark as fixed" on an improvement's page, the "Fixed" tag on its row, and
 * "2 of 3 marked fixed" on the list and on Home.
 *
 * Self-reported, and always worded so: the app never marks anything fixed by itself, because
 * a problem missing from a later assessment may have been put right or may simply not have
 * been photographed (see FundiLabels.reportFixesHint). Re-assessing is how a fix is checked.
 *
 * Keyed by the assessment and the improvement's number in its reply ([key]). Cleared with the
 * rest of the local data when a different account signs in.
 */
class FixMarks internal constructor(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    private val _marked = MutableStateFlow(prefs.getStringSet(KEY, emptySet()).orEmpty().toSet())

    /** Every mark, as [key]s. */
    val marked: StateFlow<Set<String>> = _marked.asStateFlow()

    fun set(sessionId: String, number: Int, fixed: Boolean) {
        val k = key(sessionId, number)
        val next = if (fixed) _marked.value + k else _marked.value - k
        _marked.value = next
        prefs.edit().putStringSet(KEY, next).apply()
    }

    fun clear() {
        _marked.value = emptySet()
        prefs.edit().remove(KEY).apply()
    }

    companion object {
        private const val PREFS_NAME = "fix_marks"
        private const val KEY = "marked"

        fun key(sessionId: String, number: Int): String = "$sessionId#$number"

        /** How many of [sessionId]'s improvements are marked fixed in [marked]. */
        fun countFor(marked: Set<String>, sessionId: String): Int = marked.count { it.startsWith("$sessionId#") }
    }
}
