package com.qualityverifier.server.db

import com.qualityverifier.domain.AiReportReason
import com.qualityverifier.domain.Audience
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Connection
import javax.sql.DataSource

/**
 * A report of a problem with a reply Claude wrote (V48, release scope row 102), as the route
 * has checked it: ids are uuids, [reason] and [shownLanguage] are known, and [note] is already
 * normalised and fits.
 *
 * The phone names the reply twice: [messageId], its own id for it, and [replySha256], the
 * SHA-256 of its text (ReplyTranslation.keyOf). The phone's id is the server's only for a
 * reply the phone downloaded; a reply it received after a turn it stored under an id of its
 * own, so the server finds that one by its text, as the translations route does.
 */
data class AiReport(
    val reportId: String,
    val sessionId: String,
    val messageId: String,
    val replySha256: String?,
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

    /** The session is another account's, was deleted on the phone, or its account was deleted. */
    data object NotYours : AiReportOutcome

    /** The session is the account's, but holds no reply with this id or text. */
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
     * account's own, not deleted on the phone, and the account is not deleted, and the reply is
     * in it and Claude wrote it. A second report from the account on the same reply, or the same
     * report id again, stores nothing and answers [AiReportOutcome.AlreadyReported].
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
                    statement.setString(6, report.messageId)
                    statement.setString(7, report.replySha256)
                    statement.setString(8, report.messageId)
                    statement.setString(9, report.sessionId)
                    statement.setString(10, userId)
                    statement.executeUpdate()
                }
                if (inserted == 1) AiReportOutcome.Created else whyNothingStored(connection, userId, report)
            }
        }

    private fun whyNothingStored(connection: Connection, userId: String, report: AiReport): AiReportOutcome {
        // Already held: this report id is the account's, or the account reported the same reply
        // in the session named. Scoped to that session, so a report naming another account's
        // session is refused below rather than answered as held.
        val held = connection.prepareStatement(
            """
            select 1 from ai_reply_reports r
             where r.user_id = ?::uuid
               and (r.id = ?::uuid
                    or (r.session_id = ?::uuid and r.message_id in (
                          select m.id from messages m
                           where m.session_id = ?::uuid and m.role = 'ASSISTANT'
                             and (m.id = ?::uuid or encode(sha256(convert_to(m.text, 'UTF8')), 'hex') = ?))))
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, userId)
            statement.setString(2, report.reportId)
            statement.setString(3, report.sessionId)
            statement.setString(4, report.sessionId)
            statement.setString(5, report.messageId)
            statement.setString(6, report.replySha256)
            statement.executeQuery().use { it.next() }
        }
        if (held) return AiReportOutcome.AlreadyReported

        return connection.prepareStatement(
            """
            select s.user_id::text, s.client_deleted_at is not null or u.deleted_at is not null,
                   exists (select 1 from messages m
                            where m.session_id = s.id and m.role = 'ASSISTANT'
                              and (m.id = ?::uuid or encode(sha256(convert_to(m.text, 'UTF8')), 'hex') = ?)),
                   exists (select 1 from messages m where m.session_id = s.id and m.id = ?::uuid)
              from sessions s left join users u on u.id = s.user_id
             where s.id = ?::uuid
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, report.messageId)
            statement.setString(2, report.replySha256)
            statement.setString(3, report.messageId)
            statement.setString(4, report.sessionId)
            statement.executeQuery().use { rows ->
                when {
                    !rows.next() -> AiReportOutcome.NoSuchSession
                    rows.getString(1) != userId || rows.getBoolean(2) -> AiReportOutcome.NotYours
                    // Every check passes and the insert still stored nothing: its id conflicts
                    // with another account's report.
                    rows.getBoolean(3) -> AiReportOutcome.ReportIdTaken
                    // A message with that id, which is not a reply Claude wrote.
                    rows.getBoolean(4) -> AiReportOutcome.NotAReply
                    else -> AiReportOutcome.NoSuchMessage
                }
            }
        }
    }

    companion object {
        /**
         * The insert, with the access checks in its WHERE and the reply found by the phone's id
         * or, failing that, the first reply Claude wrote in the session with that text. V48's
         * first self-test runs this statement, and MigrationsTest holds the two together. Binds:
         * report id, audience, reason, language shown, note, the phone's reply id, the reply's
         * SHA-256, the phone's reply id again, session id, account id.
         *
         * FOR SHARE on the account's row: anonymise_user updates that row before it clears the
         * notes, so an insert at the same moment either commits first and has its note cleared,
         * or waits, re-reads deleted_at, and stores nothing (V48's header).
         */
        const val INSERT_REPORT = """insert into ai_reply_reports (id, user_id, session_id, message_id, audience, reason, shown_language, note)
select ?::uuid, s.user_id, s.id, m.id, ?, ?, ?, ?
  from sessions s
  join users u on u.id = s.user_id and u.deleted_at is null
  join lateral (
      select r.id from messages r
       where r.session_id = s.id and r.role = 'ASSISTANT'
         and (r.id = ?::uuid or encode(sha256(convert_to(r.text, 'UTF8')), 'hex') = ?)
       order by (r.id = ?::uuid) desc, r.ordinal
       limit 1
  ) m on true
 where s.id = ?::uuid and s.user_id = ?::uuid and s.client_deleted_at is null
   for share of u
on conflict do nothing"""
    }
}
