package com.qualityverifier.aireports

import com.qualityverifier.data.aireports.AiReplyReports
import com.qualityverifier.data.aireports.AiReportApi
import com.qualityverifier.data.aireports.AiReportResult
import com.qualityverifier.data.aireports.AiReportSend
import com.qualityverifier.data.db.AiReplyReportEntity
import com.qualityverifier.data.db.AiReportDao
import com.qualityverifier.domain.AiReportReason
import com.qualityverifier.text.ReplyTranslation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the phone keeps and drops of a report (v0.7.4, release scope row 102). The DAO is held in
 * memory with Room's IGNORE rule on the unique reply; the server is a list of answers.
 */
class AiReplyReportsTest {

    @Test
    fun `row 102 - a report made offline is kept and sent at the next sync`() = runTest {
        val dao = MemoryDao()
        val api = Answers(AiReportSend.UNREACHABLE, AiReportSend.ACCEPTED)
        val reports = AiReplyReports(dao, api, now = { 1_000L }, newId = { REPORT })

        val result = reports.report(SESSION, REPLY, REPLY_TEXT, AiReportReason.WRONG, "sw", "  glue on a loose joint  ")

        assertEquals(AiReportResult.SAVED, result)
        assertEquals(setOf(AiReplyReports.keyOf(REPLY_TEXT)), reports.reportedIn(SESSION).first())
        assertEquals(1, dao.rows.size)
        assertNull(dao.rows.single().sentAt)
        assertTrue(!reports.allSent())

        assertEquals(1, reports.push())
        assertEquals(1_000L, dao.rows.single().sentAt)
        assertTrue(reports.allSent())
        // The same report both times, so the server deduplicates a re-send by its id.
        assertEquals(listOf(REPORT, REPORT), api.sent.map { it.id })
        // Named by the hash of the reply's original text, and the note trimmed.
        assertEquals(ReplyTranslation.keyOf(REPLY_TEXT), api.sent.first().replySha256)
        assertEquals("glue on a loose joint", api.sent.first().note)
        assertEquals("sw", api.sent.first().shownLanguage)
        assertEquals("wrong", api.sent.first().reason)
    }

    @Test
    fun `row 102 - a report on a reply the server does not have yet is kept for the next sync`() = runTest {
        val dao = MemoryDao()
        var clock = 1_000L
        val api = Answers(AiReportSend.NOT_YET, AiReportSend.NOT_YET, AiReportSend.ACCEPTED)
        val reports = AiReplyReports(dao, api, now = { clock })

        assertEquals(AiReportResult.SAVED, reports.report(SESSION, REPLY, REPLY_TEXT, AiReportReason.OTHER, "en", null))
        clock += 60_000
        assertEquals(0, reports.push())
        assertEquals("still kept after a second 404", 1, dao.rows.size)
        assertEquals(1, reports.push())
        assertTrue(reports.allSent())
        assertEquals(setOf(AiReplyReports.keyOf(REPLY_TEXT)), reports.reportedIn(SESSION).first())
    }

    @Test
    fun `row 102 - a report the server never finds is dropped after 30 days`() = runTest {
        val dao = MemoryDao()
        var clock = 1_000L
        val reports = AiReplyReports(dao, Answers(AiReportSend.NOT_YET, AiReportSend.NOT_YET), now = { clock })
        reports.report(SESSION, REPLY, REPLY_TEXT, AiReportReason.OTHER, "en", null)

        clock += AiReplyReports.GIVE_UP_AFTER_MILLIS + 1
        reports.push()

        assertTrue(dao.rows.isEmpty())
    }

    @Test
    fun `row 102 - a refused report is dropped`() = runTest {
        val dao = MemoryDao()
        val reports = AiReplyReports(dao, Answers(AiReportSend.REFUSED))

        val result = reports.report(SESSION, REPLY, REPLY_TEXT, AiReportReason.OFFENSIVE, "en", "rude")

        assertEquals(AiReportResult.REFUSED, result)
        assertTrue(dao.rows.isEmpty())
        // So the control offers the sheet again.
        assertEquals(emptySet<String>(), reports.reportedIn(SESSION).first())
    }

    @Test
    fun `row 102 - a reply reported once is not reported again from this phone`() = runTest {
        val dao = MemoryDao()
        val api = Answers(AiReportSend.ACCEPTED, AiReportSend.ACCEPTED)
        val reports = AiReplyReports(dao, api)

        assertEquals(AiReportResult.SENT, reports.report(SESSION, REPLY, REPLY_TEXT, AiReportReason.WRONG, "en", null))
        assertEquals(AiReportResult.SENT, reports.report(SESSION, REPLY, REPLY_TEXT, AiReportReason.OFFENSIVE, "en", null))

        assertEquals(1, dao.rows.size)
        assertEquals(1, api.sent.size)
    }

