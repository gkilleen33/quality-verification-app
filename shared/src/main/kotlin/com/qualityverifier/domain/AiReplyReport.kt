package com.qualityverifier.domain

/**
 * Why somebody reported a reply Claude wrote (v0.7.4, release scope row 102): the three
 * choices on Kagua's and Fundi Bora's "Report a problem" sheet. Stored in V48's
 * `ai_reply_reports.reason`, whose CHECK mirrors these ids.
 *
 * Google Play's AI-Generated Content policy asks for a way to report offensive content without
 * leaving the app; the other two reasons let the same control take the reports DIL reads most.
 */
enum class AiReportReason(val id: String) {
    OFFENSIVE("offensive"),
    WRONG("wrong"),
    OTHER("other");

    companion object {
        val ids: List<String> = entries.map { it.id }

        fun fromId(id: String?): AiReportReason? = entries.firstOrNull { it.id == id }
    }
}

/**
 * The rules a report's free parts follow, held here so the phone and the server agree.
 *
 * The note is optional and at most [NOTE_MAX_CHARACTERS] characters, counted as PostgreSQL's
 * `char_length` counts them (code points), which is what V48's CHECK reads: an emoji is one.
 * The language is the one the reply was shown in, `en` or `sw` ([AssessmentLanguage]); a reply
 * translated into Kiswahili on Fundi Bora (row 29) is reported as `sw`.
 */
object AiReplyReports {
    const val NOTE_MAX_CHARACTERS = 1000

    /** The languages a reply can be shown in, as V48's CHECK lists them. */
    val shownLanguages: List<String> = AssessmentLanguage.entries.map { it.code }

    /**
     * The note as stored: trimmed, and null when nothing is left. U+0000 is dropped, since
     * PostgreSQL's text type cannot hold it and no keyboard types it.
     */
    fun normaliseNote(note: String?): String? =
        note?.replace("\u0000", "")?.trim()?.takeIf { it.isNotEmpty() }

    /** Whether [note], once normalised, fits V48's CHECK. */
    fun noteFits(note: String?): Boolean =
        normaliseNote(note)?.let { it.codePointCount(0, it.length) <= NOTE_MAX_CHARACTERS } ?: true
}
