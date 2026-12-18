package com.qualityverifier.server

import com.qualityverifier.data.chat.AnthropicRequest
import com.qualityverifier.data.prompts.PromptRepository
import com.qualityverifier.domain.AppId
import com.qualityverifier.domain.AppVersionHeaders
import com.qualityverifier.domain.Attachment
import com.qualityverifier.domain.Audience
import com.qualityverifier.domain.ChatMessage
import com.qualityverifier.domain.ItemType
import com.qualityverifier.domain.Role
import com.qualityverifier.domain.VersionPolicy
import com.qualityverifier.domain.WorkPart
import com.qualityverifier.domain.WorkerSlot
import com.qualityverifier.server.auth.AccessTokens
import com.qualityverifier.server.blobs.BlobStore
import com.qualityverifier.server.chat.ClaudeClient
import com.qualityverifier.server.chat.ClaudeResult
import com.qualityverifier.server.chat.TokenUsage
import com.qualityverifier.server.chat.UpstreamError
import com.qualityverifier.server.db.ChatStore
import com.qualityverifier.server.routes.SessionLocation
import com.qualityverifier.server.db.SessionAccess
import com.qualityverifier.server.db.StoredReply
import com.qualityverifier.server.routes.ChatRequest
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientContentNegotiation
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

/**
 * The chat route's decisions, none of which need Postgres to state.
 *
 * Every one of these is a case where getting it wrong costs money or leaks data rather
 * than throwing: paying twice for a retried turn, assessing eight photos as if they were
 * nine, or letting one customer post into another's assessment.
 */
class ChatRouteTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `an account at its daily limit is refused before Claude is called`() = testApplication {
        // The point of the quota is the request that never happens. A 429 after paying for
        // the assessment would be a worse outcome than no quota at all.
        val store = FakeChatStore(access = SessionAccess.DailyLimitReached(20))
        val claude = FakeClaude(ClaudeResult.Success("should never be reached", TokenUsage(0, 0, 0, 0), "m"))
        val app = withChat(store, claude)

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(request())
        }

        assertEquals(HttpStatusCode.TooManyRequests, response.status)
        assertTrue(response.bodyAsText().contains("daily_limit_reached"))
        assertEquals("nothing may be spent on a refused assessment", 0, claude.calls)
        assertEquals(0, store.assistantTurns)
    }

    @Test
    fun `the refusal names the limit, so the app can say the number`() = testApplication {
        val app = withChat(
            FakeChatStore(access = SessionAccess.DailyLimitReached(7)),
            FakeClaude(ClaudeResult.Success("x", TokenUsage(0, 0, 0, 0), "m")),
        )

        val body = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(request())
        }.bodyAsText()

        assertTrue(body, body.contains("7"))
    }

    @Test
    fun `an assessment already under way is never refused`() = testApplication {
        // created = false means the session existed. Whatever today's count is, the earlier
        // turns are already paid for and stopping here would waste them and strand somebody
        // mid-assessment in a workshop.
        val store = FakeChatStore(access = SessionAccess.Ok(created = false))
        val claude = FakeClaude(ClaudeResult.Success("carrying on", TokenUsage(10, 5, 0, 0), "m"))
        val app = withChat(store, claude, dailyLimit = 1)

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(request())
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(1, claude.calls)
    }

    @Test
    fun `both limits reach the store, so it can pick by account`() = testApplication {
        // The choice is made inside the transaction that counts, because that is where the
        // account is already being read — the route holds a token, not a profile. So the
        // route's job is only to hand both numbers down, and this checks it does.
        val store = FakeChatStore()
        val app = withChat(
            store,
            FakeClaude(ClaudeResult.Success("ok", TokenUsage(0, 0, 0, 0), "m")),
            dailyLimit = 20,
            testerLimit = 50,
        )

        app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(request())
        }

        assertEquals(20, store.sawDailyLimit)
        assertEquals(50, store.sawTesterDailyLimit)
    }

    // The allowance follows the endpoint, like the prompt does. A fundi works through
    // everything that came off the bench and re-assesses yesterday's repairs, so the
    // customer number would stop them before lunch.
    @Test
    fun `the fundi endpoint sends the fundi allowance, not the customer one`() = testApplication {
        val store = FakeChatStore()
        val app = withChat(
            store,
            FakeClaude(ClaudeResult.Success("ok", TokenUsage(0, 0, 0, 0), "m")),
            dailyLimit = 20,
            fundiLimit = 100,
            accountAudience = Audience.FUNDI,
        )

        app.post("/v1/fundi/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(request())
        }

        assertEquals(100, store.sawDailyLimit)
    }

    @Test
    fun `Kagua's endpoint is unaffected by the fundi allowance`() = testApplication {
        val store = FakeChatStore()
        val app = withChat(
            store,
            FakeClaude(ClaudeResult.Success("ok", TokenUsage(0, 0, 0, 0), "m")),
            dailyLimit = 20,
            fundiLimit = 100,
        )

        app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(request())
        }

        assertEquals(20, store.sawDailyLimit)
    }

    @Test
    fun `the configured limit is what reaches the store`() = testApplication {
        // Guards the plumbing rather than the policy: a limit that stops at the route and
        // never arrives is a quota that silently does nothing.
        val store = FakeChatStore()
        val app = withChat(store, FakeClaude(ClaudeResult.Success("ok", TokenUsage(0, 0, 0, 0), "m")), dailyLimit = 3)

        app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(request())
        }

        assertEquals(3, store.sawDailyLimit)
    }

    @Test
    fun `the default limit is twenty`() {
        // Written down in a test because it is a spend decision, not an implementation
        // detail: changing it should require saying so here.
        assertEquals(20, Config.DEFAULT_DAILY_ASSESSMENT_LIMIT)
        assertEquals(
            20,
            Config.fromEnvironment { null }.dailyAssessmentLimit,
        )
    }

    @Test
    fun `the limit can be overridden, and disabled outright`() {
        assertEquals(
            5,
            Config.fromEnvironment { if (it == "KAGUA_DAILY_ASSESSMENT_LIMIT") "5" else null }
                .dailyAssessmentLimit,
        )
        // Zero is the documented escape hatch for a demo. It must not silently fall back
        // to the default, which would make an intentional override look applied.
        assertEquals(
            0,
            Config.fromEnvironment { if (it == "KAGUA_DAILY_ASSESSMENT_LIMIT") "0" else null }
                .dailyAssessmentLimit,
        )
        // Nonsense falls back rather than disabling the quota: a typo in a unit file
        // should not quietly uncap spending.
        assertEquals(
            20,
            Config.fromEnvironment { if (it == "KAGUA_DAILY_ASSESSMENT_LIMIT") "twenty" else null }
                .dailyAssessmentLimit,
        )
    }

    @Test
    fun `the fundi limit is five customer allowances`() {
        // A spend decision, so it is written down here rather than only in a comment.
        assertEquals(5, Config.FUNDI_LIMIT_MULTIPLE)
        assertEquals(100, Config.fromEnvironment { null }.fundiDailyAssessmentLimit)
    }

    @Test
    fun `the fundi limit follows the customer limit, and can be overridden outright`() {
        // Derived rather than a hard 100, so retuning the customer number — which will
        // happen once there is spend data — carries the ratio with it.
        assertEquals(
            50,
            Config.fromEnvironment { if (it == "KAGUA_DAILY_ASSESSMENT_LIMIT") "10" else null }
                .fundiDailyAssessmentLimit,
        )
        // Disabling the quota disables it for both audiences: zero times five is zero.
        // A fundi allowance of 100 on a server the operator meant to uncap would be a
        // surprising cap to hit.
        assertEquals(
            0,
            Config.fromEnvironment { if (it == "KAGUA_DAILY_ASSESSMENT_LIMIT") "0" else null }
                .fundiDailyAssessmentLimit,
        )
        assertEquals(
            30,
            Config.fromEnvironment {
                if (it == "KAGUA_FUNDI_DAILY_ASSESSMENT_LIMIT") "30" else null
            }.fundiDailyAssessmentLimit,
        )
    }

    @Test
    fun `a turn is stored, sent upstream, and the reply returned`() = testApplication {
        val store = FakeChatStore()
        val claude = FakeClaude(ClaudeResult.Success("Here is the plan", TokenUsage(10, 5, 0, 900), "m"))
        val app = withChat(store, claude)

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(request())
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.bodyAsText(), response.bodyAsText().contains("Here is the plan"))
        assertEquals(1, claude.calls)
        assertEquals(1, store.assistantTurns)
        // Written on success too, not only on failure: this is what per-user quotas and
        // the bill are reconciled from.
        assertEquals(1, store.usageRows)
    }

    @Test
    fun `an assessment's location is recorded, and never sent upstream`() = testApplication {
        val store = FakeChatStore()
        val claude = FakeClaude(ClaudeResult.Success("Here is the plan", TokenUsage(), "m"))
        val app = withChat(store, claude)

        app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(request(latitude = 0.3476, longitude = 32.5825, accuracyM = 12.0))
        }

        assertEquals(1, store.locations.size)
        assertEquals(0.3476, store.locations.single().latitude, 1e-9)
        assertEquals(32.5825, store.locations.single().longitude, 1e-9)
        assertEquals(12.0, store.locations.single().accuracyMetres, 1e-9)
        // The guarantee that matters. history() selects id, role, text and created_at
        // from messages; a column on sessions is not in that query, so a coordinate
        // cannot reach the model. Asserted against the prompt and the conversation the
        // client was actually given.
        assertTrue(claude.lastSystemPrompt.orEmpty(), !claude.lastSystemPrompt.orEmpty().contains("32.58"))
        assertTrue(claude.lastHistoryText, !claude.lastHistoryText.contains("32.58"))
        assertTrue(claude.lastHistoryText, !claude.lastHistoryText.contains("0.3476"))
    }

    @Test
    fun `a turn with no location records nothing`() = testApplication {
        // The common case: switched off, or no fix indoors. It must not write a row and
        // must not fail the turn.
        val store = FakeChatStore()
        val app = withChat(store, FakeClaude(ClaudeResult.Success("ok", TokenUsage(), "m")))

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(request())
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(store.locations.isEmpty())
    }

    @Test
    fun `a partial or absurd location is dropped, not refused`() = testApplication {
        // Optional data on a turn somebody spent minutes taking photographs for. Failing
        // their assessment over a bad coordinate would be the wrong trade.
        val store = FakeChatStore()
        val app = withChat(store, FakeClaude(ClaudeResult.Success("ok", TokenUsage(), "m")))
        val cases = listOf(
            request(latitude = 0.3476, longitude = 32.5825),                       // no accuracy
            request(latitude = 0.3476, accuracyM = 12.0),                           // no longitude
            request(latitude = 91.0, longitude = 32.5825, accuracyM = 12.0),        // off the planet
            request(latitude = 0.3476, longitude = 32.5825, accuracyM = 0.0),       // no accuracy at all
            request(latitude = 0.3476, longitude = 32.5825, accuracyM = 9000.0),    // a district
        )
        // One application, five turns: each request() carries its own session id, and the
        // store accumulates, so a single assertion at the end covers all of them.
        for (body in cases) {
            val response = app.post("/v1/chat") {
                auth(); contentType(ContentType.Application.Json)
                setBody(body)
            }
            assertEquals("the turn must still succeed", HttpStatusCode.OK, response.status)
        }
        assertTrue("nothing should have been stored: ${store.locations}", store.locations.isEmpty())
    }

    // ------------------------------------------------------------ photo metadata (V25)

    /** A photo in a fresh blob store, so a turn naming it passes the missing-photo check. */
    private fun storedPhoto(): Pair<BlobStore, String> {
        val blobs = BlobStore(folder.newFolder())
        val bytes = "a photograph of a chair leg".toByteArray()
        val sha = BlobStore.hash(bytes)
        runBlocking { blobs.put(sha, bytes) }
        return blobs to sha
    }

    private fun cameraMeta() = buildJsonObject {
        put("taken_at", "2026-11-10T14:03:22")
        put("make", "samsung")
        put("model", "SM-A145F")
        put("iso", 200)
        put("body_serial", "R58T90ABCDE")
        put("gps_latitude", -1.2921)
        put("gps_longitude", 36.8219)
    }

    @Test
    fun `a photo's metadata reaches the store with its hash`() = testApplication {
        val (blobs, sha) = storedPhoto()
        val store = FakeChatStore()
        val app = withChat(store, FakeClaude(ClaudeResult.Success("ok", TokenUsage(), "m")), blobs = blobs)

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(
                request().copy(
                    blobs = listOf(sha),
                    // Upper case on the wire still names the same photo.
                    photoMeta = buildJsonObject { put(sha.uppercase(), cameraMeta()) },
                )
            )
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(mapOf(sha to cameraMeta()), store.sawPhotoMeta)
    }

    @Test
    fun `a turn without metadata stores none`() = testApplication {
        // Every v0.3.0 phone, and every turn with no photo.
        val (blobs, sha) = storedPhoto()
        val store = FakeChatStore()
        val app = withChat(store, FakeClaude(ClaudeResult.Success("ok", TokenUsage(), "m")), blobs = blobs)

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(request().copy(blobs = listOf(sha)))
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(emptyMap<String, JsonObject>(), store.sawPhotoMeta)
    }

    @Test
    fun `bad metadata is dropped and the turn goes ahead`() = testApplication {
        // Optional data on a turn somebody spent minutes on, as with the location: no shape
        // of photo_meta may cost the assessment.
        val (blobs, sha) = storedPhoto()
        val store = FakeChatStore()
        val claude = FakeClaude(ClaudeResult.Success("ok", TokenUsage(), "m"))
        val app = withChat(store, claude, blobs = blobs)
        val other = "b".repeat(64)
        val cases = listOf(
            "\"nonsense\"",                                          // not an object
            "[1,2,3]",                                               // not an object either
            """{"$sha":"samsung"}""",                                // a photo's entry not an object
            """{"$sha":{"maker_note":"opaque"}}""",                  // only unknown keys
            """{"$sha":{"iso":"two hundred"}}""",                    // the wrong kind
            """{"$sha":{"artist":"${"x".repeat(5000)}"}}""",         // over the size bound
            """{"$other":{"make":"samsung"}}""",                     // a photo not in this turn
        )

        for (meta in cases) {
            val response = app.post("/v1/chat") {
                auth(); contentType(ContentType.Application.Json)
                setBody(TextContent(turnJson(sha, meta), ContentType.Application.Json))
            }
            assertEquals("photo_meta = ${meta.take(40)}", HttpStatusCode.OK, response.status)
            assertEquals("photo_meta = ${meta.take(40)}", emptyMap<String, JsonObject>(), store.sawPhotoMeta)
        }
        assertEquals(cases.size, claude.calls)
    }

    @Test
    fun `a value nested thousands deep is dropped and the turn goes ahead`() = testApplication {
        // toString() on a value this deep overflows the stack. The reader parses it without
        // recursing; nothing after it may recurse either, or the turn is a 500.
        val (blobs, sha) = storedPhoto()
        val store = FakeChatStore()
        val claude = FakeClaude(ClaudeResult.Success("ok", TokenUsage(), "m"))
        val app = withChat(store, claude, blobs = blobs)
        val depth = 10_000
        val deep = StringBuilder()
        repeat(depth) { deep.append("{\"a\":") }
        deep.append('1')
        repeat(depth) { deep.append('}') }
        val meta = """{"$sha":{"make":"samsung","a":$deep}}"""

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(TextContent(turnJson(sha, meta), ContentType.Application.Json))
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(mapOf(sha to buildJsonObject { put("make", "samsung") }), store.sawPhotoMeta)
        assertEquals(1, claude.calls)
    }

    @Test
    fun `the request to Claude is the same bytes with and without metadata`() = testApplication {
        // Prompt caching matches the request prefix byte for byte, and a broken cache raises
        // no error. The metadata goes to the attachment row and nowhere else, so the same
        // turn assembles to the same request whether or not the phone sent any.
        val (blobs, sha) = storedPhoto()
        val store = FakeChatStore(echoTurns = true)
        val claude = FakeClaude(ClaudeResult.Success("ok", TokenUsage(), "m"))
        val app = withChat(store, claude, blobs = blobs)
        val turn = request().copy(
            sessionId = "6f1c1c1e-0000-4000-8000-000000000001",
            messageId = "6f1c1c1e-0000-4000-8000-000000000002",
            blobs = listOf(sha),
        )

        app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(turn)
        }
        val withoutMeta = claude.lastRequestJson
        app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(turn.copy(photoMeta = buildJsonObject { put(sha, cameraMeta()) }))
        }
        val withMeta = claude.lastRequestJson

        assertEquals(cameraMeta(), store.sawPhotoMeta?.get(sha))
        assertTrue("the photo must be in the request: $withoutMeta", withoutMeta.contains("base64:"))
        assertEquals(withoutMeta, withMeta)
        listOf("SM-A145F", "R58T90ABCDE", "36.8219", "2026-11-10T14").forEach {
            assertTrue("$it reached the request", !withMeta.contains(it))
        }
    }

    @Test
    fun `row 102 - a stored report leaves the next request to Claude byte-identical`() = testApplication {
        // A report goes to its own table (V48) and nowhere else: no message, no column on a
        // session, nothing a request is assembled from. So the same turn assembles to the same
        // request before and after a report, and none of the report's words are in it.
        val store = FakeChatStore(echoTurns = true)
        val claude = FakeClaude(ClaudeResult.Success("ok", TokenUsage(), "m"))
        val reports = RecordingReports()
        val app = withChat(store, claude, aiReports = reports)
        val turn = request().copy(
            sessionId = "6f1c1c1e-0000-4000-8000-000000000011",
            messageId = "6f1c1c1e-0000-4000-8000-000000000012",
        )

        app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(turn)
        }
        val before = claude.lastRequestJson
        val turnsBefore = store.assistantTurns

        val accepted = app.post("/v1/ai-reports") {
            auth(); contentType(ContentType.Application.Json)
            setBody(
                """{"reportId":"6f1c1c1e-0000-4000-8000-000000000013","sessionId":"${turn.sessionId}",""" +
                    """"messageId":"6f1c1c1e-0000-4000-8000-000000000014","reason":"offensive","shownLanguage":"sw",""" +
                    """"note":"REPORT NOTE THAT MUST NOT REACH CLAUDE"}""",
            )
        }
        assertEquals(HttpStatusCode.Created, accepted.status)
        assertEquals(1, reports.stored.size)
        assertEquals("the report stored a turn", turnsBefore, store.assistantTurns)

        app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(turn)
        }
        val after = claude.lastRequestJson

        assertEquals(2, claude.calls)
        assertEquals(before, after)
        listOf("REPORT NOTE", "offensive", "Written by AI", "Report a problem").forEach {
            assertTrue("$it reached the request", !after.contains(it))
        }
    }

    /** Takes every report and keeps it, so a test can see one was stored. */
    private class RecordingReports : com.qualityverifier.server.db.AiReportStore {
        val stored = mutableListOf<com.qualityverifier.server.db.AiReport>()
        override suspend fun report(
            userId: String,
            audience: Audience,
            report: com.qualityverifier.server.db.AiReport,
        ): com.qualityverifier.server.db.AiReportOutcome {
            stored += report
            return com.qualityverifier.server.db.AiReportOutcome.Created
        }
    }

    @Test
    fun `an attachment carries only what a request is built from`() {
        // The domain type every request is assembled from. A field added here is a field
        // that can reach Claude; metadata belongs in the attachment row, not in this.
        val fields = Attachment::class.java.declaredFields
            .filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name }.toSet()
        assertEquals(setOf("id", "path", "mimeType"), fields)
    }

    @Test
    fun `a retried turn returns the stored reply without paying again`() = testApplication {
        // The phone retries when a response is lost. Calling upstream again would charge
        // for a full vision request to produce an answer we already have.
        val store = FakeChatStore(turnAlreadyStored = true, storedReply = StoredReply("m1", "already answered"))
        val claude = FakeClaude(ClaudeResult.Success("should not be called", TokenUsage(), null))
        val app = withChat(store, claude)

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(request())
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.bodyAsText().contains("already answered"))
        assertEquals("upstream must not be called again", 0, claude.calls)
    }

    @Test
    fun `a retried turn with no stored reply is attempted again`() = testApplication {
        // The other half: the turn is stored but the earlier attempt failed upstream, so
        // the customer is owed an answer rather than an echo.
        val store = FakeChatStore(turnAlreadyStored = true, storedReply = null)
        val claude = FakeClaude(ClaudeResult.Success("second attempt", TokenUsage(), null))
        val app = withChat(store, claude)

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(request())
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(1, claude.calls)
    }

    @Test
    fun `posting into another user's session answers 404, not 403`() = testApplication {
        // 403 would confirm the id exists, which is enough to enumerate sessions.
        val store = FakeChatStore(access = SessionAccess.NotYours)
        val claude = FakeClaude(ClaudeResult.Success("x", TokenUsage(), null))
        val app = withChat(store, claude)

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(request())
        }

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals(0, claude.calls)
    }

    // ---------------------------------------------------------------- a shop's tablet (row 12)
    //
    // Every customer's assessment on a shop's tablet belongs to the shop's account, so to
    // ensureSession an earlier customer's is "its own". A tablet that Android reopened on an
    // earlier screen would carry that conversation on. V39's shop_session_in_progress is the
    // only one a shop account may add a turn to.

    @Test
    fun `row 12 - a shop tablet's turn into an earlier customer's assessment answers 404`() = testApplication {
        val store = FakeChatStore(access = SessionAccess.Ok(created = false), inProgress = UUID.randomUUID().toString())
        val claude = FakeClaude(ClaudeResult.Success("the earlier customer's history, answered", TokenUsage(), null))
        val app = withChat(store, claude, accountShopMode = true)

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(request())
        }

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertTrue(response.bodyAsText().contains("no_such_session"))
        assertEquals("Claude must not be asked", 0, claude.calls)
        assertNull("nothing may be stored", store.lastTurnText)
    }

    @Test
    fun `row 12 - a shop tablet is never replayed an earlier customer's stored reply`() = testApplication {
        // The retry path: the turn is already stored and so is its reply. Handing it back would
        // show the next customer the earlier one's answer without a call to Claude.
        val store = FakeChatStore(
            access = SessionAccess.Ok(created = false),
            turnAlreadyStored = true,
            storedReply = StoredReply("m1", "the earlier customer's verdict"),
            inProgress = UUID.randomUUID().toString(),
        )
        val claude = FakeClaude(ClaudeResult.Success("x", TokenUsage(), null))
        val app = withChat(store, claude, accountShopMode = true)

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(request())
        }

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertFalse(response.bodyAsText().contains("earlier customer"))
        assertEquals(0, claude.calls)
    }

    @Test
    fun `row 12 - a shop tablet's ended or stale assessment takes no more turns`() = testApplication {
        // Nothing in progress: the newest has a tablet end, is marked deleted, or has not
        // changed for 30 minutes (V39).
        val store = FakeChatStore(access = SessionAccess.Ok(created = false), inProgress = null)
        val claude = FakeClaude(ClaudeResult.Success("x", TokenUsage(), null))
        val app = withChat(store, claude, accountShopMode = true)

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(request())
        }

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals(0, claude.calls)
    }

    @Test
    fun `row 12 - a shop tablet carries on the assessment in progress`() = testApplication {
        val turn = request()
        val store = FakeChatStore(access = SessionAccess.Ok(created = false), inProgress = turn.sessionId)
        val claude = FakeClaude(ClaudeResult.Success("the next step", TokenUsage(), null))
        val app = withChat(store, claude, accountShopMode = true)

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(turn)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(1, claude.calls)
    }

    @Test
    fun `row 12 - a shop tablet's retry in the assessment in progress is still replayed`() = testApplication {
        val turn = request()
        val store = FakeChatStore(
            access = SessionAccess.Ok(created = false),
            turnAlreadyStored = true,
            storedReply = StoredReply("m1", "already answered"),
            inProgress = turn.sessionId,
        )
        val claude = FakeClaude(ClaudeResult.Success("should not be called", TokenUsage(), null))
        val app = withChat(store, claude, accountShopMode = true)

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(turn)
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.bodyAsText().contains("already answered"))
        assertEquals(0, claude.calls)
    }

    @Test
    fun `row 12 - a shop tablet's first turn starts a new assessment`() = testApplication {
        // Nothing is in progress until the first turn creates it.
        val store = FakeChatStore(access = SessionAccess.Ok(created = true), inProgress = null)
        val claude = FakeClaude(ClaudeResult.Success("the photo plan", TokenUsage(), null))
        val app = withChat(store, claude, accountShopMode = true)

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(request())
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(1, claude.calls)
    }

    @Test
    fun `row 12 - a personal Kagua account carries on its own earlier assessment as before`() = testApplication {
        val store = FakeChatStore(access = SessionAccess.Ok(created = false), inProgress = null)
        val claude = FakeClaude(ClaudeResult.Success("a follow-up answer", TokenUsage(), null))
        val app = withChat(store, claude)

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(request())
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(1, claude.calls)
    }

    @Test
    fun `a missing photo is refused before anything is spent upstream`() = testApplication {
        // Dropping it silently would produce an assessment of eight photos that reads as
        // if it were of nine, and the customer would never learn which was ignored.
        val store = FakeChatStore()
        val claude = FakeClaude(ClaudeResult.Success("x", TokenUsage(), null))
        val app = withChat(store, claude)

        val absent = "a".repeat(64)
        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(request().copy(blobs = listOf(absent)))
        }

        assertEquals(HttpStatusCode.Conflict, response.status)
        val body = response.bodyAsText()
        assertTrue(body, body.contains("missing_blobs"))
        assertTrue("the phone needs to know which", body.contains(absent))
        assertEquals(0, claude.calls)
    }

    @Test
    fun `upstream failures map to a status the phone can act on, and are still billed`() {
        val cases = mapOf(
            UpstreamError.RATE_LIMIT to HttpStatusCode.TooManyRequests,
            UpstreamError.OVERLOADED to HttpStatusCode.ServiceUnavailable,
            UpstreamError.AUTH to HttpStatusCode.ServiceUnavailable,
            UpstreamError.NETWORK to HttpStatusCode.GatewayTimeout,
            UpstreamError.SERVER to HttpStatusCode.BadGateway,
            UpstreamError.REQUEST to HttpStatusCode.InternalServerError,
        )
        // One application per case: a testApplication block installs its module once.
        for ((error, expected) in cases) {
            testApplication {
                val store = FakeChatStore()
                val app = withChat(
                    store,
                    FakeClaude(ClaudeResult.Failure(error, "upstream said something private")),
                )
                val response = app.post("/v1/chat") {
                    auth(); contentType(ContentType.Application.Json); setBody(request())
                }
                assertEquals("for $error", expected, response.status)
                // A failed call can still have burned tokens.
                assertEquals("for $error", 1, store.usageRows)
                // The upstream message can name a model, a quota or an account.
                assertTrue(
                    "leaked the upstream message for $error",
                    !response.bodyAsText().contains("something private"),
                )
            }
        }
    }

    @Test
    fun `a verdict in the reply is recorded so the reports list can badge it`() = testApplication {
        val store = FakeChatStore()
        val reply = """
            The frame is sound.

            ```qv-verdict
            {"verdict":"fair","language":"sw","headline":"Imara kwa ujumla","defects":[]}
            ```
        """.trimIndent()
        val app = withChat(store, FakeClaude(ClaudeResult.Success(reply, TokenUsage(), null)))

        app.post("/v1/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        assertEquals("fair", store.lastVerdictLevel)
        assertEquals("sw", store.lastVerdictLanguage)
        // The headline is a better preview than the opening words of the prose.
        assertEquals("Imara kwa ujumla", store.lastPreview)
    }

    // ----------------------------------------------------- the defect count (V15)

    // Fundi Bora's replies come in two shapes: today's, where every problem is a finding
    // and again a verdict defect, and one list, where the findings carry the consequence
    // and the verdict lists no defects. The count is the problems of the session's newest
    // diagnosis read with its newest verdict, so both shapes and both kinds of follow-up
    // count right. Kagua's is the verdict's defects, untouched.

    @Test
    fun `Kagua's count is its verdict's defects`() = testApplication {
        val store = FakeChatStore()
        val app = withChat(store, FakeClaude(ClaudeResult.Success(todayShape, TokenUsage(), null)))

        app.post("/v1/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        assertEquals(2, store.lastDefectCount)
    }

    @Test
    fun `Fundi Bora's count in today's shape is the verdict's defects, as before`() = testApplication {
        // Three findings beside two defects, so a count of the findings would show.
        val store = FakeChatStore()
        val app = fundiChat(store, todayShape)

        app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        assertEquals("fair", store.lastVerdictLevel)
        assertEquals(2, store.lastDefectCount)
    }

    @Test
    fun `Fundi Bora's count in the one-list shape is the findings`() = testApplication {
        val store = FakeChatStore()
        val app = fundiChat(store, oneListShape)

        app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        assertEquals("fair", store.lastVerdictLevel)
        assertEquals(2, store.lastDefectCount)
    }

    @Test
    fun `a follow-up that resends only the verdict keeps the count of the diagnosis before it`() = testApplication {
        val store = FakeChatStore(storedHistory = earlierEvaluation())
        val app = fundiChat(store, "```qv-verdict\n{\"verdict\":\"fair\",\"headline\":\"Still the joint\"}\n```")

        app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        assertEquals("fair", store.lastVerdictLevel)
        assertEquals(2, store.lastDefectCount)
    }

    @Test
    fun `a follow-up that resends only the diagnosis changes the count of the verdict before it`() = testApplication {
        val store = FakeChatStore(storedHistory = earlierEvaluation())
        val app = fundiChat(store, oneFindingDiagnosis)

        app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        // No verdict in the reply, so no level to write: the store updates the count of
        // the one already recorded.
        assertNull(store.lastVerdictLevel)
        assertEquals(1, store.lastDefectCount)
    }

    @Test
    fun `a session with a diagnosis and no verdict keeps no count`() = testApplication {
        // Diagnose, a new problem, a fix check: partial checks stay out of the two rates.
        val store = FakeChatStore()
        val app = fundiChat(store, oneFindingDiagnosis)

        app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        assertEquals(1, store.assistantTurns)
        assertNull(store.lastDefectCount)
    }

    @Test
    fun `a sound verdict in today's shape counts the cosmetic finding beside it`() = testApplication {
        // Cosmetic findings count against first time clean (Nathan, 11 November 2026).
        val store = FakeChatStore()
        val app = fundiChat(store, todaySoundShape)

        app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        assertEquals("sound", store.lastVerdictLevel)
        assertEquals(1, store.lastDefectCount)
    }

    @Test
    fun `a sound verdict-only follow-up in today's shape counts zero, not the old findings`() = testApplication {
        // The diagnosis before it is older than this verdict, which cleared its problems,
        // so its findings are not the count.
        val store = FakeChatStore(
            storedHistory = listOf(
                ChatMessage("u1", Role.USER, "Evaluate this table."),
                ChatMessage("a1", Role.ASSISTANT, todayShape),
                ChatMessage("u2", Role.USER, "I closed the joint and sanded the top."),
            ),
        )
        val app = fundiChat(store, "```qv-verdict\n{\"verdict\":\"sound\",\"headline\":\"All fixed\",\"defects\":[]}\n```")

        app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        assertEquals("sound", store.lastVerdictLevel)
        assertEquals(0, store.lastDefectCount)
    }

    @Test
    fun `a diagnosis that will not decode beside a verdict records the verdict with no count`() = testApplication {
        // Not zero: the piece would join the first-time-clean rate with problems unread.
        val store = FakeChatStore()
        val app = fundiChat(store, unreadableDiagnosis + "\n\n```qv-verdict\n{\"verdict\":\"fair\",\"headline\":\"One joint to close\"}\n```")

        app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        assertEquals("fair", store.lastVerdictLevel)
        assertTrue(store.counted)
        assertNull(store.lastDefectCount)
    }

    @Test
    fun `a diagnosis-only follow-up that will not decode makes the recorded count unknown`() = testApplication {
        // Not the two findings before it, which the model has since rewritten.
        val store = FakeChatStore(storedHistory = earlierEvaluation())
        val app = fundiChat(store, unreadableDiagnosis)

        app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        assertNull(store.lastVerdictLevel)
        assertTrue("the store is asked to write the count", store.counted)
        assertNull(store.lastDefectCount)
    }

    @Test
    fun `the count reads replies stored by an overlapping turn, not the history sent to Claude`() = testApplication {
        // A double send (F19): while this turn waited on Claude, another turn of the session
        // stored a diagnosis with one finding. This reply resends only the verdict, so its
        // count is that diagnosis's, not the two findings of the history it was answered from.
        val store = FakeChatStore(
            storedHistory = earlierEvaluation(),
            storedMeanwhile = listOf(
                ChatMessage("u3", Role.USER, "And the front leg?"),
                ChatMessage(
                    "a3", Role.ASSISTANT,
                    "```fb-diagnosis\n{\"findings\":[{\"title\":\"Split in the front leg\",\"severity\":\"serious\",\"what_i_see\":\"A split.\"}]}\n```",
                ),
            ),
        )
        val claude = FakeClaude(
            ClaudeResult.Success("```qv-verdict\n{\"verdict\":\"fair\",\"headline\":\"Still the joint\"}\n```", TokenUsage(), null),
        )
        val app = withChat(store, claude, accountAudience = Audience.FUNDI)

        app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        assertTrue("Claude never saw the overlapping reply", !claude.lastHistoryText.contains("Split in the front leg"))
        assertEquals(1, store.lastDefectCount)
    }

    @Test
    fun `a reply with neither block asks for no count`() = testApplication {
        val store = FakeChatStore(storedHistory = earlierEvaluation())
        val app = fundiChat(store, "Hold the clamp for an hour before you test the joint.")

        app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        assertTrue(!store.counted)
    }

    private fun ApplicationTestBuilder.fundiChat(store: FakeChatStore, reply: String) = withChat(
        store,
        FakeClaude(ClaudeResult.Success(reply, TokenUsage(), null)),
        accountAudience = Audience.FUNDI,
    )

    /** A session that has had one full evaluation in the one-list shape, then a question. */
    private fun earlierEvaluation() = listOf(
        ChatMessage("u1", Role.USER, "Evaluate this table."),
        ChatMessage("a1", Role.ASSISTANT, oneListShape),
        ChatMessage("u2", Role.USER, "I looked again at the joint."),
    )

    /** Today's shape: three findings, and two of them again as verdict defects. */
    private val todayShape = """
        ```fb-diagnosis
        {"findings":[
          {"title":"Gap at the back joint","area":"structural","severity":"moderate","dimension":"joint_fit"},
          {"title":"Saw marks on the top","area":"surface","severity":"cosmetic","dimension":"finishing"},
          {"title":"Glue left at the joint","area":"surface","severity":"cosmetic","dimension":"finishing"}]}
        ```

        ```qv-verdict
        {"verdict":"fair","headline":"One joint to close","defects":[
          {"title":"Gap at the back joint","severity":"moderate","what_i_see":"A gap."},
          {"title":"Saw marks on the top","severity":"cosmetic","what_i_see":"Lines."}]}
        ```
    """.trimIndent()

    /** One list: two findings with their consequence, and a verdict with no defects. */
    private val oneListShape = """
        ```fb-diagnosis
        {"findings":[
          {"title":"Gap at the back joint","area":"structural","severity":"moderate","dimension":"joint_fit","what_i_see":"A gap.","what_it_means":"It will loosen.","what_to_do":"Re-glue it."},
          {"title":"Saw marks on the top","area":"surface","severity":"cosmetic","dimension":"finishing","what_i_see":"Lines.","what_it_means":"Looks only.","what_to_do":"Sand it."}]}
        ```

        ```qv-verdict
        {"verdict":"fair","headline":"One joint to close"}
        ```
    """.trimIndent()

    /** Today's shape for a piece the model calls sound: one cosmetic finding, no defects. */
    private val todaySoundShape = """
        ```fb-diagnosis
        {"findings":[{"title":"Saw marks on the top","area":"surface","severity":"cosmetic","dimension":"finishing"}]}
        ```

        ```qv-verdict
        {"verdict":"sound","headline":"Good work","defects":[]}
        ```
    """.trimIndent()

    /** A diagnosis block cut off mid-object, which will not decode. */
    private val unreadableDiagnosis = """
        ```fb-diagnosis
        {"findings":[{"title":"Gap at the back joint","severity":"moderate","what_i_see":"A gap
        ```
    """.trimIndent()

    /** A diagnosis with one finding and no verdict beside it. */
    private val oneFindingDiagnosis = """
        ```fb-diagnosis
        {"findings":[{"title":"Gap at the back joint","area":"structural","severity":"moderate","dimension":"joint_fit","what_i_see":"A gap."}]}
        ```
    """.trimIndent()

    // ---- Rows 38 and 50: detail answers prefetched and stored, and medium thinking.

    /** A detail answer store in memory, with one answer already written if [stored] is given. */
    private class MemoryDetails(stored: com.qualityverifier.server.db.NewDetailAnswer? = null) :
        com.qualityverifier.server.db.DetailAnswerStore {
        val saved = java.util.concurrent.CopyOnWriteArrayList<com.qualityverifier.server.db.NewDetailAnswer>()
            .apply { stored?.let(::add) }
        val opened = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()

        override suspend fun save(answer: com.qualityverifier.server.db.NewDetailAnswer): String {
            saved += answer
            return "detail-${saved.size}"
        }

        override suspend fun find(sessionId: String, kind: com.qualityverifier.text.DetailKind, title: String) =
            saved.lastOrNull { it.sessionId == sessionId && it.kind == kind && it.findingTitle == title.trim() }
                ?.let { com.qualityverifier.server.db.StoredDetail("detail-${saved.indexOf(it) + 1}", it.text) }

        override suspend fun markOpened(answerId: String, messageId: String) {
            opened += answerId to messageId
        }
    }

    private fun prefetched(sessionId: String, text: String) = com.qualityverifier.server.db.NewDetailAnswer(
        sessionId = sessionId, sourceMessageId = "reply-1", findingIndex = 0,
        findingTitle = "Gap at the back joint", kind = com.qualityverifier.text.DetailKind.CAUSE,
        source = "prefetch", text = text, model = "claude-sonnet-5-5", effort = "medium",
        promptSha = "sha", usageEventId = 7,
    )

    @Test
    fun `row 38 - a tap on a stored answer is stored as the reply, opened, with no Claude call`() = testApplication {
        val sessionId = UUID.randomUUID().toString()
        val details = MemoryDetails(prefetched(sessionId, "The glue was spread too thin before clamping."))
        val store = FakeChatStore()
        val claude = FakeClaude(ClaudeResult.Success("should not be asked", TokenUsage(), null))
        val app = withChat(store, claude, accountAudience = Audience.FUNDI, details = details)

        val tap = ChatRequest(
            sessionId = sessionId, itemTypeId = "wooden-table", messageId = UUID.randomUUID().toString(),
            text = com.qualityverifier.text.DetailKind.CAUSE.request("Gap at the back joint"), composed = true,
        )
        val response = app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(tap) }

        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.bodyAsText().contains("The glue was spread too thin before clamping."))
        assertEquals("no Claude call", 0, claude.calls)
        // The conversation gets what a tap always got: the composed turn, then the answer.
        assertEquals(true, store.sawComposed)
        assertEquals("The glue was spread too thin before clamping.", store.lastAssistantText)
        assertEquals("its first opening is recorded", listOf("detail-1" to "assistant-1"), details.opened.toList())
        assertEquals("no second usage row: the prefetch has one", 0, store.usageRows)
    }

    @Test
    fun `row 38 - a tap with nothing stored asks Claude as before, and the answer is kept, opened`() = testApplication {
        val details = MemoryDetails()
        val store = FakeChatStore(storedHistory = listOf(
            ChatMessage("u1", Role.USER, "Evaluate this table."),
            ChatMessage("a1", Role.ASSISTANT, oneFindingDiagnosis),
        ))
        val claude = FakeClaude(ClaudeResult.Success("Clamp it for an hour.", TokenUsage(), "claude-sonnet-5-5"))
        val app = withChat(store, claude, accountAudience = Audience.FUNDI, details = details)

        val tap = ChatRequest(
            sessionId = UUID.randomUUID().toString(), itemTypeId = "wooden-table", messageId = UUID.randomUUID().toString(),
            text = com.qualityverifier.text.DetailKind.NEXT_TIME.request("Gap at the back joint"), composed = true,
        )
        app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(tap) }

        assertEquals(1, claude.calls)
        val kept = details.saved.single()
        assertEquals("tap", kept.source)
        assertEquals("a1", kept.sourceMessageId)
        assertEquals(0, kept.findingIndex)
        assertEquals("assistant-1", kept.openedMessageId)
        assertEquals("medium", kept.effort)
    }

    @Test
    fun `row 38 - an unopened answer never reaches the next turn's history`() = testApplication {
        val sessionId = UUID.randomUUID().toString()
        val details = MemoryDetails(prefetched(sessionId, "UNOPENED ANSWER TEXT"))
        val store = FakeChatStore()
        val claude = FakeClaude(ClaudeResult.Success("Yes, it is strong.", TokenUsage(), null))
        val app = withChat(store, claude, accountAudience = Audience.FUNDI, details = details)

        val question = ChatRequest(
            sessionId = sessionId, itemTypeId = "wooden-table", messageId = UUID.randomUUID().toString(),
            text = "Is the frame strong enough?",
        )
        app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(question) }

        assertEquals(1, claude.calls)
        assertFalse(claude.lastHistoryText.contains("UNOPENED ANSWER TEXT"))
        assertFalse(claude.lastRequestJson.contains("UNOPENED ANSWER TEXT"))
        assertTrue(details.opened.isEmpty())
    }

    @Test
    fun `row 38 - a diagnosis starts the prefetches, which leave the daily allowance unchanged`() = testApplication {
        val details = MemoryDetails()
        val store = FakeChatStore()
        val claude = FakeClaude(ClaudeResult.Success(todayShape, TokenUsage(), "claude-sonnet-5-5"))
        val app = withChat(store, claude, accountAudience = Audience.FUNDI, details = details)

        app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        // The eight answers (four buttons, row 49) for the first two of three improvements,
        // written in the background.
        val deadline = System.currentTimeMillis() + 5_000
        while (details.saved.size < 8 && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(8, details.saved.size)
        assertEquals(setOf("Gap at the back joint", "Saw marks on the top"), details.saved.map { it.findingTitle }.toSet())
        assertEquals(2, details.saved.count { it.kind == com.qualityverifier.text.DetailKind.TOOL })
        assertEquals("the turn alone reached the allowance check", 1, store.ensuredSessions)
        assertEquals(8, store.usageAudiences.count { it.first == "detail_prefetch" && it.second == Audience.FUNDI })
    }

    // ---- Row 43: a question from an improvement's page carries the improvement.

    /** A session whose newest reply is the one-list diagnosis, so improvement 2 is the saw marks. */
    private fun afterDiagnosis() = listOf(
        ChatMessage("u1", Role.USER, "Evaluate this table."),
        ChatMessage("a1", Role.ASSISTANT, oneListShape),
    )

    private fun pageQuestion(improvement: Int?, text: String = "Can I use a scraper instead?") = ChatRequest(
        sessionId = UUID.randomUUID().toString(), itemTypeId = "wooden-table", messageId = UUID.randomUUID().toString(),
        text = text, improvement = improvement,
    )

    @Test
    fun `row 43 - a page question is stored naming its improvement by the server's own title`() = testApplication {
        val store = FakeChatStore(storedHistory = afterDiagnosis())
        val claude = FakeClaude(ClaudeResult.Success("Yes, a card scraper does it.", TokenUsage(), null))
        val app = withChat(store, claude, accountAudience = Audience.FUNDI)

        val response = app.post("/v1/fundi/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(pageQuestion(2))
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("About improvement 2, 'Saw marks on the top': Can I use a scraper instead?", store.lastTurnText)
        assertEquals("typed, so not composed", false, store.sawComposed)
        assertEquals(1, claude.calls)
    }

    @Test
    fun `row 43 - a page question for an improvement the newest diagnosis lacks is refused before Claude`() = testApplication {
        val store = FakeChatStore(storedHistory = afterDiagnosis())
        val claude = FakeClaude(ClaudeResult.Success("unused", TokenUsage(), null))
        val app = withChat(store, claude, accountAudience = Audience.FUNDI)

        val outOfRange = app.post("/v1/fundi/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(pageQuestion(3))
        }
        assertEquals(HttpStatusCode.BadRequest, outOfRange.status)
        assertTrue(outOfRange.bodyAsText().contains("invalid_request"))
        assertEquals(0, claude.calls)
        assertNull("nothing stored", store.lastTurnText)
    }

    @Test
    fun `row 43 - a page question in a session with no diagnosis is refused before Claude`() = testApplication {
        val store = FakeChatStore()
        val claude = FakeClaude(ClaudeResult.Success("unused", TokenUsage(), null))
        val app = withChat(store, claude, accountAudience = Audience.FUNDI)
        val response = app.post("/v1/fundi/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(pageQuestion(1))
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(0, claude.calls)
        assertNull(store.lastTurnText)
    }

    @Test
    fun `row 43 - an improvement number is refused on Kagua's endpoint`() = testApplication {
        val claude = FakeClaude(ClaudeResult.Success("unused", TokenUsage(), null))
        val kagua = withChat(FakeChatStore(storedHistory = afterDiagnosis()), claude)
        assertEquals(
            HttpStatusCode.BadRequest,
            kagua.post("/v1/chat") { auth(); contentType(ContentType.Application.Json); setBody(pageQuestion(1)) }.status,
        )
        assertEquals(0, claude.calls)
    }

    @Test
    fun `row 43 - an improvement number below 1, or with no words, is refused`() = testApplication {
        val claude = FakeClaude(ClaudeResult.Success("unused", TokenUsage(), null))
        val fundi = withChat(FakeChatStore(storedHistory = afterDiagnosis()), claude, accountAudience = Audience.FUNDI)
        assertEquals(
            HttpStatusCode.BadRequest,
            fundi.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(pageQuestion(0)) }.status,
        )
        assertEquals(
            HttpStatusCode.BadRequest,
            fundi.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(pageQuestion(1, text = "  ")) }.status,
        )
        assertEquals(0, claude.calls)
    }

    @Test
    fun `row 43 - an ordinary turn is stored as typed`() = testApplication {
        val store = FakeChatStore(storedHistory = afterDiagnosis())
        val app = withChat(store, FakeClaude(ClaudeResult.Success("Sand it.", TokenUsage(), null)), accountAudience = Audience.FUNDI)
        app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(pageQuestion(null)) }
        assertEquals("Can I use a scraper instead?", store.lastTurnText)
    }

    @Test
    fun `row 50 - fundi_effort defaults to medium, and a value the API would refuse reads as medium`() = testApplication {
        val fundiStore = FakeChatStore()
        val fundiClaude = FakeClaude(ClaudeResult.Success("Noted.", TokenUsage(), null))
        val app = withChat(fundiStore, fundiClaude, accountAudience = Audience.FUNDI)
        app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }
        assertEquals(listOf<String?>("medium"), fundiClaude.efforts.toList())
        assertTrue(fundiClaude.lastRequestJson.endsWith("\"output_config\":{\"effort\":\"medium\"}}"))
        assertEquals("medium", Config.fromEnvironment { null }.fundiEffort)
        assertEquals("a value the API would refuse reads as medium", "medium", Config.fromEnvironment { if (it == "KAGUA_FUNDI_EFFORT") "medium-high" else null }.fundiEffort)
        assertEquals("high", Config.fromEnvironment { if (it == "KAGUA_FUNDI_EFFORT") " HIGH " else null }.fundiEffort)
    }

    @Test
    fun `row 50 - Kagua's requests send no effort, byte for byte as before`() = testApplication {
        val claude = FakeClaude(ClaudeResult.Success("Noted.", TokenUsage(), null))
        val app = withChat(FakeChatStore(), claude)
        app.post("/v1/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }
        assertEquals(listOf<String?>(null), claude.efforts.toList())
        assertFalse(claude.lastRequestJson.contains("output_config"))
    }

    @Test
    fun `row 50 - Fundi Bora's notes ask for the same effort as its turns`() = testApplication {
        val store = FakeChatStore(
            storedHistory = listOf(
                ChatMessage("u1", Role.USER, "I have finished this table.", listOf(Attachment("p1", "/blobs/abc.jpg"))),
                ChatMessage("assistant-1", Role.ASSISTANT, oneFindingDiagnosis),
                ChatMessage("u2", Role.USER, "What should I fix first?"),
            ),
        )
        val claude = FakeClaude(ClaudeResult.Success(oneFindingDiagnosis, TokenUsage(), null))
        val app = withChat(store, claude, accountAudience = Audience.FUNDI)

        app.post("/v1/fundi/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }
        val deadline = System.currentTimeMillis() + 5_000
        while (store.savedDigests.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20)

        assertEquals(1, store.digestUsageRows)
        assertEquals("the turn and its notes, both medium", listOf<String?>("medium", "medium"), claude.efforts.toList())
    }

    @Test
    fun `a verdict starts the notes, and the next turn carries them instead of the photos`() = testApplication {
        val store = FakeChatStore(
            storedHistory = listOf(
                ChatMessage("u1", Role.USER, "I am buying this.", listOf(Attachment("p1", "/blobs/abc.jpg"))),
                // The id the fake hands back for the stored reply, so the notes cover it.
                ChatMessage("assistant-1", Role.ASSISTANT, "```qv-verdict\n{}\n```"),
                ChatMessage("u2", Role.USER, "Will it get worse?"),
            ),
        )
        val reply = "```qv-verdict\n{\"verdict\":\"fair\",\"headline\":\"Sound\",\"defects\":[]}\n```"
        val claude = FakeClaude(ClaudeResult.Success(reply, TokenUsage(), null))
        val app = withChat(store, claude)

        app.post("/v1/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        // Written in the background, after the reply went back.
        val deadline = System.currentTimeMillis() + 5_000
        while (store.savedDigests.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        val digest = store.savedDigests.single()
        assertEquals("assistant-1", digest.messageId)
        assertEquals(1, digest.photoCount)
        assertEquals("billed as a digest, not as a customer's turn", 1, store.digestUsageRows)
        assertTrue("the request for notes lists the photos", claude.lastHistoryText.contains("- Photo 1:"))

        app.post("/v1/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        assertTrue(claude.lastHistoryText.startsWith(com.qualityverifier.server.chat.Compaction.NOTES_HEADER))
        assertTrue("the photographs are offered as a tool", claude.lastPhotos?.size == 1)
        // Row 50: Kagua's turns and notes ask for no effort, as before.
        assertTrue(claude.efforts.toList().toString(), claude.efforts.all { it == null })
    }

    @Test
    fun `a cut-off answer is not stored and says so`() = testApplication {
        // The bug this exists for: a reply that hit max_tokens looked like a success, its
        // fenced block never closed, the block was dropped as unparseable, and the
        // customer got prose with no verdict cards. Every full assessment failed this way
        // for a week with nothing reporting it.
        val store = FakeChatStore()
        val app = withChat(
            store,
            FakeClaude(
                ClaudeResult.Failure(
                    UpstreamError.TRUNCATED,
                    "The answer was cut off",
                    usage = TokenUsage(2, 4096, 0, 26494),
                ),
            ),
        )

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(request())
        }

        assertEquals(HttpStatusCode.BadGateway, response.status)
        // The code, not just the status: 502 also means "busy", and telling somebody to
        // wait a moment does not make the next reply shorter.
        assertTrue(response.bodyAsText(), response.bodyAsText().contains("answer_truncated"))
        // Nothing stored. A truncated turn would join the cached prefix and be re-sent on
        // every later turn, so the model would read its own half-written JSON all the way
        // to the end of the assessment.
        assertEquals(0, store.assistantTurns)
        // The spend is still recorded: those 4096 tokens were billed to us.
        assertEquals(1, store.usageRows)
    }

    // ------------------------------------------------------- the audience

    // THE POINT OF TWO ENDPOINTS. Kagua's own endpoint has no path to the coaching
    // prompt: not a branch that happens to be false, but no branch at all. The previous
    // shape resolved the audience from the account here, which meant a data change with
    // no code change could have had a buyer in a furniture shop told how to re-glue the
    // joint they were inspecting — and nothing about that is an error any test catches.
    @Test
    fun `Kagua's endpoint always asks for the buying prompt`() = testApplication {
        val store = FakeChatStore()
        val prompts = RecordingPrompts()
        val app = withChat(
            store,
            FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null)),
            prompts = prompts,
        )

        app.post("/v1/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        assertEquals(Audience.BUYER, prompts.askedAudience)
        // And the session records which half of the project it belonged to.
        assertEquals(Audience.BUYER, store.storedAudience)
    }

    @Test
    fun `Fundi Bora's endpoint always asks for the coaching prompt`() = testApplication {
        val store = FakeChatStore()
        val prompts = RecordingPrompts()
        val app = withChat(
            store,
            FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null)),
            prompts = prompts,
            accountAudience = Audience.FUNDI,
        )

        app.post("/v1/fundi/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(request())
        }

        assertEquals(Audience.FUNDI, prompts.askedAudience)
        assertEquals(Audience.FUNDI, store.storedAudience)
    }

    // A fundi account cannot get coaching out of Kagua either, so the answer does not
    // depend on which app somebody typed their password into. Refused before the prompt
    // is assembled and before anything is spent upstream.
    @Test
    fun `a fundi account is refused by Kagua's endpoint`() = testApplication {
        val store = FakeChatStore()
        val prompts = RecordingPrompts()
        val app = withChat(
            store,
            FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null)),
            prompts = prompts,
            accountAudience = Audience.FUNDI,
        )

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(request())
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertTrue(response.bodyAsText().contains("wrong_app"))
        assertNull("no prompt was assembled", prompts.askedAudience)
        assertEquals("nothing was spent", 0, store.usageRows)
    }

    @Test
    fun `a Kagua account is refused by Fundi Bora's endpoint`() = testApplication {
        val store = FakeChatStore()
        val prompts = RecordingPrompts()
        val app = withChat(
            store,
            FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null)),
            prompts = prompts,
        )

        val response = app.post("/v1/fundi/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(request())
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertNull("no prompt was assembled", prompts.askedAudience)
        assertEquals("nothing was spent", 0, store.usageRows)
    }

    // Spend per app comes from usage_events.audience, whose column default is buyer (V14).
    // Every call path therefore names the route's audience; one that forgot would bill
    // Fundi Bora's spend to Kagua and raise no error. Compared as the stored ids, the
    // values the insert writes.
    @Test
    fun `a Kagua turn is billed to buyer`() = testApplication {
        val store = FakeChatStore()
        val app = withChat(store, FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null)))

        app.post("/v1/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        assertEquals(listOf("turn" to "buyer"), store.usageAudiences.map { (kind, audience) -> kind to audience.id })
    }

    @Test
    fun `a Fundi Bora turn is billed to fundi`() = testApplication {
        val store = FakeChatStore()
        val app = withChat(
            store,
            FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null)),
            accountAudience = Audience.FUNDI,
        )

        app.post("/v1/fundi/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(request())
        }

        assertEquals(listOf("turn" to "fundi"), store.usageAudiences.map { (kind, audience) -> kind to audience.id })
    }

    @Test
    fun `a failed Fundi Bora call is still billed to fundi`() = testApplication {
        // A failed call can have burned tokens, so it is billed too, and to the right app.
        val store = FakeChatStore()
        val app = withChat(
            store,
            FakeClaude(ClaudeResult.Failure(UpstreamError.TRUNCATED, "cut off", usage = TokenUsage(2, 4096, 0, 0))),
            accountAudience = Audience.FUNDI,
        )

        app.post("/v1/fundi/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(request())
        }

        assertEquals(listOf("turn" to "fundi"), store.usageAudiences.map { (kind, audience) -> kind to audience.id })
    }

    @Test
    fun `Fundi Bora's notes are billed to fundi, like the turn they follow`() = testApplication {
        // The notes are a second Claude call per assessment, made from the compactor's
        // own coroutine after the reply has gone back. It has no route of its own to read
        // the audience from, so the route hands it down.
        val store = FakeChatStore(
            storedHistory = listOf(
                ChatMessage("u1", Role.USER, "Check my stool.", listOf(Attachment("p1", "/blobs/abc.jpg"))),
                ChatMessage("assistant-1", Role.ASSISTANT, "```qv-verdict\n{}\n```"),
            ),
        )
        val reply = "```qv-verdict\n{\"verdict\":\"fair\",\"headline\":\"Sound\",\"defects\":[]}\n```"
        val app = withChat(
            store,
            FakeClaude(ClaudeResult.Success(reply, TokenUsage(), null)),
            accountAudience = Audience.FUNDI,
        )

        app.post("/v1/fundi/chat") {
            auth(); contentType(ContentType.Application.Json); setBody(request())
        }

        // Billed in the background, after the notes are saved.
        val deadline = System.currentTimeMillis() + 5_000
        while (store.usageAudiences.none { it.first == "digest" } && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertEquals(
            listOf("turn" to "fundi", "digest" to "fundi"),
            store.usageAudiences.map { (kind, audience) -> kind to audience.id },
        )
    }

    // A re-assessment is a new session naming the same piece. The route's job is to hand
    // the id down; which piece it may link to is decided in the SQL, against the account.
    @Test
    fun `a piece id reaches the store`() = testApplication {
        val store = FakeChatStore()
        val app = withChat(
            store,
            FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null)),
            accountAudience = Audience.FUNDI,
        )
        val piece = UUID.randomUUID().toString()

        app.post("/v1/fundi/chat") {
            auth()
            setBody(TextContent(requestJsonWith(",\"piece_id\":\"$piece\""), ContentType.Application.Json))
        }

        assertEquals(piece, store.sawPieceId)
    }

    // The name travels with the piece on the opening turn. Whether it is stored is the
    // store's decision (only when the piece is created); the route just hands it down.
    @Test
    fun `a piece label reaches the store with the piece`() = testApplication {
        val store = FakeChatStore()
        val app = withChat(
            store,
            FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null)),
            accountAudience = Audience.FUNDI,
        )
        val piece = UUID.randomUUID().toString()

        app.post("/v1/fundi/chat") {
            auth()
            setBody(
                TextContent(
                    requestJsonWith(",\"piece_id\":\"$piece\",\"piece_label\":\"Kiti cha Wanjirũ\""),
                    ContentType.Application.Json,
                ),
            )
        }

        assertEquals(piece, store.sawPieceId)
        assertEquals("Kiti cha Wanjirũ", store.sawPieceLabel)
    }

    // V34: the studio the new piece is for, and the final flag, travel the same way. Which
    // entry may be the label and who may make a final assessment are the store's rules.
    @Test
    fun `the studio answer and the final flag reach the store, and an older app's turn reads as never asked`() {
        val studio = UUID.randomUUID().toString()
        val piece = UUID.randomUUID().toString()
        listOf(
            ",\"piece_id\":\"$piece\",\"piece_studio_id\":\"$studio\",\"piece_studio_chosen\":true" to
                (com.qualityverifier.server.db.PieceStudio.Entry(studio) to false),
            ",\"piece_id\":\"$piece\",\"piece_studio_chosen\":true,\"final\":true" to
                (com.qualityverifier.server.db.PieceStudio.OwnJob to true),
            ",\"piece_id\":\"$piece\"" to (com.qualityverifier.server.db.PieceStudio.NotAsked to false),
        ).forEach { (extra, expected) ->
            testApplication {
                val store = FakeChatStore()
                val app = withChat(store, FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null)), accountAudience = Audience.FUNDI)
                app.post("/v1/fundi/chat") {
                    auth()
                    setBody(TextContent(requestJsonWith(extra), ContentType.Application.Json))
                }
                assertEquals(extra, expected.first, store.sawPieceStudio)
                assertEquals(extra, expected.second, store.sawFinal)
            }
        }
    }

    @Test
    fun `a studio id that is not a uuid is refused before anything is spent`() = testApplication {
        val store = FakeChatStore()
        val claude = FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null))
        val refused = withChat(store, claude, accountAudience = Audience.FUNDI).post("/v1/fundi/chat") {
            auth()
            setBody(TextContent(requestJsonWith(",\"piece_studio_id\":\"Mama Njeri\""), ContentType.Application.Json))
        }
        assertEquals(HttpStatusCode.BadRequest, refused.status)
        assertEquals(0, claude.calls)
    }

    // Who worked on the piece travels with the opening turn. The route checks the slots
    // and hands them down; which worker may be linked is decided in the SQL.
    @Test
    fun `the workers reach the store with the turn`() = testApplication {
        val store = FakeChatStore()
        val app = withChat(
            store,
            FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null)),
            accountAudience = Audience.FUNDI,
        )
        val kamau = UUID.randomUUID().toString()

        val response = app.post("/v1/fundi/chat") {
            auth()
            setBody(
                TextContent(
                    requestJsonWith(
                        ",\"workers\":[{\"id\":\"$kamau\",\"name\":\"Kamau\",\"part\":\"joinery\"},{\"part\":\"finishing\"}]",
                    ),
                    ContentType.Application.Json,
                ),
            )
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(
            listOf(WorkerSlot(kamau, "Kamau", WorkPart.JOINERY), WorkerSlot(null, null, WorkPart.FINISHING)),
            store.sawWorkers,
        )
    }

    @Test
    fun `a slot with an unknown part or a malformed id is refused before anything is spent`() = testApplication {
        val store = FakeChatStore()
        val claude = FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null))
        val app = withChat(store, claude, accountAudience = Audience.FUNDI)

        val badPart = app.post("/v1/fundi/chat") {
            auth()
            setBody(TextContent(requestJsonWith(",\"workers\":[{\"part\":\"legs\"}]"), ContentType.Application.Json))
        }
        assertEquals(HttpStatusCode.BadRequest, badPart.status)

        val badId = app.post("/v1/fundi/chat") {
            auth()
            setBody(TextContent(requestJsonWith(",\"workers\":[{\"id\":\"kamau\",\"name\":\"Kamau\"}]"), ContentType.Application.Json))
        }
        assertEquals(HttpStatusCode.BadRequest, badId.status)
        assertTrue(badId.bodyAsText().contains("uuid"))

        // A NUL cannot be stored in Postgres text, so it is refused here, not thrown there.
        val nul = app.post("/v1/fundi/chat") {
            auth()
            setBody(
                TextContent(
                    requestJsonWith(",\"workers\":[{\"id\":\"${UUID.randomUUID()}\",\"name\":\"a\\u0000b\"}]"),
                    ContentType.Application.Json,
                ),
            )
        }
        assertEquals(HttpStatusCode.BadRequest, nul.status)
        assertTrue(store.sawWorkers.isEmpty())
    }

    @Test
    fun `a turn without a piece label still works`() = testApplication {
        val store = FakeChatStore()
        val app = withChat(
            store,
            FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null)),
            accountAudience = Audience.FUNDI,
        )

        val response = app.post("/v1/fundi/chat") {
            auth()
            setBody(TextContent(requestJsonWith(""), ContentType.Application.Json))
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertNull(store.sawPieceLabel)
    }

    // The mark has to reach the server, or a phone rebuilding its history gets the turn back
    // unmarked and shows the app's own prompt text again. See V18.
    @Test
    fun `a turn the app wrote is stored as such`() = testApplication {
        val store = FakeChatStore()
        val app = withChat(
            store,
            FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null)),
            accountAudience = Audience.FUNDI,
        )

        app.post("/v1/fundi/chat") {
            auth()
            setBody(TextContent(requestJsonWith(",\"composed\":true"), ContentType.Application.Json))
        }

        assertEquals(true, store.sawComposed)
    }

    @Test
    fun `a turn with no mark is stored as typed`() = testApplication {
        val store = FakeChatStore()
        val app = withChat(store, FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null)))

        app.post("/v1/chat") {
            auth()
            setBody(TextContent(requestJsonWith(""), ContentType.Application.Json))
        }

        assertEquals(false, store.sawComposed)
    }

    // It would otherwise reach `?::uuid` and throw, which comes back as a 500. Our own
    // client sends it, so a malformed one is a bug to refuse loudly.
    @Test
    fun `a malformed piece id is refused before anything is spent`() = testApplication {
        val store = FakeChatStore()
        val app = withChat(
            store,
            FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null)),
            accountAudience = Audience.FUNDI,
        )

        val response = app.post("/v1/fundi/chat") {
            auth()
            setBody(TextContent(requestJsonWith(",\"piece_id\":\"not-a-uuid\""), ContentType.Application.Json))
        }

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals("nothing was spent", 0, store.usageRows)
    }

    @Test
    fun `a client cannot ask for the other prompt`() = testApplication {
        // Belt and braces now that the endpoint decides. The audience is fixed by the URL
        // the client posted to, so a field in the body could not change it even if the
        // route read one — but the field must not be quietly accepted either, because the
        // day somebody adds a knob here is the day this stops being true.
        //
        // Two things stop it: there is no audience field on ChatRequest, and the server's
        // JSON is strict, so a body carrying one is refused outright rather than ignored.
        val store = FakeChatStore()
        val prompts = RecordingPrompts()
        val app = withChat(
            store,
            FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null)),
            prompts = prompts,
        )

        // TextContent, not a String: the client has ContentNegotiation installed, so a
        // bare String would be serialised *as* a JSON string and the route would reject
        // it before ever reaching the prompt — which would make this test pass for
        // entirely the wrong reason.
        val body = """
            {"session_id":"${UUID.randomUUID()}","item_type_id":"wooden-table",
             "message_id":"${UUID.randomUUID()}","text":"hello",
             "blobs":[],"audience":"fundi"}
        """.trimIndent()
        val response = app.post("/v1/chat") {
            auth()
            setBody(TextContent(body, ContentType.Application.Json))
        }

        // Refused, and refused as a client error: a stray field is the caller's mistake,
        // not an outage, and it used to come back as a 500.
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertTrue(response.bodyAsText(), response.bodyAsText().contains("invalid_request"))

        assertNull("the prompt must never have been asked for", prompts.askedAudience)
    }

    @Test
    fun `an unreadable body is a client error, not an outage`() = testApplication {
        // It used to be a 500, which the phone words as "our server had a problem" and
        // which lands in the log at error next to real failures. A body we could not
        // parse is neither.
        val app = withChat(
            FakeChatStore(),
            FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null)),
        )

        val response = app.post("/v1/chat") {
            auth()
            setBody(TextContent("{ this is not json", ContentType.Application.Json))
        }

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertTrue(response.bodyAsText(), response.bodyAsText().contains("invalid_request"))
        // And nothing of the parse failure reaches the wire: the message can name a
        // field or quote the body, and bodies here carry photographs of people's homes.
        assertTrue(response.bodyAsText(), !response.bodyAsText().contains("this is not json"))
    }

    @Test
    fun `the chat route still asks for the buyer master`() = testApplication {
        // Nothing sets a session's audience yet, and until the producer app exists the
        // only correct answer is buyer. Pinned because the default is what stops this
        // route silently handing a customer the coaching prompt.
        val prompts = RecordingPrompts()
        val app = withChat(
            FakeChatStore(),
            FakeClaude(ClaudeResult.Success("ok", TokenUsage(), null)),
            prompts = prompts,
        )

        app.post("/v1/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        assertEquals(Audience.BUYER, prompts.askedAudience)
    }

    @Test
    fun `an unknown item type is refused rather than guessed`() = testApplication {
        val app = withChat(FakeChatStore(), FakeClaude(ClaudeResult.Success("x", TokenUsage(), null)))

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(request().copy(itemTypeId = "wooden-spaceship"))
        }

        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `a turn with neither text nor a photo is refused`() = testApplication {
        val app = withChat(FakeChatStore(), FakeClaude(ClaudeResult.Success("x", TokenUsage(), null)))

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(request().copy(text = "", blobs = emptyList()))
        }

        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `chat requires a token`() = testApplication {
        val app = withChat(FakeChatStore(), FakeClaude(ClaudeResult.Success("x", TokenUsage(), null)))

        val response = app.post("/v1/chat") {
            contentType(ContentType.Application.Json); setBody(request())
        }

        assertEquals(HttpStatusCode.Unauthorized, response.status)
    }

    @Test
    fun `the client cannot supply its own system prompt`() = testApplication {
        // There is no field for it, and this asserts the prompt the route used came from
        // the repository — a client able to substitute one would spend our budget on it.
        val prompts = RecordingPrompts()
        val claude = FakeClaude(ClaudeResult.Success("x", TokenUsage(), null))
        val app = withChat(FakeChatStore(), claude, prompts)

        app.post("/v1/chat") { auth(); contentType(ContentType.Application.Json); setBody(request()) }

        assertEquals("PROMPT FOR wooden-table", claude.lastSystemPrompt)
        assertEquals(ItemType.WOODEN_TABLE, prompts.asked)
    }

    // ---------------------------------------------------------------- app version (V24)

    @Test
    fun `the app's versionCode reaches the session it starts`() = testApplication {
        val store = FakeChatStore()
        val app = withChat(store, FakeClaude(ClaudeResult.Success("x", TokenUsage(), null)))

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            header(AppVersionHeaders.VERSION, "4")
            header(AppVersionHeaders.APP, "kagua")
            setBody(request())
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(4, store.sawAppVersionCode)
    }

    @Test
    fun `an app older than the header is served, and its session records no version`() = testApplication {
        // A v0.3.0 phone sends neither header. It must work exactly as before, and its
        // session must say "not known" rather than a guessed number.
        val store = FakeChatStore()
        val app = withChat(store, FakeClaude(ClaudeResult.Success("x", TokenUsage(), null)))

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(request())
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(1, store.ensuredSessions)
        assertNull(store.sawAppVersionCode)
    }

    @Test
    fun `an app below the minimum is answered 426 before anything is stored or spent`() = testApplication {
        val store = FakeChatStore()
        val claude = FakeClaude(ClaudeResult.Success("never", TokenUsage(), null))
        val app = withChat(store, claude, appVersions = minimumFive())

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            header(AppVersionHeaders.VERSION, "4")
            header(AppVersionHeaders.APP, "kagua")
            setBody(request())
        }

        assertEquals(426, response.status.value)
        assertTrue(response.bodyAsText().contains("upgrade_required"))
        assertEquals(0, store.ensuredSessions)
        assertEquals(0, claude.calls)
    }

    @Test
    fun `a raised minimum never refuses a request with no version header`() = testApplication {
        val store = FakeChatStore()
        val app = withChat(store, FakeClaude(ClaudeResult.Success("x", TokenUsage(), null)), appVersions = minimumFive())

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            setBody(request())
        }

        assertEquals(HttpStatusCode.OK, response.status)
    }

    @Test
    fun `an app at the minimum is served`() = testApplication {
        val store = FakeChatStore()
        val app = withChat(store, FakeClaude(ClaudeResult.Success("x", TokenUsage(), null)), appVersions = minimumFive())

        val response = app.post("/v1/chat") {
            auth(); contentType(ContentType.Application.Json)
            header(AppVersionHeaders.VERSION, "5")
            header(AppVersionHeaders.APP, "kagua")
            setBody(request())
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(5, store.sawAppVersionCode)
    }

    /** Kagua's minimum raised to 5, as it would be to close an unsafe old protocol. */
    private fun minimumFive() = AppVersions(
        mapOf(AppId.KAGUA to VersionPolicy(latest = 5, minimum = 5, downloadUrl = "https://example.test/")),
    )

    // ---------------------------------------------------------------- harness

    private fun io.ktor.client.request.HttpRequestBuilder.auth() {
        header(HttpHeaders.Authorization, "Bearer ${AccessTokens(KEY).issue(USER).token}")
    }

    private fun request(
        latitude: Double? = null,
        longitude: Double? = null,
        accuracyM: Double? = null,
    ) = ChatRequest(
        sessionId = UUID.randomUUID().toString(),
        itemTypeId = "wooden-table",
        messageId = UUID.randomUUID().toString(),
        text = "I am buying this.",
        latitude = latitude,
        longitude = longitude,
        accuracyMetres = accuracyM,
    )

    private fun ApplicationTestBuilder.withChat(
        store: ChatStore,
        claude: FakeClaude,
        prompts: PromptRepository = RecordingPrompts(),
        dailyLimit: Int = Config.DEFAULT_DAILY_ASSESSMENT_LIMIT,
        testerLimit: Int = Config.DEFAULT_TESTER_DAILY_ASSESSMENT_LIMIT,
        fundiLimit: Int = Config.DEFAULT_DAILY_ASSESSMENT_LIMIT * Config.FUNDI_LIMIT_MULTIPLE,
        /** Which app the signed-in account belongs to. Kagua unless a test says otherwise. */
        accountAudience: Audience = Audience.BUYER,
        appVersions: AppVersions = AppVersions.UNCONFIGURED,
        blobs: BlobStore = BlobStore(folder.newFolder()),
        /** Fundi Bora's detail answers (V37); null keeps a tap as it was before v0.7.0. */
        details: com.qualityverifier.server.db.DetailAnswerStore? = null,
        fundiEffort: String = Config.DEFAULT_FUNDI_EFFORT,
        /** Whether the signed-in account is a shop's tablet (V39, row 12). */
        accountShopMode: Boolean = false,
        /** "Report a problem" under a reply (V48, row 102); null mounts no route. */
        aiReports: com.qualityverifier.server.db.AiReportStore? = null,
    ) = run {
        application {
            module(
                version = "test",
                database = null,
                auth = Auth(AccountStore(accountAudience, accountShopMode), AccessTokens(KEY)),
                chat = Chat(
                    store, blobs, claude, prompts, NoFeedback,
                    dailyAssessmentLimit = dailyLimit,
                    testerDailyAssessmentLimit = testerLimit,
                    fundiDailyAssessmentLimit = fundiLimit,
                    fundiEffort = fundiEffort,
                    details = details,
                    aiReports = aiReports,
                ),
                appVersions = appVersions,
            )
        }
        createClient { install(ClientContentNegotiation) { json() } }
    }

    /** A valid turn as raw JSON, with [extra] spliced in before the closing brace. */
    private fun requestJsonWith(extra: String) = """
        {"session_id":"${UUID.randomUUID()}","item_type_id":"wooden-table",
         "message_id":"${UUID.randomUUID()}","text":"hello","blobs":[]$extra}
    """.trimIndent()

    /** A valid turn carrying the photo [sha], with [photoMeta] spliced in as raw JSON. */
    private fun turnJson(sha: String, photoMeta: String) = """
        {"session_id":"${UUID.randomUUID()}","item_type_id":"wooden-table",
         "message_id":"${UUID.randomUUID()}","text":"hello","blobs":["$sha"],
         "photo_meta":$photoMeta}
    """.trimIndent()

    private class RecordingPrompts : PromptRepository {
        var asked: ItemType? = null
        /** Which master the route asked for. Null when it never got as far as asking. */
        var askedAudience: Audience? = null
            private set

        override suspend fun systemPromptFor(itemType: ItemType, audience: Audience): String {
            asked = itemType
            askedAudience = audience
            return "PROMPT FOR ${itemType.id}"
        }
        override suspend fun compactionPrompt() = "WRITE YOUR NOTES"
        override suspend fun clearCache() = Unit
    }

    private class FakeClaude(private val result: ClaudeResult) : ClaudeClient {
        var calls = 0
            private set
        var lastSystemPrompt: String? = null
            private set

        var lastPhotos: com.qualityverifier.server.chat.PhotoShelf? = null
            private set

        /** Everything the model was told, flattened, so a test can assert an absence. */
        var lastHistoryText: String = ""
            private set

        /**
         * The request AnthropicClient would send for the last call, as JSON text: the same
         * assembly and the same serialiser, with base64 replaced by a length so the text
         * stays short. What prompt caching matches against, byte for byte.
         */
        var lastRequestJson: String = ""
            private set

        /** The thinking effort of every call, in order (row 50). Null is the API's default. */
        val efforts = java.util.concurrent.CopyOnWriteArrayList<String?>()

        override suspend fun send(
            systemPrompt: String,
            history: List<ChatMessage>,
            imageBytes: (Attachment) -> ByteArray?,
            photos: com.qualityverifier.server.chat.PhotoShelf?,
        ): ClaudeResult = send(systemPrompt, history, imageBytes, photos, null)

        override suspend fun send(
            systemPrompt: String,
            history: List<ChatMessage>,
            imageBytes: (Attachment) -> ByteArray?,
            photos: com.qualityverifier.server.chat.PhotoShelf?,
            effort: String?,
        ): ClaudeResult {
            calls++
            efforts += effort
            lastSystemPrompt = systemPrompt
            lastHistoryText = history.joinToString("\n") { it.text }
            lastPhotos = photos
            lastRequestJson = AnthropicRequest.json.encodeToString(
                AnthropicRequest.build(
                    systemPrompt = systemPrompt,
                    history = history,
                    imageBytes = imageBytes,
                    encodeBase64 = { bytes -> "base64:${bytes.size}:${bytes.contentHashCode()}" },
                    effort = effort,
                ),
            )
            return result
        }
    }

    private class FakeChatStore(
        private val access: SessionAccess = SessionAccess.Ok(created = true),
        private val turnAlreadyStored: Boolean = false,
        private val storedReply: StoredReply? = null,
        private val storedHistory: List<ChatMessage> = listOf(ChatMessage("m", Role.USER, "I am buying this.")),
        /** Serve the posted turn back as the history, as the real store would. */
        private val echoTurns: Boolean = false,
        /**
         * Replies another turn of the session stored after this one read its history: in
         * the store when the count is taken, never in what Claude was sent (F19).
         */
        private val storedMeanwhile: List<ChatMessage> = emptyList(),
        /** V39's `shop_session_in_progress` for the account: the one a shop tablet may add to. */
        private val inProgress: String? = null,
    ) : ChatStore {
        override suspend fun shopSessionInProgress(userId: String) = inProgress
        val savedDigests = java.util.concurrent.CopyOnWriteArrayList<com.qualityverifier.server.db.Digest>()
        var digestUsageRows = 0
            private set
        /** What the route passed to ensureSession. Fixed by the endpoint, not resolved. */
        var storedAudience: Audience? = null
            private set

        override suspend fun recordSessionLocation(
            sessionId: String,
            userId: String,
            location: SessionLocation,
        ) {
            locations += location
        }

        /** What the route tried to store, so a test can assert it was or was not called. */
        val locations = mutableListOf<SessionLocation>()

        var assistantTurns = 0
            private set
        /** The text of the last assistant turn stored. */
        var lastAssistantText: String? = null
            private set
        var usageRows = 0
            private set
        var lastVerdictLevel: String? = null
            private set
        var lastVerdictLanguage: String? = null
            private set
        /** Null and zero are different here, which is the point — see V15. */
        var lastDefectCount: Int? = null
            private set
        var lastPreview: String? = null
            private set

        override suspend fun ensureSession(
            sessionId: String, userId: String, itemTypeId: String,
            previousSessionId: String?, intakeAnswers: String?, promptSha: String?,
            audience: Audience,
            dailyLimit: Int, testerDailyLimit: Int, pieceId: String?, pieceLabel: String?,
            pieceStudio: com.qualityverifier.server.db.PieceStudio, isFinal: Boolean,
            workers: List<WorkerSlot>,
            appVersionCode: Int?,
        ) = access.also {
            sawDailyLimit = dailyLimit
            sawTesterDailyLimit = testerDailyLimit
            storedAudience = audience
            sawPieceId = pieceId
            sawPieceLabel = pieceLabel
            sawPieceStudio = pieceStudio
            sawFinal = isFinal
            sawWorkers = workers
            sawAppVersionCode = appVersionCode
            ensuredSessions++
        }

        /** The studio answer and the final flag the route handed down (V34). */
        var sawPieceStudio: com.qualityverifier.server.db.PieceStudio? = null
            private set
        var sawFinal: Boolean? = null
            private set

        /** The versionCode the route read from X-App-Version; null when it sent none. */
        var sawAppVersionCode: Int? = null
            private set

        /** How many times the route reached ensureSession. */
        var ensuredSessions = 0
            private set

        override suspend fun replaceSessionWorkers(
            userId: String, sessionId: String, workers: List<WorkerSlot>,
        ) = true

        /** The slots the route handed down, already checked. */
        var sawWorkers: List<WorkerSlot> = emptyList()
            private set

        /** The piece the route handed down. The ownership rule is in the SQL. */
        var sawPieceId: String? = null
            private set

        /** The name the route handed down with it. Normalised in the store, not here. */
        var sawPieceLabel: String? = null
            private set

        /** What the route passed down, so a test can prove the config reaches the store. */
        var sawDailyLimit: Int? = null
            private set
        var sawTesterDailyLimit: Int? = null
            private set

        override suspend fun appendUserTurn(
            sessionId: String, messageId: String, text: String, blobHashes: List<String>,
            composed: Boolean, photoMeta: Map<String, JsonObject>,
        ) = (!turnAlreadyStored).also {
            sawComposed = composed
            sawPhotoMeta = photoMeta
            lastTurn = ChatMessage(messageId, Role.USER, text) to blobHashes
        }

        /** Whether the route marked the stored turn as the app's own. */
        var sawComposed: Boolean? = null
            private set

        /** The checked metadata the route handed down, by hash. */
        var sawPhotoMeta: Map<String, JsonObject>? = null
            private set

        private var lastTurn: Pair<ChatMessage, List<String>>? = null

        /** The text of the last user turn the route stored, or null for none (row 43). */
        val lastTurnText: String? get() = lastTurn?.first?.text

        override suspend fun replyAfter(sessionId: String, userMessageId: String) = storedReply

        /**
         * With [echoTurns], the stored turn as PostgresChatStore.history returns it: the
         * message and one Attachment per hash, built from the columns that query selects.
         * Ids are fixed per position, where Postgres makes random ones, so two runs compare.
         */
        override suspend fun history(sessionId: String, blobPath: (String) -> String): List<ChatMessage> {
            val (message, hashes) = lastTurn?.takeIf { echoTurns } ?: return storedHistory
            return listOf(
                message.copy(
                    attachments = hashes.mapIndexed { index, sha ->
                        Attachment(id = "attachment-$index", path = blobPath(sha.lowercase()), mimeType = "image/jpeg")
                    },
                ),
            )
        }

        /** Whether the route asked for a count, so a null result can be told from none asked. */
        var counted = false
            private set

        /**
         * Runs the route's counter over the replies PostgresChatStore would hand it: every
         * stored assistant reply, newest first, the one just stored first of all.
         */
        override suspend fun appendAssistantTurn(
            sessionId: String, text: String, preview: String,
            verdictLevelId: String?, verdictLanguage: String?,
            defectCount: ((List<String>) -> Int?)?,
        ): String {
            assistantTurns++
            lastAssistantText = text
            lastPreview = preview
            lastVerdictLevel = verdictLevelId
            lastVerdictLanguage = verdictLanguage
            val stored = (storedHistory + storedMeanwhile).filter { it.role == Role.ASSISTANT }.map { it.text }
            counted = defectCount != null
            lastDefectCount = defectCount?.invoke(listOf(text) + stored.asReversed())
            return "assistant-1"
        }

        override suspend fun recordUsage(
            userId: String, sessionId: String?, model: String?, usage: TokenUsage?,
            httpStatus: Int?, latencyMillis: Long, errorKind: String?, audience: Audience,
            callKind: String,
        ) {
            usageAudiences += callKind to audience
            if (callKind == "digest") digestUsageRows++ else usageRows++
        }

        /**
         * The audience each usage row was billed to, with its call kind, in order. Thread-
         * safe because notes are billed from the compactor's own coroutine.
         */
        val usageAudiences = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Audience>>()

        override suspend fun saveDigest(sessionId: String, digest: com.qualityverifier.server.db.Digest) {
            savedDigests += digest
        }
        override suspend fun digests(sessionId: String) = savedDigests.reversed()

        override suspend fun sessionsFor(userId: String) = emptyList<com.qualityverifier.server.db.SessionRow>()
        override suspend fun sessionDetail(userId: String, sessionId: String) = null
        override suspend fun markClientDeleted(userId: String, sessionId: String) = false
        override suspend fun blobBelongsTo(userId: String, sha: String) = false
    }

    private companion object {
        const val KEY = "a-signing-key-long-enough-to-be-real"
        val USER: String = UUID.randomUUID().toString()
    }
}