    @Test
    fun `row 102 - a reply stays Reported when a sync rewrites it under the server's id`() = runTest {
        // A sync that finds the server's copy newer writes the conversation again under the
        // server's ids; the reply keeps its text, which is what a report is keyed by.
        val dao = MemoryDao()
        val api = Answers(AiReportSend.UNREACHABLE)
        val reports = AiReplyReports(dao, api)
        reports.report(SESSION, REPLY, REPLY_TEXT, AiReportReason.WRONG, "en", null)

        val serverId = "dddddddd-0000-4000-8000-000000000102"
        assertTrue(AiReplyReports.keyOf(REPLY_TEXT) in reports.reportedIn(SESSION).first())
        // The same reply under its new id is not reported twice: the waiting report is tried
        // again, as stored, and still waits.
        assertEquals(AiReportResult.SAVED, reports.report(SESSION, serverId, REPLY_TEXT, AiReportReason.OFFENSIVE, "en", null))
        assertEquals(1, dao.rows.size)
        assertEquals(listOf(dao.rows.single().id, dao.rows.single().id), api.sent.map { it.id })
        assertEquals(AiReportReason.WRONG.id, api.sent.last().reason)
    }

    @Test
    fun `row 102 - a send cut short goes at the next Send, not the next sync`() = runTest {
        // The phone turned while the sheet was sending: the send ended with the report stored and
        // unsent, and the sheet, restored, offers Send again.
        val dao = MemoryDao()
        val api = Answers(AiReportSend.ACCEPTED)
        val reports = AiReplyReports(dao, api)
        val held = AiReplyReportEntity(
            id = "eeeeeeee-0000-4000-8000-000000000102",
            sessionId = SESSION,
            messageId = REPLY,
            replySha256 = AiReplyReports.keyOf(REPLY_TEXT),
            reason = AiReportReason.WRONG.id,
            shownLanguage = "en",
            note = null,
            reportedAt = 0L,
        )
        dao.insert(held)

        assertEquals(AiReportResult.SENT, reports.report(SESSION, REPLY, REPLY_TEXT, AiReportReason.WRONG, "en", null))
        assertEquals(listOf(held.id), api.sent.map { it.id })
        assertTrue(reports.allSent())
        assertEquals(1, dao.rows.size)
    }

    @Test
    fun `row 102 - a send that throws keeps the report for the next sync`() = runTest {
        val dao = MemoryDao()
        val reports = AiReplyReports(dao, { throw IllegalStateException("will not encode") })

        assertEquals(AiReportResult.SAVED, reports.report(SESSION, REPLY, REPLY_TEXT, AiReportReason.OTHER, "en", null))
        assertEquals(1, dao.rows.size)
    }

    // ---------------------------------------------------------------- harness

    /** The server's answers, in order; the last repeats. */
    private class Answers(vararg answers: AiReportSend) : AiReportApi {
        private val queue = answers.toMutableList()
        val sent = mutableListOf<AiReplyReportEntity>()
        override suspend fun send(report: AiReplyReportEntity): AiReportSend {
            sent += report
            return if (queue.size > 1) queue.removeAt(0) else queue.single()
        }
    }

    /** Room's rules in memory: a unique (session, hash) (IGNORE answers -1), sent marks, deletes. */
    private class MemoryDao : AiReportDao {
        private val table = MutableStateFlow<List<AiReplyReportEntity>>(emptyList())
        val rows: List<AiReplyReportEntity> get() = table.value

        override suspend fun insert(report: AiReplyReportEntity): Long {
            val taken = table.value.any {
                it.id == report.id || (it.sessionId == report.sessionId && it.replySha256 == report.replySha256)
            }
            if (taken) return -1
            table.value = table.value + report
            return table.value.size.toLong()
        }

        override fun reportedIn(sessionId: String): Flow<List<String>> =
            table.map { rows -> rows.filter { it.sessionId == sessionId }.map { it.replySha256 } }

        override suspend fun findFor(sessionId: String, replySha256: String): AiReplyReportEntity? =
            table.value.firstOrNull { it.sessionId == sessionId && it.replySha256 == replySha256 }

        override suspend fun unsent(): List<AiReplyReportEntity> =
            table.value.filter { it.sentAt == null }.sortedBy { it.reportedAt }

        override suspend fun markSent(id: String, sentAt: Long) {
            table.value = table.value.map { if (it.id == id) it.copy(sentAt = sentAt) else it }
        }

        override suspend fun delete(id: String) {
            table.value = table.value.filterNot { it.id == id }
        }
    }

    private companion object {
        const val SESSION = "aaaaaaaa-0000-4000-8000-000000000102"
        const val REPLY = "bbbbbbbb-0000-4000-8000-000000000102"
        const val REPORT = "cccccccc-0000-4000-8000-000000000102"
        const val REPLY_TEXT = "The mortise is loose. Glue and clamp it."
    }
}
