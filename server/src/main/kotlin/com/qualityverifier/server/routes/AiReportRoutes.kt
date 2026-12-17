package com.qualityverifier.server.routes

import com.qualityverifier.domain.AiReplyReports
import com.qualityverifier.domain.AiReportReason
import com.qualityverifier.domain.AppId
import com.qualityverifier.domain.AppVersionHeaders
import com.qualityverifier.server.AI_REPORT_PATH
import com.qualityverifier.server.db.AiReport
import com.qualityverifier.server.db.AiReportOutcome
import com.qualityverifier.server.db.AiReportStore
import com.qualityverifier.server.db.AuthStore
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("com.qualityverifier.server.aireports")

/**
 * The body of `POST /v1/ai-reports` (row 102). [reportId] is a uuid the phone makes, so a
 * report sent again after a lost reply is recognised. No audience: the server reads the
 * account's own, and the strict JSON reader refuses a body that tries to send one.
 *
 * [messageId] is the phone's id for the reply, which is the server's only when the phone
 * downloaded the reply; [replySha256] is the SHA-256 of the reply's text, lowercase hex
 * (ReplyTranslation.keyOf), by which the server finds a reply the phone stored under its own id.
 */
@Serializable
data class AiReportDto(
    val reportId: String,
    val sessionId: String,
    val messageId: String,
    val reason: String,
    val shownLanguage: String,
    val note: String? = null,
    val replySha256: String? = null,
)

/** The answer to a report the server holds: `created` now, or `already_reported`. */
@Serializable
data class AiReportReceipt(val reportId: String, val status: String)

/**
 * "Report a problem" under a reply Claude wrote, in Kagua and Fundi Bora (V48, release scope
 * row 102). Google Play's AI-Generated Content policy asks for in-app reporting of offensive
 * content; DIL reads the reports on the portal and through the data API.
 *
 * Only on the signed-in account's own session, not deleted on the phone, and only on a message
 * Claude wrote. Answers, which the phone acts on:
 * - 201 stored; 200 already reported (the same reply again, or the same report id again), so
 *   the phone shows "Reported" and stops sending;
 * - 404 `no_such_session` or `no_such_message`: the turn may not have reached the server yet,
 *   and the phone keeps the report for the next sync;
 * - 403 `not_your_session` (another account's, which covers a manager or worker on someone
 *   else's assessment, or deleted on the phone) and 403 `wrong_app` (ExpenseLog, which signs in
 *   with the Fundi Bora account but shows no AI reply);
 * - 422 for a reason, language or note the server does not take, or a message the user wrote
 *   (`not_a_reply`); the phone drops the report, as for a 403;
 * - beside those the specification gave: 400 for an id that is not a uuid or a hash that is not
 *   SHA-256, 401 for an account that is gone, and 409 `report_id_taken` for a report id another
 *   account's report has. The phone drops each of these too.
 *
 * Nothing here reaches Claude, the stored conversation, or a log line: the note is free text,
 * and Application's error handlers log only the kind of failure on this path.
 */
fun Route.aiReportRoutes(store: AiReportStore, auth: AuthStore) {
    authenticate("jwt") {
        post(AI_REPORT_PATH) {
            val userId = call.principal<JWTPrincipal>()?.subject
                ?: return@post call.respond(HttpStatusCode.Unauthorized, ErrorResponse("invalid_token"))
            val user = auth.findUser(userId)
            if (user == null || user.disabled) {
                return@post call.respond(HttpStatusCode.Unauthorized, ErrorResponse("invalid_token"))
            }
            if (AppId.fromId(call.request.headers[AppVersionHeaders.APP]) == AppId.TRACKER) {
                log.warn("ExpenseLog request from {} to report an AI reply refused", user.id)
                return@post call.respond(HttpStatusCode.Forbidden, ErrorResponse("wrong_app"))
            }
            val body = call.receive<AiReportDto>()
            if (listOf(body.reportId, body.sessionId, body.messageId).any { !CANONICAL_UUID.matches(it) }) {
                return@post call.respond(HttpStatusCode.BadRequest, ErrorResponse("invalid_request", "ids must be uuids"))
            }
            val replySha256 = body.replySha256?.lowercase()
            if (replySha256 != null && !SHA256_HEX.matches(replySha256)) {
                return@post call.respond(HttpStatusCode.BadRequest, ErrorResponse("invalid_request", "replySha256 must be SHA-256 hex"))
            }
            val reason = AiReportReason.fromId(body.reason)
                ?: return@post call.respond(HttpStatusCode.UnprocessableEntity, ErrorResponse("invalid_reason"))
            if (body.shownLanguage !in AiReplyReports.shownLanguages) {
                return@post call.respond(HttpStatusCode.UnprocessableEntity, ErrorResponse("invalid_language"))
            }
            if (!AiReplyReports.noteFits(body.note)) {
                return@post call.respond(HttpStatusCode.UnprocessableEntity, ErrorResponse("note_too_long"))
            }
            val report = AiReport(
                reportId = body.reportId,
                sessionId = body.sessionId,
                messageId = body.messageId,
                replySha256 = replySha256,
                reason = reason,
                shownLanguage = body.shownLanguage,
                note = AiReplyReports.normaliseNote(body.note),
            )
            when (store.report(user.id, user.audience, report)) {
                AiReportOutcome.Created ->
                    call.respond(HttpStatusCode.Created, AiReportReceipt(body.reportId, "created"))
                AiReportOutcome.AlreadyReported ->
                    call.respond(HttpStatusCode.OK, AiReportReceipt(body.reportId, "already_reported"))
                AiReportOutcome.NoSuchSession ->
                    call.respond(HttpStatusCode.NotFound, ErrorResponse("no_such_session"))
                AiReportOutcome.NoSuchMessage ->
                    call.respond(HttpStatusCode.NotFound, ErrorResponse("no_such_message"))
                AiReportOutcome.NotYours ->
                    call.respond(HttpStatusCode.Forbidden, ErrorResponse("not_your_session"))
                AiReportOutcome.NotAReply ->
                    call.respond(HttpStatusCode.UnprocessableEntity, ErrorResponse("not_a_reply"))
                AiReportOutcome.ReportIdTaken ->
                    call.respond(HttpStatusCode.Conflict, ErrorResponse("report_id_taken"))
            }
        }
    }
}

/**
 * A uuid as PostgreSQL's `uuid` type reads it, 8-4-4-4-12 hex digits. Stricter than [isUuid]:
 * Java's UUID.fromString takes "1-1-1-1-1", which the cast in the insert would refuse with a
 * 500.
 */
private val CANONICAL_UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

/** A SHA-256 as ReplyTranslation.keyOf writes it: 64 lowercase hex digits. */
private val SHA256_HEX = Regex("^[0-9a-f]{64}$")