/** Auth is installed so the chat routes can authenticate; none of these tests use it. */
/**
 * An account of a given audience.
 *
 * The chat endpoints refuse an account belonging to the other app, so these tests need a
 * real account row rather than the null this used to return.
 */
private class AccountStore(
    private val audience: Audience = Audience.BUYER,
    /** A Kagua account on a shop's tablet (V39, row 12). */
    private val shopMode: Boolean = false,
) : com.qualityverifier.server.db.AuthStore {
    override suspend fun register(registration: com.qualityverifier.server.db.Registration) =
        com.qualityverifier.server.db.RegisterOutcome.InviteUnusable
    override suspend fun findUser(userId: String) = com.qualityverifier.server.db.UserRow(
        id = userId, displayName = "A Customer", accountType = "individual",
        businessName = null, disabled = false, isTester = false, audience = audience,
        shopMode = shopMode,
    )
    override suspend fun issueRefresh(
        userId: String, token: String, expiresAt: java.time.Instant,
        userAgent: String?, replaces: String?,
    ) = "unused"
    override suspend fun findRefresh(token: String) = null
    override suspend fun revokeChain(userId: String) = 0
    override suspend fun credentialsForPhone(phone: String) = emptyList<com.qualityverifier.server.db.Credentials>()
    override suspend fun recordFailedSignIn(userId: String, lockFor: java.time.Duration, threshold: Int) = 0
    override suspend fun clearFailedSignIns(userId: String) = Unit
    override suspend fun passwordHashFor(userId: String): String? = null
    override suspend fun setPasswordHash(userId: String, passwordHash: String) = Unit
    override suspend fun markAccountDeleted(userId: String) = Unit
}
