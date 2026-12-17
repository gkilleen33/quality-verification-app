package com.qualityverifier.server.db

import com.qualityverifier.domain.AiReportReason
import com.qualityverifier.domain.Audience
import com.qualityverifier.domain.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Connection
import javax.sql.DataSource

/**
 * A report of a problem with a reply Claude wrote (V48, release scope row 102), as the route
 * has checked it: ids are uuids, [reason] and [shownLanguage] are known, and [note] is already
 * normalised and fits.
 */
data class AiReport(
    val reportId: String,
    val sessionId: String,
    val messageId: String,
    val reason: AiReportReason,
    val shownLanguage: String,
    val note: String?,
)

sealed interface AiReportOutcome {
    /** Stored now. */
    data object Created : AiReportOutcome

    /** This account already reported this reply, or this report id is already its own. */
    data object AlreadyReported : AiReportOutcome

    /** No session with this id: the phone may not have sent it yet. */
    data object NoSuchSession : AiReportOutcome

    /** The session is another account's, or was deleted on the phone. */
    data object NotYours : AiReportOutcome

    /** The session is the account's, but holds no message with this id yet. */
    data object NoSuchMessage : AiReportOutcome

    /** The message is in the session but the user wrote it, not Claude. */
    data object NotAReply : AiReportOutcome

    /** Another account's report already has this id. A phone makes a random uuid, so a bug. */
    data object ReportIdTaken : AiReportOutcome
}

/**
 * Stores AI reply reports (V48, row 102).
 *
 * Its own store, as [HelpfulStore] is: nothing that builds a Claude request reads it, and it
 * writes nothing to `messages` or `sessions`, so a report cannot change a conversation or the
 * bytes of the next request.
 */
interface AiReportStore {
    /**
     * Stores [report] for [userId], whose account is [audience], if the session is the
     * account's own and not deleted on the phone, and the message is in it and Claude wrote it.
     * A second report from the account on the same reply, or the same report id again, stores
     * nothing and answers [AiReportOutcome.AlreadyReported].
     */
    suspend fun report(userId: String, audience: Audience, report: AiReport): AiReportOutcome
}

class PostgresAiReportStore(private val dataSource: DataSource) : AiReportStore {

    override suspend fun report(userId: String, audience: Audience, report: AiReport): AiReportOutcome =
        withContext(Dispatchers.IO) {
            dataSource.connection.use { connection ->
                // The access checks are part of the insert, as in PostgresHelpfulStore: one round
                // trip, and no gap between check and write. Only when it stores nothing is the
                // reason looked up.
                val inserted = connection.prepareStatement(INSERT_REPORT).use { statement ->
                    statement.setString(1, report.reportId)
                    // Named in every insert, from the account's own row; never from the body.
                    statement.setString(2, audience.id)
                    statement.setString(3, report.reason.id)
                    statement.setString(4, report.shownLanguage)
                    statement.setString(5, report.note)
                    statement.setString(6, report.sessionId)
                    statement.setString(7, userId)
                    statement.setString(8, report.messageId)
                    statement.executeUpdate()
                }
                if (inserted == 1) AiReportOutcome.Created else whyNothingStored(connection, userId, report)
            }
        }

    private fun whyNothingStored(connection: Connection, userId: String, report: AiReport): AiReportOutcome {
        val held = connection.prepareStatement(
            """
            select 1 from ai_reply_reports r
             where r.user_id = ?::uuid and (r.message_id = ?::uuid or r.id = ?::uuid)
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, userId)
            statement.setString(2, report.messageId)
            statement.setString(3, report.reportId)
            statement.executeQuery().use { it.next() }
        }
        if (held) return AiReportOutcome.AlreadyReported

        return connection.prepareStatement(
            """
            select s.user_id::text, s.client_deleted_at is not null,
                   (select m.role from messages m where m.id = ?::uuid and m.session_id = s.id)
              from sessions s where s.id = ?::uuid
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, report.messageId)
            statement.setString(2, report.sessionId)
            statement.executeQuery().use { rows ->
                when {
                    !rows.next() -> AiReportOutcome.NoSuchSession
                    rows.getString(1) != userId || rows.getBoolean(2) -> AiReportOutcome.NotYours
                    rows.getString(3) == null -> AiReportOutcome.NoSuchMessage
                    rows.getString(3) != Role.ASSISTANT.name -> AiReportOutcome.NotAReply
                    // Every check passes and the insert still stored nothing: its id conflicts
                    // with another account's report.
                    else -> AiReportOutcome.ReportIdTaken
                }
            }
        }
    }

    companion object {
        /**
         * The insert, with the access checks in its WHERE. V48's first self-test runs this
         * statement, and MigrationsTest holds the two together. Binds: report id, audience,
         * reason, language shown, note, session id, account id, message id.
         */
        const val INSERT_REPORT = """insert into ai_reply_reports (id, user_id, session_id, message_id, audience, reason, shown_language, note)
select ?::uuid, s.user_id, s.id, m.id, ?, ?, ?, ?
  from sessions s join messages m on m.session_id = s.id
 where s.id = ?::uuid and s.user_id = ?::uuid and s.client_deleted_at is null
   and m.id = ?::uuid and m.role = 'ASSISTANT'
on conflict do nothing"""
    }
}
