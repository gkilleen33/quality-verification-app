package com.qualityverifier.server

import com.qualityverifier.data.prompts.PromptRepository
import com.qualityverifier.domain.AppVersionHeaders
import com.qualityverifier.domain.Audience
import com.qualityverifier.domain.Role
import com.qualityverifier.server.auth.AccessTokens
import com.qualityverifier.server.blobs.BlobStore
import com.qualityverifier.server.chat.ClaudeClient
import com.qualityverifier.server.db.AiReport
import com.qualityverifier.server.db.AiReportOutcome
import com.qualityverifier.server.db.AiReportStore
import com.qualityverifier.server.db.AuthStore
import com.qualityverifier.server.db.ChatStore
import com.qualityverifier.server.db.Credentials
import com.qualityverifier.server.db.RegisterOutcome
import com.qualityverifier.server.db.Registration
import com.qualityverifier.server.db.StoredRefresh
import com.qualityverifier.server.db.UserRow
import com.qualityverifier.text.ReplyTranslation
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientContentNegotiation
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Duration
import java.time.Instant

/**
 * "Report a problem" under a reply Claude wrote (V48, release scope row 102). The store's rule,
 * the account's own session, not deleted on the phone, and a reply Claude wrote, found by the
 * phone's id or by its text, is in its SQL, which V48's self-test runs; [FakeReports] states the
 * same rule in memory. Nothing here reaches Claude: the Claude client and chat store in this
 * harness fail the test if called.
 */
class AiReportRouteTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `row 102 - a report on the account's own reply is stored once`() = testApplication {
        val store = FakeReports()
        val app = withReports(store)

        val response = app.post("/v1/ai-reports") {
            auth(MAKER); body(REPORT_ONE, MAKER_SESSION, MAKER_REPLY, note = "  It told me to use glue on a loose joint.  ")
        }

