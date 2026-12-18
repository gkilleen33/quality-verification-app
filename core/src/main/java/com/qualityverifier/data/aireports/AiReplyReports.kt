package com.qualityverifier.data.aireports

import com.qualityverifier.data.db.AiReplyReportEntity
import com.qualityverifier.data.db.AiReportDao
import com.qualityverifier.domain.AiReplyReports as Rules
import com.qualityverifier.domain.AiReportReason
import com.qualityverifier.text.ReplyTranslation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

/** What became of a report the person just sent from the sheet (row 102). */
enum class AiReportResult {
    /** The server accepted it: "Thank you. DIL will review it." */
    SENT,

    /** Kept on the phone for the next sync: "Saved. It will be sent when you are back online." */
    SAVED,

    /** The server refused it and the phone dropped it: "Could not send. Try again." */
    REFUSED,
}

/**
 * "Report a problem" under a reply Claude wrote, in Kagua and Fundi Bora (v0.7.4, release scope
 * row 102; server V48). Each report is stored here first, sent at once, and kept for the next
 * sync if it could not go, as the tester answers are ([com.qualityverifier.data.session.ReviewAnswers]):
 * people use these apps in workshops and shops with no signal.
 *
 * What the phone does with each answer: accepted (201 or 200), done, and kept so the control
 * reads "Reported"; not on the server yet (404), or not reachable, kept for the next sync;
 * refused (403, 422 and the other 4xx), dropped, so the control offers the sheet again. A report
 * the server still does not find after [GIVE_UP_AFTER_MILLIS] is dropped, so a reply it can never
 * match is not sent at every sync for ever.
 *
 * Never part of the conversation: nothing here writes a message, so a report cannot reach Claude.
 */
class AiReplyReports(
    private val dao: AiReportDao,
    /** Null in tests that send nothing. */
    private val api: AiReportApi?,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    /**
     * The replies of [sessionId] reported from this phone, sent or waiting, each by [keyOf] its
     * original text: a reply keeps its text when a sync rewrites it under the server's id.
     */
    fun reportedIn(sessionId: String): Flow<Set<String>> = dao.reportedIn(sessionId).map { it.toSet() }

    /**
     * Records a report on the reply [messageId] of [sessionId], whose original text is
     * [originalText] (never a translation: the server knows the reply by its own words), shown
     * in [shownLanguage], then tries to send it. A reply this phone already reported is not
     * reported twice: it answers as sent, or, while that report still waits, tries the waiting
     * report again as it was stored. A send cut short (the phone turned while the sheet was
     * sending, which ends the send) leaves the report waiting with the sheet still open, so the
     * next Send goes now rather than at the next sync.
     */
    suspend fun report(
        sessionId: String,
        messageId: String,
        originalText: String,
        reason: AiReportReason,
        shownLanguage: String,
        note: String?,
    ): AiReportResult {
        val hash = keyOf(originalText)
        dao.findFor(sessionId, hash)?.let { held ->
            return if (held.sentAt != null) AiReportResult.SENT else resultOf(sendOne(held))
        }
        val entity = AiReplyReportEntity(
            id = newId(),
            sessionId = sessionId,
            messageId = messageId,
            replySha256 = hash,
            reason = reason.id,
            shownLanguage = shownLanguage.takeIf { it in Rules.shownLanguages } ?: Rules.shownLanguages.first(),
            note = Rules.normaliseNote(note)?.let(::fitted),
            reportedAt = now(),
        )
        // Two sheets on one reply at once: the other was stored first.
        if (dao.insert(entity) == -1L) return dao.findFor(sessionId, hash)?.asResult() ?: AiReportResult.SAVED
        return resultOf(sendOne(entity))
    }

    private fun resultOf(send: AiReportSend): AiReportResult = when (send) {
        AiReportSend.ACCEPTED -> AiReportResult.SENT
        AiReportSend.REFUSED -> AiReportResult.REFUSED
        AiReportSend.NOT_YET, AiReportSend.UNREACHABLE -> AiReportResult.SAVED
    }

    /** Sends every report still waiting. Returns how many the server accepted. */
    suspend fun push(): Int {
        var sent = 0
        for (pending in dao.unsent()) {
            if (sendOne(pending) == AiReportSend.ACCEPTED) sent++
        }
        return sent
    }

    /** Whether no report is still waiting to be sent, for the sync's report. */
    suspend fun allSent(): Boolean = dao.unsent().isEmpty()

    private fun AiReplyReportEntity.asResult(): AiReportResult =
        if (sentAt != null) AiReportResult.SENT else AiReportResult.SAVED

    /**
     * One send, and what it leaves on the phone. A failure the client did not answer for, such as
     * a body that would not encode, keeps the report: it is on the phone and goes at the next sync.
     */
    private suspend fun sendOne(report: AiReplyReportEntity): AiReportSend {
        val outcome = try {
            api?.send(report) ?: AiReportSend.UNREACHABLE
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AiReportSend.UNREACHABLE
        }
        when (outcome) {
            AiReportSend.ACCEPTED -> dao.markSent(report.id, now())
            AiReportSend.REFUSED -> dao.delete(report.id)
            AiReportSend.NOT_YET -> if (now() - report.reportedAt > GIVE_UP_AFTER_MILLIS) dao.delete(report.id)
            AiReportSend.UNREACHABLE -> Unit
        }
        return outcome
    }

    /** The note cut to the server's limit, by code points as PostgreSQL counts them. */
    private fun fitted(note: String): String =
        if (note.codePointCount(0, note.length) <= Rules.NOTE_MAX_CHARACTERS) note
        else note.substring(0, note.offsetByCodePoints(0, Rules.NOTE_MAX_CHARACTERS))

    companion object {
        /**
         * How long a report the server answers 404 is kept: 30 days. Every reply a phone shows
         * came from the server, so a 404 that lasts this long means the server cannot match it.
         */
        const val GIVE_UP_AFTER_MILLIS = 30L * 24 * 60 * 60 * 1000

        /** A reply's name in a report and in [reportedIn]: the SHA-256 of its original text. */
        fun keyOf(originalText: String): String = ReplyTranslation.keyOf(originalText)
    }
}
