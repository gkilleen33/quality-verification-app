package com.qualityverifier.server

import com.qualityverifier.domain.AiReplyReports
import com.qualityverifier.domain.AiReportReason
import com.qualityverifier.domain.Audience
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * V48's CHECKs and the shared vocabularies agree (row 102). Read from the migration because the
 * server tests have no database, as PieceStageVocabularyTest does. Both directions: a reason the
 * phone sends and the CHECK refuses would lose the report; one the CHECK allows and no sheet
 * offers is a word nobody decided on.
 */
class AiReportVocabularyTest {

    private val migration: String by lazy {
        val file = File("db/migrations/V48__ai_reply_reports.sql")
        assertTrue("expected the migration at ${file.absolutePath}; the module root moved?", file.exists())
        file.readText().lines().joinToString("\n") { it.substringBefore("--") }
    }

    private fun wordsOf(constraint: String, column: String): Set<String> {
        val body = migration.substringAfter("CONSTRAINT $constraint")
        val list = Regex("""\b$column\s+IN\s*\(([^)]*)\)""").find(body)?.groupValues?.get(1)
            ?: error("$constraint has no '$column IN (...)'")
        return Regex("""'([^']*)'""").findAll(list).map { it.groupValues[1] }.toSet()
    }

    @Test
    fun `row 102 - every reason on the sheet is allowed by V48, and no other`() {
        assertEquals(AiReportReason.ids.toSet(), wordsOf("ai_reply_reports_reason_known", "reason"))
    }

    @Test
    fun `row 102 - the languages a reply is shown in match V48`() {
        assertEquals(AiReplyReports.shownLanguages.toSet(), wordsOf("ai_reply_reports_language_known", "shown_language"))
        assertEquals(setOf("en", "sw"), AiReplyReports.shownLanguages.toSet())
    }

    @Test
    fun `row 102 - every audience is allowed by V48, and the column has no default`() {
        assertEquals(Audience.entries.map { it.id }.toSet(), wordsOf("ai_reply_reports_audience_known", "audience"))
        val column = Regex("""(?m)^\s*audience\s+([^\n]*)$""").find(migration.substringAfter("CREATE TABLE ai_reply_reports"))
            ?.groupValues?.get(1) ?: error("ai_reply_reports has no audience column")
        assertTrue("audience must be NOT NULL: $column", column.contains("NOT NULL"))
        assertTrue("audience must have no default: $column", !column.contains("DEFAULT", ignoreCase = true))
    }

    @Test
    fun `row 102 - the note limit is the one the phone and the route use`() {
        assertTrue(
            Regex("""ai_reply_reports_note_length\s+CHECK \(note IS NULL OR char_length\(note\) <= ${AiReplyReports.NOTE_MAX_CHARACTERS}\)""")
                .containsMatchIn(migration),
        )
        assertTrue(Regex("""CONSTRAINT ai_reply_reports_one_per_reply UNIQUE \(user_id, message_id\)""").containsMatchIn(migration))
    }
}