        assertEquals(HttpStatusCode.Created, response.status)
        assertTrue(response.bodyAsText().contains("\"status\":\"created\""))
        val stored = store.rows.single()
        assertEquals(REPORT_ONE, stored.report.reportId)
        assertEquals(MAKER, stored.userId)
        assertEquals(MAKER_REPLY, stored.replyId)
        // From the account's row, never from the body.
        assertEquals(Audience.FUNDI, stored.audience)
        assertEquals("wrong", stored.report.reason.id)
        assertEquals("sw", stored.report.shownLanguage)
        assertEquals("It told me to use glue on a loose joint.", stored.report.note)
    }

    @Test
    fun `row 102 - a reply the phone holds under its own id is found by its text`() = testApplication {
        // A reply the phone received after its own turn is stored under an id the phone made;
        // the server's id for it is different (ReplyTranslation.keyOf). The hash names it.
        val store = FakeReports()
        val app = withReports(store)

        val response = app.post("/v1/ai-reports") {
            auth(MAKER); body(REPORT_ONE, MAKER_SESSION, PHONE_REPLY_ID, sha = ReplyTranslation.keyOf(MAKER_REPLY_TEXT).uppercase())
        }
        val unknown = app.post("/v1/ai-reports") {
            auth(MAKER); body(REPORT_TWO, MAKER_SESSION, UNKNOWN, sha = ReplyTranslation.keyOf("Some other words."))
        }
        val badHash = app.post("/v1/ai-reports") {
            auth(MAKER); body(REPORT_TWO, MAKER_SESSION, UNKNOWN, sha = "not-a-hash")
        }

        assertEquals(HttpStatusCode.Created, response.status)
        assertEquals(MAKER_REPLY, store.rows.single().replyId)
        assertEquals(HttpStatusCode.NotFound, unknown.status)
        assertTrue(unknown.bodyAsText().contains("no_such_message"))
        assertEquals(HttpStatusCode.BadRequest, badHash.status)
    }

    @Test
    fun `row 102 - a second report on the same reply stores nothing new and answers as before`() = testApplication {
        val store = FakeReports()
        val app = withReports(store)
        app.post("/v1/ai-reports") { auth(MAKER); body(REPORT_ONE, MAKER_SESSION, MAKER_REPLY) }

        // The same report sent again after a lost reply.
        val again = app.post("/v1/ai-reports") { auth(MAKER); body(REPORT_ONE, MAKER_SESSION, MAKER_REPLY) }
        // A new report, with its own id, on the reply already reported, named by its text.
        val second = app.post("/v1/ai-reports") {
            auth(MAKER); body(REPORT_TWO, MAKER_SESSION, PHONE_REPLY_ID, reason = "offensive", sha = ReplyTranslation.keyOf(MAKER_REPLY_TEXT))
        }

        assertEquals(HttpStatusCode.OK, again.status)
        assertEquals(HttpStatusCode.OK, second.status)
        assertTrue(second.bodyAsText().contains("\"status\":\"already_reported\""))
        assertEquals(1, store.rows.size)
        assertEquals("wrong", store.rows.single().report.reason.id)
    }

    @Test
    fun `row 102 - a report on another account's session is refused`() = testApplication {
        val store = FakeReports()
        val app = withReports(store)

        val response = app.post("/v1/ai-reports") { auth(KAGUA_BUYER); body(REPORT_ONE, MAKER_SESSION, MAKER_REPLY) }
        val deleted = app.post("/v1/ai-reports") { auth(MAKER); body(REPORT_TWO, DELETED_SESSION, DELETED_REPLY) }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertTrue(response.bodyAsText().contains("not_your_session"))
        // The account's own session, deleted on the phone, is no longer its to report on.
        assertEquals(HttpStatusCode.Forbidden, deleted.status)
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun `row 102 - a manager cannot report a worker's assessment`() = testApplication {
        // The manager runs the studio the worker's piece is labelled for (V34), and may add its
        // own assessment of the piece; the worker's assessment stays the worker's.
        val store = FakeReports()
        val app = withReports(store)

        val response = app.post("/v1/ai-reports") { auth(MANAGER); body(REPORT_ONE, MAKER_SESSION, MAKER_REPLY) }
        val own = app.post("/v1/ai-reports") { auth(MANAGER); body(REPORT_TWO, MANAGER_SESSION, MANAGER_REPLY) }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals(HttpStatusCode.Created, own.status)
        assertEquals(listOf(MANAGER), store.rows.map { it.userId })
    }

    @Test
    fun `row 102 - a report on a message the user wrote is refused`() = testApplication {
        val store = FakeReports()
        val app = withReports(store)

        val response = app.post("/v1/ai-reports") {
            auth(MAKER); body(REPORT_ONE, MAKER_SESSION, MAKER_QUESTION, sha = ReplyTranslation.keyOf(MAKER_QUESTION_TEXT))
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertTrue(response.bodyAsText().contains("not_a_reply"))
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun `row 102 - a session or reply the server does not have yet is not found`() = testApplication {
        val store = FakeReports()
        val app = withReports(store)

        val noSession = app.post("/v1/ai-reports") { auth(MAKER); body(REPORT_ONE, UNKNOWN, MAKER_REPLY) }
        val noMessage = app.post("/v1/ai-reports") { auth(MAKER); body(REPORT_ONE, MAKER_SESSION, UNKNOWN) }

        assertEquals(HttpStatusCode.NotFound, noSession.status)
        assertTrue(noSession.bodyAsText().contains("no_such_session"))
        assertEquals(HttpStatusCode.NotFound, noMessage.status)
        assertTrue(noMessage.bodyAsText().contains("no_such_message"))
        assertTrue(store.rows.isEmpty())
    }

    @Test
    fun `row 102 - an unknown reason or a note over 1000 characters is refused`() = testApplication {
        val store = FakeReports()
        val app = withReports(store)

        val reason = app.post("/v1/ai-reports") { auth(MAKER); body(REPORT_ONE, MAKER_SESSION, MAKER_REPLY, reason = "rude") }
        val language = app.post("/v1/ai-reports") { auth(MAKER); body(REPORT_ONE, MAKER_SESSION, MAKER_REPLY, language = "fr") }
        val long = app.post("/v1/ai-reports") {
            auth(MAKER); body(REPORT_ONE, MAKER_SESSION, MAKER_REPLY, note = "a".repeat(1001))
        }
        // Java's UUID.fromString takes this; PostgreSQL's uuid would not.
        val shortId = app.post("/v1/ai-reports") { auth(MAKER); body("1-1-1-1-1", MAKER_SESSION, MAKER_REPLY) }
        assertEquals(HttpStatusCode.UnprocessableEntity, reason.status)
        assertEquals(HttpStatusCode.UnprocessableEntity, language.status)
        assertEquals(HttpStatusCode.UnprocessableEntity, long.status)
        assertTrue(long.bodyAsText().contains("note_too_long"))
        assertEquals(HttpStatusCode.BadRequest, shortId.status)
        assertTrue(store.rows.isEmpty())

        // Counted as PostgreSQL counts them: 1,000 emoji are 2,000 UTF-16 units and fit.
        val emoji = app.post("/v1/ai-reports") {
            auth(MAKER); body(REPORT_ONE, MAKER_SESSION, MAKER_REPLY, note = "😡".repeat(1000))
        }
        assertEquals(HttpStatusCode.Created, emoji.status)
    }

    @Test
    fun `row 102 - an ExpenseLog account cannot report`() = testApplication {
        // ExpenseLog signs in with the Fundi Bora account (V33), so only its app header tells it apart.
        val store = FakeReports()
        val app = withReports(store)

        val response = app.post("/v1/ai-reports") {
            auth(MAKER); header(AppVersionHeaders.APP, "tracker"); body(REPORT_ONE, MAKER_SESSION, MAKER_REPLY)
        }
        val fromFundiBora = app.post("/v1/ai-reports") {
            auth(MAKER); header(AppVersionHeaders.APP, "fundi"); body(REPORT_ONE, MAKER_SESSION, MAKER_REPLY)
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertTrue(response.bodyAsText().contains("wrong_app"))
        assertEquals(HttpStatusCode.Created, fromFundiBora.status)
    }

    @Test
    fun `row 102 - the body cannot name an audience, and a report needs a token`() = testApplication {
        val store = FakeReports()
        val app = withReports(store)

        val withAudience = app.post("/v1/ai-reports") {
            auth(KAGUA_BUYER)
            contentType(ContentType.Application.Json)
            setBody(
                """{"reportId":"$REPORT_ONE","sessionId":"$BUYER_SESSION","messageId":"$BUYER_REPLY",""" +
                    """"reason":"wrong","shownLanguage":"en","audience":"fundi"}""",
            )
        }
        val anonymous = app.post("/v1/ai-reports") { body(REPORT_ONE, BUYER_SESSION, BUYER_REPLY) }

        assertEquals(HttpStatusCode.BadRequest, withAudience.status)
        assertEquals(HttpStatusCode.Unauthorized, anonymous.status)
        assertTrue(store.rows.isEmpty())

        val kagua = app.post("/v1/ai-reports") { auth(KAGUA_BUYER); body(REPORT_ONE, BUYER_SESSION, BUYER_REPLY, language = "en") }
        assertEquals(HttpStatusCode.Created, kagua.status)
        assertEquals(Audience.BUYER, store.rows.single().audience)
    }

    @Test
    fun `row 102 - an unreadable report or a failure on its route logs no note`() {
        assertTrue(carriesReportNotes("/v1/ai-reports"))
        assertTrue(carriesReportNotes("/v1/%61i-reports"))
        assertFalse(carriesReportNotes("/v1/chat"))
    }

    // ---------------------------------------------------------------- harness

    private fun ApplicationTestBuilder.withReports(store: FakeReports) = run {
        application {
            module(
                version = "test",
                database = null,
                auth = Auth(Accounts, AccessTokens(KEY)),
                chat = Chat(
                    Stub(ChatStore::class.java).instance,
                    BlobStore(folder.newFolder()),
                    Stub(ClaudeClient::class.java).instance,
                    Stub(PromptRepository::class.java).instance,
                    NoFeedback,
                    aiReports = store,
                ),
            )
        }
        createClient { install(ClientContentNegotiation) { json() } }
    }

    private fun io.ktor.client.request.HttpRequestBuilder.auth(userId: String) {
        header(HttpHeaders.Authorization, "Bearer ${AccessTokens(KEY).issue(userId).token}")
    }

    private fun io.ktor.client.request.HttpRequestBuilder.body(
        reportId: String,
        sessionId: String,
        messageId: String,
        reason: String = "wrong",
        language: String = "sw",
        note: String? = null,
        sha: String? = null,
    ) {
        contentType(ContentType.Application.Json)
        val noteField = note?.let { ""","note":"$it"""" }.orEmpty()
        val shaField = sha?.let { ""","replySha256":"$it"""" }.orEmpty()
        setBody(
            """{"reportId":"$reportId","sessionId":"$sessionId","messageId":"$messageId",""" +
                """"reason":"$reason","shownLanguage":"$language"$noteField$shaField}""",
        )
    }

    /** A stored report, with the server's id of the reply it was found to be about. */
    private data class Stored(val userId: String, val audience: Audience, val report: AiReport, val replyId: String)

    private data class Message(val sessionId: String, val role: Role, val text: String)

    /** PostgresAiReportStore's rule in memory: insert with the checks, then say why not. */
    private class FakeReports : AiReportStore {
        val rows = mutableListOf<Stored>()

        private val sessions = mapOf(
            MAKER_SESSION to MAKER,
            MANAGER_SESSION to MANAGER,
            BUYER_SESSION to KAGUA_BUYER,
            DELETED_SESSION to MAKER,
        )
        private val deleted = setOf(DELETED_SESSION)
        private val messages = mapOf(
            MAKER_QUESTION to Message(MAKER_SESSION, Role.USER, MAKER_QUESTION_TEXT),
            MAKER_REPLY to Message(MAKER_SESSION, Role.ASSISTANT, MAKER_REPLY_TEXT),
            MANAGER_REPLY to Message(MANAGER_SESSION, Role.ASSISTANT, "The rail is square."),
            BUYER_REPLY to Message(BUYER_SESSION, Role.ASSISTANT, "The legs are sound."),
            DELETED_REPLY to Message(DELETED_SESSION, Role.ASSISTANT, "The top is cupped."),
        )

        /** INSERT_REPORT's lateral join: the session's reply with this id, else the first with this text. */
        private fun replyFor(report: AiReport): String? {
            val replies = messages.filter { (_, m) -> m.sessionId == report.sessionId && m.role == Role.ASSISTANT }
            return replies.keys.firstOrNull { it == report.messageId }
                ?: replies.entries.firstOrNull { ReplyTranslation.keyOf(it.value.text) == report.replySha256 }?.key
        }

        override suspend fun report(userId: String, audience: Audience, report: AiReport): AiReportOutcome {
            val owner = sessions[report.sessionId]
            val reply = replyFor(report)
            val allowed = owner == userId && report.sessionId !in deleted && reply != null
            val conflict = rows.any { it.report.reportId == report.reportId } ||
                rows.any { it.userId == userId && it.replyId == reply }
            if (allowed && !conflict) {
                rows += Stored(userId, audience, report, reply!!)
                return AiReportOutcome.Created
            }
            val held = rows.any {
                it.userId == userId &&
                    (it.report.reportId == report.reportId || (it.report.sessionId == report.sessionId && it.replyId == reply))
            }
            if (held) return AiReportOutcome.AlreadyReported
            return when {
                owner == null -> AiReportOutcome.NoSuchSession
                owner != userId || report.sessionId in deleted -> AiReportOutcome.NotYours
                reply != null -> AiReportOutcome.ReportIdTaken
                messages[report.messageId]?.sessionId == report.sessionId -> AiReportOutcome.NotAReply
                else -> AiReportOutcome.NoSuchMessage
            }
        }
    }

    private object Accounts : AuthStore {
        override suspend fun register(registration: Registration) = RegisterOutcome.InviteUnusable
        override suspend fun findUser(userId: String) = UserRow(
            userId, "Wanjirũ", "individual", null, disabled = false,
            audience = if (userId == KAGUA_BUYER) Audience.BUYER else Audience.FUNDI,
        )
        override suspend fun issueRefresh(userId: String, token: String, expiresAt: Instant, userAgent: String?, replaces: String?) = "r"
        override suspend fun findRefresh(token: String): StoredRefresh? = null
        override suspend fun revokeChain(userId: String) = 0
        override suspend fun credentialsForPhone(phone: String): List<Credentials> = emptyList()
        override suspend fun recordFailedSignIn(userId: String, lockFor: Duration, threshold: Int) = 0
        override suspend fun clearFailedSignIns(userId: String) = Unit
        override suspend fun passwordHashFor(userId: String): String? = null
        override suspend fun setPasswordHash(userId: String, passwordHash: String) = Unit
        override suspend fun markAccountDeleted(userId: String) = Unit
    }

    private companion object {
        const val KEY = "a-signing-key-long-enough-to-be-real"
        const val MAKER = "11111111-2222-3333-4444-555555555555"
        const val MANAGER = "11111111-2222-3333-4444-666666666666"
        const val KAGUA_BUYER = "11111111-2222-3333-4444-777777777777"
        const val MAKER_SESSION = "aaaaaaaa-2222-3333-4444-555555555555"
        const val MANAGER_SESSION = "aaaaaaaa-2222-3333-4444-666666666666"
        const val BUYER_SESSION = "aaaaaaaa-2222-3333-4444-777777777777"
        const val DELETED_SESSION = "aaaaaaaa-2222-3333-4444-888888888888"
        const val MAKER_QUESTION = "bbbbbbbb-2222-3333-4444-555555555550"
        const val MAKER_REPLY = "bbbbbbbb-2222-3333-4444-555555555551"
        /** The phone's own id for [MAKER_REPLY], which the server never saw. */
        const val PHONE_REPLY_ID = "eeeeeeee-2222-3333-4444-555555555551"
        const val MANAGER_REPLY = "bbbbbbbb-2222-3333-4444-666666666661"
        const val BUYER_REPLY = "bbbbbbbb-2222-3333-4444-777777777771"
        const val DELETED_REPLY = "bbbbbbbb-2222-3333-4444-888888888881"
        const val REPORT_ONE = "cccccccc-2222-3333-4444-555555555551"
        const val REPORT_TWO = "cccccccc-2222-3333-4444-555555555552"
        const val UNKNOWN = "dddddddd-2222-3333-4444-000000000000"
        const val MAKER_QUESTION_TEXT = "Is the joint sound?"
        const val MAKER_REPLY_TEXT = "The mortise is loose. Glue and clamp it."
    }
}
