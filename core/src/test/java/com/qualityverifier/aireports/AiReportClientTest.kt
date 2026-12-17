package com.qualityverifier.aireports

import com.qualityverifier.data.aireports.AiReportClient
import com.qualityverifier.data.aireports.AiReportSend
import com.qualityverifier.data.auth.RefreshOutcome
import com.qualityverifier.data.auth.TokenProvider
import com.qualityverifier.data.auth.TokenStore
import com.qualityverifier.data.db.AiReplyReportEntity
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * `POST /v1/ai-reports` from the phone (v0.7.4, release scope row 102): what it sends, and what
 * each answer means for the report waiting on the phone.
 */
class AiReportClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun start() {
        server = MockWebServer().also { it.start() }
    }

    @After
    fun stop() {
        server.shutdown()
    }

    private object SignedIn : TokenStore {
        override fun accessToken() = "token"
        override fun refreshToken() = "refresh"
        override fun accessTokenExpiresAt() = Long.MAX_VALUE
        override fun userId(): String? = "u"
        override fun isTester() = false
        override fun setTester(value: Boolean) = Unit
        override fun save(accessToken: String, expiresInSeconds: Long, refreshToken: String, userId: String) = Unit
        override fun clear() = Unit
    }

    private fun client() = AiReportClient(
        client = OkHttpClient(),
        tokens = TokenProvider(store = SignedIn, refresher = { RefreshOutcome.Renewed("token", 900, "refresh", "u") }),
        baseUrl = server.url("/").toString(),
        json = Json { ignoreUnknownKeys = true },
    )

    private val report = AiReplyReportEntity(
        id = "cccccccc-0000-4000-8000-000000000102",
        sessionId = "aaaaaaaa-0000-4000-8000-000000000102",
        messageId = "bbbbbbbb-0000-4000-8000-000000000102",
        replySha256 = "a".repeat(64),
        reason = "offensive",
        shownLanguage = "sw",
        note = null,
        reportedAt = 1L,
    )

    @Test
    fun `row 102 - the report goes with the reply's hash and no audience`() = runTest {
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"reportId":"x","status":"created"}"""))
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"reportId":"x","status":"created"}"""))

        assertEquals(AiReportSend.ACCEPTED, client().send(report))
        assertEquals(AiReportSend.ACCEPTED, client().send(report.copy(note = "It told me to glue it.")))

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/ai-reports", request.path)
        assertEquals("Bearer token", request.getHeader("Authorization"))
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        // No note is no field, which the server reads as none.
        assertEquals(setOf("reportId", "sessionId", "messageId", "reason", "shownLanguage", "replySha256"), body.keys)
        assertEquals("\"${"a".repeat(64)}\"", body["replySha256"].toString())
        val withNote = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(
            setOf("reportId", "sessionId", "messageId", "reason", "shownLanguage", "note", "replySha256"),
            withNote.keys,
        )
    }

    @Test
    fun `row 102 - each answer keeps or drops the report as the server means it`() = runTest {
        val cases = listOf(
            MockResponse().setResponseCode(201) to AiReportSend.ACCEPTED,
            MockResponse().setResponseCode(200) to AiReportSend.ACCEPTED,
            MockResponse().setResponseCode(404).setBody("""{"error":"no_such_message"}""") to AiReportSend.NOT_YET,
            MockResponse().setResponseCode(404).setBody("""{"error":"no_such_session"}""") to AiReportSend.NOT_YET,
            MockResponse().setResponseCode(403).setBody("""{"error":"not_your_session"}""") to AiReportSend.REFUSED,
            MockResponse().setResponseCode(403).setBody("""{"error":"terms_required"}""") to AiReportSend.UNREACHABLE,
            MockResponse().setResponseCode(422).setBody("""{"error":"note_too_long"}""") to AiReportSend.REFUSED,
            MockResponse().setResponseCode(409).setBody("""{"error":"report_id_taken"}""") to AiReportSend.REFUSED,
            MockResponse().setResponseCode(426).setBody("""{"error":"upgrade_required"}""") to AiReportSend.UNREACHABLE,
            MockResponse().setResponseCode(400).setBody("""{"error":"invalid_request"}""") to AiReportSend.REFUSED,
            MockResponse().setResponseCode(503) to AiReportSend.UNREACHABLE,
        )
        cases.forEach { (response, expected) ->
            server.enqueue(response)
            assertEquals("HTTP ${response.status}", expected, client().send(report))
        }
        // A proxy's 408 and 429 mean "later". Checked on the rule itself: OkHttp retries a 408 on
        // its own, which a queue of canned answers cannot follow.
        assertEquals(AiReportSend.UNREACHABLE, AiReportClient.outcomeOf(408) { "" })
        assertEquals(AiReportSend.UNREACHABLE, AiReportClient.outcomeOf(429) { "" })
    }

    @Test
    fun `row 102 - no connection keeps the report`() = runTest {
        server.shutdown()
        assertEquals(AiReportSend.UNREACHABLE, client().send(report))
    }
}
