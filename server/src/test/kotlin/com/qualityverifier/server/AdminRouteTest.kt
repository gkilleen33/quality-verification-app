package com.qualityverifier.server

import com.qualityverifier.domain.Audience
import com.qualityverifier.domain.QualityRecord
import com.qualityverifier.server.admin.AccountDeleted
import com.qualityverifier.server.admin.AccountForDeletion
import com.qualityverifier.server.admin.AdminCredentials
import com.qualityverifier.server.admin.AdminMessageRow
import com.qualityverifier.server.admin.AdminRow
import com.qualityverifier.server.admin.AdminSessionRow
import com.qualityverifier.server.db.FeedbackStore
import com.qualityverifier.server.db.TesterFeedback
import com.qualityverifier.server.admin.AdminStore
import com.qualityverifier.server.admin.AiReportRow
import com.qualityverifier.server.admin.PostgresAdminStore
import com.qualityverifier.server.admin.AuditRow
import com.qualityverifier.server.admin.Base32
import com.qualityverifier.server.admin.InviteRow
import com.qualityverifier.server.admin.Overview
import com.qualityverifier.server.admin.Page
import com.qualityverifier.server.admin.Totp
import com.qualityverifier.server.admin.TrustedDevice
import com.qualityverifier.server.admin.UserRow
import com.qualityverifier.server.auth.Passwords
import com.qualityverifier.server.blobs.BlobStore
import com.qualityverifier.domain.MobileMoneyNetwork
import com.qualityverifier.domain.MpesaDirection
import com.qualityverifier.domain.MpesaType
import com.qualityverifier.server.terms.Agreement
import com.qualityverifier.server.terms.ConsentAction
import com.qualityverifier.server.terms.ConsentKind
import com.qualityverifier.server.tracker.TrackerDeletion
import com.qualityverifier.server.terms.TermsLanguage
import com.qualityverifier.server.tracker.TrackerTransactionRow
import com.qualityverifier.server.tracker.TrackerUnreadDay
import com.qualityverifier.text.TrackerConsentText
import java.math.BigDecimal
import java.time.LocalDate
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Duration
import java.time.Instant

/**
 * The admin portal's gates.
 *
 * This portal can read every customer's conversation and open their photographs, so the
 * tests worth writing are the refusals: no session, half a session, a session that skipped
 * the second factor, a form without a CSRF token. Each is one line away from a page that
 * hands workshop photographs to anybody who asks.
 */
class AdminRouteTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val secret = Base32.encode("12345678901234567890".toByteArray())

    // ------------------------------------------------------------------ refusals

    @Test
    fun `every page redirects to the login form without a session`() = testApplication {
        val app = withAdmin(FakeAdminStore())

        for (path in listOf(
            "/admin", "/admin/users", "/admin/assessments", "/admin/invites",
            "/admin/admins", "/admin/audit",
            "/admin/assessments/2ff77920-3928-46e5-8a77-5e16c1e901c6",
            "/admin/photos/${"a".repeat(64)}",
            "/admin/export/assessment/2ff77920-3928-46e5-8a77-5e16c1e901c6",
        )) {
            val response = app.get(path)
            assertEquals("for $path", HttpStatusCode.Found, response.status)
            assertEquals("for $path", "/admin/login", response.headers["Location"])
        }
    }

    @Test
    fun `a password alone reaches no customer data`() = testApplication {
        // The state between the two forms. If /admin served a page here, the second factor
        // would be decoration.
        val store = FakeAdminStore()
        val app = withAdmin(store)

        app.signInPassword()

        val response = app.get("/admin")
        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/admin/login", response.headers["Location"])
    }

    @Test
    fun `the wrong code leaves the session unusable`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signInPassword()

        val refused = app.submitForm("/admin/2fa", parameters { append("code", "000000") })

        assertEquals(HttpStatusCode.Unauthorized, refused.status)
        assertEquals("/admin/login", app.get("/admin").headers["Location"])
        // Counted against the lockout: otherwise the second factor is six digits with
        // unlimited guesses.
        assertEquals(1, store.failures)
    }

    @Test
    fun `a bad password and an unknown email are answered the same way`() = testApplication {
        // Any difference here turns the form into a way to find out who the admins are.
        val app = withAdmin(FakeAdminStore())

        val unknown = app.submitForm(
            "/admin/login",
            parameters { append("email", "nobody@example.com"); append("password", "whatever12345") },
        )
        val wrong = app.submitForm(
            "/admin/login",
            parameters { append("email", "admin@example.com"); append("password", "not-the-password") },
        )

        assertEquals(unknown.status, wrong.status)
        assertEquals(HttpStatusCode.Unauthorized, unknown.status)
        assertEquals(unknown.bodyAsText(), wrong.bodyAsText())
    }

    @Test
    fun `a disabled admin cannot sign in even with the right password`() = testApplication {
        val app = withAdmin(FakeAdminStore(disabled = true))

        val response = app.submitForm(
            "/admin/login",
            parameters { append("email", "admin@example.com"); append("password", PASSWORD) },
        )

        assertEquals(HttpStatusCode.Unauthorized, response.status)
    }

    @Test
    fun `a locked admin is told to wait rather than let through`() = testApplication {
        val app = withAdmin(FakeAdminStore(lockedUntil = Instant.now().plusSeconds(600)))

        val response = app.submitForm(
            "/admin/login",
            parameters { append("email", "admin@example.com"); append("password", PASSWORD) },
        )

        assertEquals(HttpStatusCode.TooManyRequests, response.status)
    }

    // ------------------------------------------------------------------ the happy path

    @Test
    fun `both factors together open the portal`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)

        app.signIn()

        val response = app.get("/admin")
        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.bodyAsText().contains("Overview"))
        assertEquals("the sign-in is recorded", 1, store.signIns)
        assertTrue(store.audits.any { it.action == "sign-in" })
    }

    @Test
    fun `opening a conversation is written to the audit log`() = testApplication {
        // The control that makes misuse detectable rather than theoretical. Without it,
        // "we would have noticed" is the whole of the protection.
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val response = app.get("/admin/assessments/$SESSION_ID")

        assertEquals(HttpStatusCode.OK, response.status)
        val entry = store.audits.firstOrNull { it.action == "read-assessment" }
        assertNotNull("opening a conversation must be recorded", entry)
        assertEquals(SESSION_ID, entry!!.target)
    }

    @Test
    fun `the conversation shows the photos inline`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val body = app.get("/admin/assessments/$SESSION_ID").bodyAsText()

        // Visible without a click-to-reveal: judging whether an assessment was accurate
        // means seeing what the assistant saw.
        assertTrue(body, body.contains("/admin/photos/$PHOTO_SHA"))
        assertTrue(body, body.contains("<img"))
    }

    @Test
    fun `customer text is escaped, not rendered`() = testApplication {
        // Chat text is whatever somebody typed. Rendered raw on a page that also holds a
        // CSRF token, a script tag would be stored XSS into account takeover.
        val store = FakeAdminStore(
            conversation = listOf(
                AdminMessageRow(
                    role = "USER",
                    text = "<script>alert('x')</script> and <img src=x onerror=y>",
                    createdAt = Instant.now(),
                    photoHashes = emptyList(),
                ),
            ),
        )
        val app = withAdmin(store)
        app.signIn()

        val body = app.get("/admin/assessments/$SESSION_ID").bodyAsText()

        assertFalse("a script tag must not survive", body.contains("<script>alert"))
        assertTrue("it should be visible as text", body.contains("&lt;script&gt;"))
    }

    // ------------------------------------------------- the two quality rates

    private fun piece(vararg counts: Int?) =
        QualityRecord.Piece("p${counts.hashCode()}", counts.toList())

    @Test
    fun `both rates are shown as sentences with their denominators`() = testApplication {
        val store = FakeAdminStore()
        // Ten pieces: seven clean first time, three flagged of which two were repaired.
        store.quality = mapOf(
            CUSTOMER_ID to (1..7).map { piece(0) } + listOf(
                piece(2, 0), piece(1, 0), piece(3, 1),
            ),
        )
        val app = withAdmin(store)
        app.signIn()

        val body = app.get("/admin/users").bodyAsText()

        assertTrue(body, body.contains("7 of the last 10 pieces came back with no defects the first time."))
        // Three flagged, not ten: the two windows are independent, so the repair
        // denominator counts only the pieces that had something to repair.
        assertTrue(body, body.contains("Of the 3 pieces with a defect flagged, 2 were confirmed repaired."))
    }

    // The rule behind the bug above, stated once so the next person meets it here rather
    // than in production. Compile-time: this only builds while every column
    // anonymise_user sets to NULL is nullable on the row type that reads it.
    @Test
    fun `every field a closed account loses is nullable on the row`() {
        val anonymised = UserRow(
            id = DELETED_ID,
            phone = null,
            name = null,
            businessName = null,
            // account_type survives anonymising — it says nothing about who they are.
            accountType = "individual",
            createdAt = Instant.now(),
            assessments = 0,
            deleted = true,
            isTester = false,
        )

        assertNull(anonymised.phone)
        // And the columns above really are the ones anonymising clears, so this test
        // cannot quietly start guarding a list that has moved on.
        val migration = File("db/migrations/V11__anonymise_on_delete.sql").readText()
        listOf("phone", "display_name", "business_name").forEach { column ->
            assertTrue(
                "V11 no longer sets $column to NULL — this test guards the wrong columns",
                Regex("""\b$column\s*=\s*NULL""").containsMatchIn(migration),
            )
        }
    }

    // Separating the two apps is the first thing any analysis has to do: a fundi working
    // through a morning's output and a buyer checking one table are different
    // populations, and a figure averaged over both describes neither.
    @Test
    fun `the users list says which app each account is for`() = testApplication {
        val app = withAdmin(FakeAdminStore())
        app.signIn()

        val body = app.get("/admin/users").bodyAsText()

        assertTrue("the producer account is marked", body.contains("Fundi Bora"))
        assertTrue("and Kagua's is named too", body.contains("Kagua"))
    }

    @Test
    fun `the users list can be narrowed to one app`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        app.get("/admin/users?app=fundi")

        assertEquals(Audience.FUNDI, store.sawUsersAudience)
    }

    @Test
    fun `the assessments list can be narrowed to one app`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        app.get("/admin/assessments?app=fundi")

        assertEquals(Audience.FUNDI, store.sawSessionsAudience)
    }

    // A hand-edited URL should widen rather than narrow. Narrowing to nothing produces an
    // empty page that reads as an account list with no accounts in it.
    @Test
    fun `an app nobody has heard of shows both`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        app.get("/admin/users?app=not-an-app")

        assertNull(store.sawUsersAudience)
    }

    // Choosing an app must not silently drop the filter already applied, or somebody
    // looking at evaluator runs loses that the moment they click Fundi Bora.
    @Test
    fun `the app links keep the evaluators filter`() = testApplication {
        val app = withAdmin(FakeAdminStore())
        app.signIn()

        val body = app.get("/admin/assessments?testers=1").bodyAsText()

        // &amp; rather than & — kotlinx.html escapes the attribute, which is correct
        // HTML and what a browser turns back into a plain ampersand.
        assertTrue(body, body.contains("/admin/assessments?testers=1&amp;app=fundi"))
    }

    // The search went into the app links as typed, so "&" ended the search, "#" started a
    // fragment the server never sees, and "+" came back as a space.
    @Test
    fun `row 101 - app links encode a search containing an ampersand, a hash, and a plus`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val typed = "Tables & Chairs #12 +1"

        val body = app.get("/admin/users?q=Tables%20%26%20Chairs%20%2312%20%2B1").bodyAsText()
        assertEquals(typed, store.sawSearch)

        // kotlinx.html writes the attribute's & as &amp;, which a browser reads back as &.
        val fundi = Regex("""href="([^"]*app=fundi)"""").find(body)?.groupValues?.get(1)
            ?.replace("&amp;", "&")
            ?: error("no Fundi Bora link on the page")
        assertEquals("/admin/users?q=Tables%20%26%20Chairs%20%2312%20%2B1&app=fundi", fundi)

        app.get(fundi)
        assertEquals("following the link searches for the same text", typed, store.sawSearch)
        assertEquals(Audience.FUNDI, store.sawUsersAudience)

        // And back to both apps, from the narrowed page.
        val narrowed = app.get(fundi).bodyAsText()
        val both = Regex("""href="(/admin/users\?q=[^"]*)">Both<""").find(narrowed)?.groupValues?.get(1)
            ?: error("no Both link on the narrowed page")
        app.get(both.replace("&amp;", "&"))
        assertEquals(typed, store.sawSearch)
        assertNull(store.sawUsersAudience)
    }

    // anonymise_user nulls the phone of a closed account and keeps the row, but UserRow
    // declared it non-null — so the constructor would have thrown the first time anybody
    // closed an account, taking the *whole* page down rather than that one row.
    //
    // Found while chasing a different 500 on this page and fixed alongside it; nobody
    // had hit it yet, because the page was already failing earlier in qualityRecords.
    // The list is the only place it bites: the assessments page uses a LEFT JOIN and
    // already treats the phone as nullable.
    @Test
    fun `a closed account does not take the users page down with it`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val response = app.get("/admin/users")

        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertTrue("the live account is still listed", body.contains("+254700000000"))
        assertTrue("and the closed one is marked as such", body.contains("(deleted)"))
        // Its assessments stay reachable. That is the point of anonymising rather than
        // deleting: the research record outlives the profile.
        assertTrue(body, body.contains("/admin/assessments?user=$DELETED_ID"))
    }

    @Test
    fun `under ten pieces the sentence says how many there really were`() = testApplication {
        // "3 of 10" for a maker with four pieces would read as seven failures that never
        // happened.
        val store = FakeAdminStore()
        store.quality = mapOf(
            CUSTOMER_ID to listOf(piece(0), piece(0), piece(0), piece(2, 0)),
        )
        val app = withAdmin(store)
        app.signIn()

        val body = app.get("/admin/users").bodyAsText()

        assertTrue(body, body.contains("3 of 4 pieces came back with no defects the first time."))
        // Singular, because one flagged piece is not "1 pieces".
        assertTrue(body, body.contains("Of the 1 piece with a defect flagged, 1 was confirmed repaired."))
    }

    @Test
    fun `an account with nothing assessed is not given a zero`() = testApplication {
        // Zero of zero is not a score, and rendering it as one would say something false
        // about somebody who has simply not started.
        val app = withAdmin(FakeAdminStore())
        app.signIn()

        val body = app.get("/admin/users").bodyAsText()

        assertTrue(body, body.contains("Nothing assessed yet"))
        assertFalse(body.contains("0 of 0"))
    }

    @Test
    fun `a flawless maker has no repair rate rather than a bad one`() = testApplication {
        val store = FakeAdminStore()
        store.quality = mapOf(CUSTOMER_ID to listOf(piece(0), piece(0)))
        val app = withAdmin(store)
        app.signIn()

        val body = app.get("/admin/users").bodyAsText()

        assertTrue(body, body.contains("2 of 2 pieces came back with no defects the first time."))
        // Never "0 of 0 repaired": nothing was flagged, so there was nothing to repair.
        assertTrue(body, body.contains("No defects flagged yet."))
    }

    @Test
    fun `an assessment's location is shown with a map link`() = testApplication {
        // The whole reason it is collected: a reviewer has to be able to tell which shop
        // an assessment happened in.
        val app = withAdmin(
            FakeAdminStore(latitude = 0.34760, longitude = 32.58250, accuracyM = 12.0),
        )
        app.signIn()

        val body = app.get("/admin/assessments/$SESSION_ID").bodyAsText()

        assertTrue(body, body.contains("0.34760, 32.58250"))
        // Accuracy travels with the point: without it a fix good to 12m and one good to
        // 2km read identically, and only one of them places a shop.
        assertTrue(body, body.contains("±12 m"))
        assertTrue(body, body.contains("openstreetmap.org"))
    }

    @Test
    fun `an assessment with no location says nothing about it`() = testApplication {
        // Null is the common case and means "not captured", never "no shop". An empty
        // row or a "no location" line would invite reading it the other way.
        val app = withAdmin(FakeAdminStore())
        app.signIn()

        val body = app.get("/admin/assessments/$SESSION_ID").bodyAsText()

        assertFalse(body.contains("Recorded at"))
        assertFalse(body.contains("openstreetmap.org"))
    }

    @Test
    fun `a verdict is drawn as cards rather than as the JSON it arrived in`() = testApplication {
        // What this page is for is judging an assessment, and it used to print the fenced
        // block verbatim — so the verdict, the one part a reviewer is grading, arrived as
        // raw JSON while the phone showed cards.
        val app = withAdmin(FakeAdminStore(conversation = listOf(assistantTurn(VERDICT_TURN))))
        app.signIn()

        val body = app.get("/admin/assessments/$SESSION_ID").bodyAsText()
        val shown = body.substringBefore("<details")

        assertTrue("the headline is the line somebody reads", shown.contains("Wobbles badly"))
        assertTrue(shown.contains("The back left joint has opened up."))
        // Headings come from the shared label set, the same one the handset uses.
        assertTrue("no verdict heading", shown.contains("VERDICT"))
        assertTrue("no defect field headings", shown.contains("WHAT I SEE"))
        assertTrue(shown.contains("WHAT IT MEANS FOR YOU"))
        assertTrue("the level should colour the card", shown.contains("lv-serious"))
        assertTrue("the severity chip is missing", shown.contains("STRUCTURAL · SERIOUS"))
        assertTrue("could-not-verify is part of the verdict", shown.contains("COULDN'T VERIFY"))
        assertTrue(shown.contains("Underside of the seat"))
        assertTrue("the suggested questions belong on the card", shown.contains("Is it repairable?"))

        // The block itself is still on the page, but collapsed rather than printed as the
        // turn: "what did the model actually send" is a fair question about a turn you are
        // grading, and the answer should not be the first thing on screen.
        assertFalse("the raw JSON must not be the turn", shown.contains("what_i_see"))
        assertFalse(shown.contains("qv-verdict"))
        assertTrue("the raw text should still be reachable", body.contains("What the model sent"))
        assertTrue(body.contains("what_i_see"))
    }

    @Test
    fun `verdict headings follow the language of the assessment`() = testApplication {
        // A Swahili finding under an English heading reads as a half-finished app on a
        // laptop for the same reason it does on a handset.
        val swahili = VERDICT_TURN.replace("\"language\": \"en\"", "\"language\": \"sw\"")
        val app = withAdmin(FakeAdminStore(conversation = listOf(assistantTurn(swahili))))
        app.signIn()

        val shown = app.get("/admin/assessments/$SESSION_ID").bodyAsText().substringBefore("<details")

        assertTrue("Swahili headings expected", shown.contains("UAMUZI"))
        assertTrue(shown.contains("NINACHOKIONA"))
        assertFalse("English headings should not appear too", shown.contains("WHAT I SEE"))
    }

    @Test
    fun `model output is escaped even when it is rendered as a card`() = testApplication {
        // The verdict is a model reading a customer's photographs, so it is untrusted for
        // the same reason the customer's own typing is — and it now passes through tags
        // rather than a single text node, which is where this could quietly regress.
        val hostile = VERDICT_TURN.replace("Wobbles badly", "<script>alert('x')</script>")
        val app = withAdmin(FakeAdminStore(conversation = listOf(assistantTurn(hostile))))
        app.signIn()

        val body = app.get("/admin/assessments/$SESSION_ID").bodyAsText()

        assertFalse("a script tag must not survive a rendered verdict", body.contains("<script>alert"))
        assertTrue("it should be visible as text", body.contains("&lt;script&gt;"))
    }

    @Test
    fun `a reply's markdown is rendered rather than shown as punctuation`() = testApplication {
        val turn = assistantTurn(
            """
            ## What I found

            The joint is **loose**, and the finish is *thin*.

            - Back left leg
            - Seat rail
            """.trimIndent(),
        )
        val app = withAdmin(FakeAdminStore(conversation = listOf(turn)))
        app.signIn()

        val body = app.get("/admin/assessments/$SESSION_ID").bodyAsText()

        assertTrue("bold should be a tag", body.contains("<strong>loose</strong>"))
        assertTrue("italic should be a tag", body.contains("<em>thin</em>"))
        // h3 rather than h1 or h2: the page owns those, and a model heading outranking
        // the page title would break the outline for a screen reader.
        assertTrue("a heading should be a heading", body.contains("<h3>"))
        assertTrue(body.contains("What I found"))
        assertTrue("the bullets should be one list", body.contains("<ul>"))
        assertFalse("the markers should not be visible", body.contains("**loose**"))
        // A plain prose turn hides nothing, so it should not offer to reveal anything.
        assertFalse(body.contains("What the model sent"))
    }

    @Test
    fun `a plan is drawn as the shots and tests it asks for`() = testApplication {
        // Half of judging an assessment is judging what it asked to be shown, and the
        // photographs further down the page are the answer to this list.
        val app = withAdmin(FakeAdminStore(conversation = listOf(assistantTurn(PLAN_TURN))))
        app.signIn()

        val shown = app.get("/admin/assessments/$SESSION_ID").bodyAsText().substringBefore("<details")

        assertTrue(shown.contains("Six photos and two quick tests."))
        assertTrue(shown.contains("Whole table, standing back"))
        assertTrue(shown.contains("Back left joint, close"))
        assertTrue(shown.contains("Rock it corner to corner"))
        assertTrue("the answer buttons are part of the test", shown.contains("It moves"))
        assertFalse("the raw JSON must not be the turn", shown.contains("qv-plan"))
    }

    @Test
    fun `admin responses are not cached and run no scripts`() = testApplication {
        // The back button after sign-out is the one moment somebody expects customer
        // photographs to be gone, and it is a browser cache decision rather than ours.
        val app = withAdmin(FakeAdminStore())
        app.signIn()

        for (path in listOf("/admin", "/admin/assessments/$SESSION_ID", "/admin/login")) {
            val headers = app.get(path).headers
            assertTrue("$path must not be stored", headers["Cache-Control"]!!.contains("no-store"))
            assertEquals("$path", "no-referrer", headers["Referrer-Policy"])
            assertEquals("$path", "nosniff", headers["X-Content-Type-Options"])
            val csp = headers["Content-Security-Policy"]!!
            // No JavaScript anywhere on these pages, so an escaping mistake should stay a
            // rendering bug rather than becoming account takeover.
            assertTrue("$path: $csp", csp.contains("default-src 'none'"))
            assertTrue("$path: $csp", csp.contains("form-action 'self'"))
            assertTrue("$path: $csp", csp.contains("frame-ancestors 'none'"))
        }
    }

    // ------------------------------------------------- remembered browsers

    @Test
    fun `a remembered browser skips the code but still needs the password`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        // First sign-in, asking to be remembered. The client keeps the cookie.
        app.signInPassword()
        app.submitForm(
            "/admin/2fa",
            parameters { append("code", currentCode()); append("remember", "on") },
        )
        assertEquals("the browser should have been remembered", 1, store.devicesTrusted)

        // Sign in again: password only, no code submitted.
        app.signOut()
        app.signInPassword()

        // Straight in, without visiting /admin/2fa.
        assertEquals(HttpStatusCode.OK, app.get("/admin/invites").status)
        assertTrue(
            "the sign-in should be recorded as using a remembered browser",
            store.audits.any { it.action == "sign-in" && it.detail == "remembered browser" },
        )
    }

    @Test
    fun `a bad password is still refused on a remembered browser`() = testApplication {
        // The cookie replaces the second factor, not the first.
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signInPassword()
        app.submitForm("/admin/2fa", parameters { append("code", currentCode()); append("remember", "on") })
        app.signOut()

        val response = app.submitForm(
            "/admin/login",
            parameters { append("email", "admin@example.com"); append("password", "wrong") },
        )

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals(HttpStatusCode.Found, app.get("/admin/invites").status)
    }

    @Test
    fun `one admin's remembered browser is not another admin's second factor`() = testApplication {
        // The cookie is looked up by hash and then checked against the account signing in.
        // Without that check, any issued cookie would satisfy anybody's second factor.
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signInPassword()
        app.submitForm("/admin/2fa", parameters { append("code", currentCode()); append("remember", "on") })
        app.signOut()
        // Re-point the stored device at somebody else, leaving the browser's cookie intact.
        val hash = store.trusted.keys.single()
        store.trusted[hash] = OTHER_ADMIN_ID

        app.signInPassword()

        // Half a session only: the code is still required.
        assertEquals(HttpStatusCode.Found, app.get("/admin/invites").status)
    }

    @Test
    fun `changing a password forgets remembered browsers`() = testApplication {
        // A password change is usually a response to somebody else having had access, and a
        // remembered browser needs only the password.
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val csrf = app.csrfToken()

        app.submitForm(
            "/admin/password",
            parameters {
                append("csrf", csrf)
                append("current", PASSWORD)
                append("next", "a-brand-new-long-password")
            },
        )

        assertTrue(ADMIN_ID in store.devicesRevokedFor)
    }

    @Test
    fun `row 100 - change-own-password audit line gives the number of browsers forgotten`() = testApplication {
        // The line once read "forgot $forgotten remembered browser(s)" word for word: the
        // dollar sign was escaped, so the template never ran.
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signInPassword()
        app.submitForm("/admin/2fa", parameters { append("code", currentCode()); append("remember", "on") })
        // A second remembered browser of this admin's, and one of somebody else's that the
        // change must neither forget nor count.
        store.trusted["another-browser"] = ADMIN_ID
        store.trusted["someone-elses-browser"] = OTHER_ADMIN_ID
        val csrf = app.csrfToken()

        app.submitForm(
            "/admin/password",
            parameters {
                append("csrf", csrf)
                append("current", PASSWORD)
                append("next", "a-brand-new-long-password")
            },
        )

        val line = store.audits.single { it.action == "change-own-password" }
        assertEquals("forgot 2 remembered browser(s)", line.detail)
        assertEquals(setOf("someone-elses-browser"), store.trusted.keys)
    }

    @Test
    fun `an admin can forget their own remembered browsers`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val csrf = app.csrfToken()
        app.submitForm("/admin/devices/revoke", parameters { append("csrf", csrf) })

        assertTrue(ADMIN_ID in store.devicesRevokedFor)
        assertTrue(store.audits.any { it.action == "revoke-devices" })
    }

    @Test
    fun `the remembered-browser cookie is HttpOnly, SameSite and Secure by default`() = testApplication {
        // Secure comes from an explicit flag, not from the request scheme: nginx proxies to
        // this process over plain http, so deriving it would ship a cookie granting a
        // thirty-day second-factor bypass that a browser would send in clear.
        val store = FakeAdminStore()
        application {
            module(
                version = "test",
                database = null,
                // No secureCookie override — production's default is what is under test.
                admin = Admin(store, BlobStore(folder.newFolder()), FakeFeedback(), FakeApiKeyStore(), FakeApiStore(), "a-signing-key-long-enough-to-be-real"),
            )
        }
        val app = createClient { followRedirects = false }

        // No cookie jar: a Secure cookie is not returned over http, so the session is
        // carried by hand. Without this the flow never reaches the device cookie and the
        // test passes by checking nothing — which is how it read on the first attempt.
        val login = app.submitForm(
            "/admin/login",
            parameters { append("email", "admin@example.com"); append("password", PASSWORD) },
        )
        val sessionCookie = login.headers.getAll("Set-Cookie").orEmpty()
            .first { it.startsWith("kagua_admin=") }
            .substringBefore(';')

        val response = app.submitForm(
            "/admin/2fa",
            parameters { append("code", currentCode()); append("remember", "on") },
        ) {
            header(HttpHeaders.Cookie, sessionCookie)
        }

        assertEquals("the browser should have been remembered", 1, store.devicesTrusted)
        val setCookie = response.headers.getAll("Set-Cookie").orEmpty()
            .first { it.startsWith(DEVICE_COOKIE_NAME) }
        assertTrue("must be Secure: $setCookie", setCookie.contains("Secure", ignoreCase = true))
        assertTrue("must be HttpOnly: $setCookie", setCookie.contains("HttpOnly", ignoreCase = true))
        assertTrue("must be SameSite=Strict: $setCookie", setCookie.contains("SameSite=Strict"))
        assertTrue("must be scoped to /admin: $setCookie", setCookie.contains("Path=/admin"))
        // Thirty days, so a browser stops presenting it even if the row outlives the check.
        assertTrue("must carry a max age: $setCookie", setCookie.contains("Max-Age=2592000"))
    }

    // ------------------------------------------------------------ 2FA reset

    @Test
    fun `resetting another admin's 2FA needs your own password`() = testApplication {
        // The one action in the portal that hands out a working credential, so a borrowed
        // session is not enough on its own.
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val csrf = app.csrfToken()
        val response = app.submitForm(
            "/admin/admins/$OTHER_ADMIN_ID/reset-2fa",
            parameters { append("csrf", csrf); append("password", "not-my-password") },
        )

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals("nothing should have been reset", 0, store.totpResets)
    }

    @Test
    fun `you cannot reset your own 2FA`() = testApplication {
        // Otherwise somebody holding a borrowed session moves the second factor onto their
        // own phone without ever knowing the password.
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val csrf = app.csrfToken()
        val response = app.submitForm(
            "/admin/admins/$ADMIN_ID/reset-2fa",
            parameters { append("csrf", csrf); append("password", PASSWORD) },
        )

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals(0, store.totpResets)
    }

    @Test
    fun `a reset issues a new secret and forgets the target's remembered browsers`() = testApplication {
        // The forgetting is the part that matters: a remembered browser would let the
        // person who lost their authenticator keep signing in and never enrol the new
        // secret, leaving an account whose second factor exists only in the database.
        val store = FakeAdminStore()
        store.trusted["some-hash"] = OTHER_ADMIN_ID
        val app = withAdmin(store)
        app.signIn()

        val csrf = app.csrfToken()
        val response = app.submitForm(
            "/admin/admins/$OTHER_ADMIN_ID/reset-2fa",
            parameters { append("csrf", csrf); append("password", PASSWORD) },
        )

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(1, store.totpResets)
        assertTrue(OTHER_ADMIN_ID in store.devicesRevokedFor)
        assertTrue(
            "the reset must name who did it and to whom",
            store.audits.any { it.action == "reset-2fa" && it.target == "other@example.com" },
        )
        // Shown once, to the admin who performed it — they hand it over in person.
        assertTrue(response.bodyAsText().contains("other@example.com"))
    }

    @Test
    fun `a reset without a CSRF token does nothing`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        app.submitForm(
            "/admin/admins/$OTHER_ADMIN_ID/reset-2fa",
            parameters { append("password", PASSWORD) },
        )

        assertEquals(0, store.totpResets)
    }

    @Test
    fun `the enrolment page shows a scannable QR and the typed secret`() = testApplication {
        val store = FakeAdminStore(totpConfirmed = false)
        val app = withAdmin(store)
        app.signInPassword()

        val body = app.get("/admin/2fa").bodyAsText()

        assertTrue("no QR on the page", body.contains("<svg"))
        assertTrue("no fallback secret", body.contains(secret))
        assertTrue("should offer to remember the browser", body.contains("""name="remember""""))
    }

    // ---------------------------------------------------------- evaluators

    @Test
    fun `an invite can be created for an evaluator, and the audit says so`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val csrf = app.csrfToken()

        app.submitForm(
            "/admin/invites",
            parameters { append("csrf", csrf); append("label", "Amina"); append("tester", "on") },
        )

        assertEquals(listOf(true), store.invitesGrantingTester)
        val entry = store.audits.single { it.action == "create-invite" }
        assertTrue("who was made an evaluator is the part worth recording", entry.detail!!.contains("evaluator"))
    }

    @Test
    fun `an invite without the box ticked grants nothing`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val csrf = app.csrfToken()

        app.submitForm("/admin/invites", parameters { append("csrf", csrf); append("label", "A buyer") })

        assertEquals(listOf(false), store.invitesGrantingTester)
    }

    // This form is the only way a Fundi Bora account can come into existence: registration
    // reads the audience off the code, and no client may ask for one. If the select stops
    // reaching the store, the producer app becomes unreachable with nothing failing.
    @Test
    fun `an invite can be created for Fundi Bora`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val csrf = app.csrfToken()

        app.submitForm(
            "/admin/invites",
            parameters {
                append("csrf", csrf); append("label", "Antony"); append("audience", "fundi")
            },
        )

        assertEquals(listOf(Audience.FUNDI), store.invitesFor)
        val entry = store.audits.single { it.action == "create-invite" }
        assertTrue(
            "which app the account is for belongs in the audit line",
            entry.detail!!.contains("Fundi Bora"),
        )
    }

    // The two are independent axes. Our own evaluator testing the coaching app is the
    // obvious combination, and a form that folded them together could not express it.
    @Test
    fun `an invite can grant both an evaluator and Fundi Bora`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val csrf = app.csrfToken()

        app.submitForm(
            "/admin/invites",
            parameters {
                append("csrf", csrf); append("tester", "on"); append("audience", "fundi")
            },
        )

        assertEquals(listOf(true), store.invitesGrantingTester)
        assertEquals(listOf(Audience.FUNDI), store.invitesFor)
    }

    // Shop mode comes from the code (row 12), so this form is the only way a shop's tablet
    // gets it: if the box stopped reaching the store, every tablet would keep its customers'
    // assessments, with nothing failing.
    @Test
    fun `row 12 - the invite form issues a shop-tablet code, and the audit says so`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val csrf = app.csrfToken()

        val body = app.submitForm(
            "/admin/invites",
            parameters { append("csrf", csrf); append("label", "Mama Njeri's shop"); append("shop", "on") },
        ).bodyAsText()

        assertEquals(listOf(true), store.invitesGrantingShopMode)
        assertEquals(listOf(Audience.BUYER), store.invitesFor)
        assertTrue(body, body.contains("shop tablet"))
        val entry = store.audits.single { it.action == "create-invite" }
        assertTrue(entry.detail!!, entry.detail!!.contains("shop tablet"))
    }

    @Test
    fun `row 12 - an invite without the shop box is not a shop code`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val csrf = app.csrfToken()

        app.submitForm("/admin/invites", parameters { append("csrf", csrf); append("label", "A buyer") })

        assertEquals(listOf(false), store.invitesGrantingShopMode)
    }

    // A shop code is Kagua's. Ticked on a Fundi Bora code, it is refused rather than dropped:
    // whoever ticked it meant a tablet, and an account in the wrong app cannot be changed.
    @Test
    fun `row 12 - a shop-tablet code for Fundi Bora is refused`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val csrf = app.csrfToken()

        val body = app.submitForm(
            "/admin/invites",
            parameters { append("csrf", csrf); append("shop", "on"); append("audience", "fundi") },
        ).bodyAsText()

        assertEquals(0, store.invitesCreated)
        assertTrue(body, body.contains("Kagua only"))
    }

    @Test
    fun `an invite with no app named is for the app that already exists`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val csrf = app.csrfToken()

        app.submitForm(
            "/admin/invites",
            parameters { append("csrf", csrf); append("audience", "not-an-app") },
        )

        assertEquals(listOf(Audience.BUYER), store.invitesFor)
    }

    @Test
    fun `an existing account can be promoted and demoted`() = testApplication {
        // Somebody hired after they registered should not need a second account.
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val csrf = app.csrfToken()
        app.submitForm(
            "/admin/users/$CUSTOMER_ID/tester",
            parameters { append("csrf", csrf); append("tester", "1") },
        )
        app.submitForm(
            "/admin/users/$CUSTOMER_ID/tester",
            parameters { append("csrf", csrf); append("tester", "0") },
        )

        assertEquals(listOf(CUSTOMER_ID to true, CUSTOMER_ID to false), store.testerChanges)
        // Audited both ways: the flag decides whose assessments count as pilot findings, so
        // a silent change to it would quietly alter a research result.
        assertTrue(store.audits.any { it.action == "mark-tester" && it.target == CUSTOMER_ID })
        assertTrue(store.audits.any { it.action == "unmark-tester" && it.target == CUSTOMER_ID })
    }

    @Test
    fun `promoting without a CSRF token does nothing`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        app.submitForm("/admin/users/$CUSTOMER_ID/tester", parameters { append("tester", "1") })

        assertTrue(store.testerChanges.isEmpty())
    }

    @Test
    fun `an unknown account cannot be promoted`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val csrf = app.csrfToken()

        val response = app.submitForm(
            "/admin/users/99999999-9999-9999-9999-999999999999/tester",
            parameters { append("csrf", csrf); append("tester", "1") },
        )

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertTrue(store.testerChanges.isEmpty())
    }

    // ------------------------------------------------------------------ row 73: deletion

    @Test
    fun `row 73 - an admin deletes an account from the portal`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val response = app.deleteAccount(CUSTOMER_ID, "Kagua", "call", app.csrfToken())

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(listOf(CUSTOMER_ID), store.accountsDeleted)
        val line = store.audits.single { it.action == "delete-account" }
        assertEquals(CUSTOMER_ID, line.target)
        val detail = line.detail.orEmpty()
        assertTrue(detail, detail.contains("anonymised=true"))
        assertTrue(detail, detail.contains("confirmed_by=call"))
        assertTrue(detail, detail.contains("app=kagua"))
        assertFalse("no number in the audit: $detail", detail.contains("254") || detail.contains("0700"))
        assertFalse("no name in the audit: $detail", detail.contains("A Buyer"))
        val body = response.bodyAsText()
        assertTrue(body.contains("Deleted the Kagua account. Its assessments stay under a random ID."))
        // The list read after the deletion shows the row without its number.
        assertFalse(body, body.contains("+254700000000"))
    }

    @Test
    fun `row 73 - deleting without a CSRF token does nothing`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val response = app.deleteAccount(CUSTOMER_ID, "Kagua", "call", csrf = null)

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertTrue(store.accountsDeleted.isEmpty())
        assertTrue(store.audits.any { it.action == "csrf-rejected" })
        assertFalse(store.audits.any { it.action == "delete-account" })
    }

    @Test
    fun `row 73 - deleting without the app's name typed does nothing`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val response = app.deleteAccount(CUSTOMER_ID, "", "call", app.csrfToken())

        assertEquals(HttpStatusCode.BadRequest, response.status)
        val body = response.bodyAsText()
        assertTrue(body, body.contains("Type Kagua to confirm. Nothing was deleted."))
        assertTrue("the page again", body.contains("Delete this Kagua account"))
        assertTrue(store.accountsDeleted.isEmpty())
        assertFalse(store.audits.any { it.action == "delete-account" })
    }

    @Test
    fun `row 73 - the wrong app's name is refused`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val response = app.deleteAccount(CUSTOMER_ID, "Fundi Bora", "call", app.csrfToken())

        assertEquals(HttpStatusCode.BadRequest, response.status)
        val body = response.bodyAsText()
        assertTrue(body, body.contains("Type Kagua to confirm. Nothing was deleted."))
        assertTrue("the page again", body.contains("Delete this Kagua account"))
        assertTrue(store.accountsDeleted.isEmpty())
        assertFalse(store.audits.any { it.action == "delete-account" })
    }

    @Test
    fun `row 73 - the app's name passes in any capitals and with spaces at either end`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val csrf = app.csrfToken()

        val kagua = app.deleteAccount(CUSTOMER_ID, "kagua", "call", csrf)
        val fundi = app.deleteAccount(FUNDI_ID, " fundi bora ", "call", csrf)

        assertEquals(HttpStatusCode.OK, kagua.status)
        assertEquals(HttpStatusCode.OK, fundi.status)
        assertEquals(listOf(CUSTOMER_ID, FUNDI_ID), store.accountsDeleted)
    }

    @Test
    fun `row 73 - fundibora is refused`() = testApplication {
        // The space inside the name is part of it; only spaces at either end are ignored.
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val csrf = app.csrfToken()

        for (typed in listOf("fundibora", "fundi  bora")) {
            val response = app.deleteAccount(FUNDI_ID, typed, "call", csrf)
            assertEquals("for '$typed'", HttpStatusCode.BadRequest, response.status)
            val body = response.bodyAsText()
            assertTrue(body, body.contains("Type Fundi Bora to confirm. Nothing was deleted."))
            assertTrue("the page again", body.contains("Delete this Fundi Bora account"))
        }
        assertTrue(store.accountsDeleted.isEmpty())
        assertFalse(store.audits.any { it.action == "delete-account" })
    }

    @Test
    fun `row 73 - the confirmation method is required`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val csrf = app.csrfToken()

        val none = app.deleteAccount(CUSTOMER_ID, "Kagua", null, csrf)
        val email = app.deleteAccount(CUSTOMER_ID, "Kagua", "email", csrf)

        for (response in listOf(none, email)) {
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertTrue(response.bodyAsText().contains("Choose how the request was confirmed. Nothing was deleted."))
        }
        assertTrue(store.accountsDeleted.isEmpty())

        app.deleteAccount(CUSTOMER_ID, "Kagua", "message", csrf)
        app.deleteAccount(FUNDI_ID, "Fundi Bora", "internal", csrf)

        val details = store.audits.filter { it.action == "delete-account" }.map { it.detail.orEmpty() }
        assertEquals(2, details.size)
        assertTrue(details[0], details[0].endsWith("confirmed_by=message"))
        assertTrue(details[1], details[1].endsWith("confirmed_by=internal"))
    }

    @Test
    fun `row 73 - an id that is not a uuid is answered as not found`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val csrf = app.csrfToken()
        // "1-1-1-1-1" passes UUID.fromString but not PostgreSQL's cast; the fake, like the
        // database, refuses it unless the route sends the canonical form.
        for (id in listOf("not-a-uuid", "1-1-1-1-1")) {
            val page = app.get("/admin/users/$id/delete")
            val post = app.deleteAccount(id, "Kagua", "call", csrf)
            for (response in listOf(page, post)) {
                assertEquals("for $id", HttpStatusCode.NotFound, response.status)
                assertTrue(response.bodyAsText().contains("That account could not be found."))
            }
        }
        assertTrue(store.accountsDeleted.isEmpty())
    }

    @Test
    fun `row 73 - an unknown account is answered as not found`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val unknown = "99999999-9999-9999-9999-999999999999"

        val page = app.get("/admin/users/$unknown/delete")
        val post = app.deleteAccount(unknown, "Kagua", "call", app.csrfToken())

        assertEquals(HttpStatusCode.NotFound, page.status)
        assertEquals(HttpStatusCode.NotFound, post.status)
        assertTrue(store.accountsDeleted.isEmpty())
    }

    @Test
    fun `row 73 - an already deleted account is reported, and the audit says so`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val page = app.get("/admin/users/$DELETED_ID/delete")
        val post = app.deleteAccount(DELETED_ID, "Kagua", "call", app.csrfToken())

        for (response in listOf(page, post)) {
            assertEquals(HttpStatusCode.Conflict, response.status)
            assertTrue(response.bodyAsText().contains("That account was already deleted. Nothing changed."))
        }
        val line = store.audits.single { it.action == "delete-account" }
        assertTrue(line.detail.orEmpty(), line.detail.orEmpty().contains("anonymised=false"))
    }

    @Test
    fun `row 73 - deleting a linked shop row deletes that row and not its Fundi Bora account`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val page = app.get("/admin/users/$SHOP_ID/delete").bodyAsText()
        val post = app.deleteAccount(SHOP_ID, "Kagua", "call", app.csrfToken())

        assertTrue(page, page.contains("The Fundi Bora account on this number is not deleted."))
        assertEquals(listOf(SHOP_ID), store.accountsDeleted)
        assertTrue(
            post.bodyAsText().contains(
                "Deleted the Kagua shop account. The Fundi Bora account on the same number was not changed.",
            ),
        )
        val detail = store.audits.single { it.action == "delete-account" }.detail.orEmpty()
        assertTrue(detail, detail.contains("shop=true"))
    }

    @Test
    fun `row 73 - deleting a Fundi Bora account says its shop account goes too`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val page = app.get("/admin/users/$FUNDI_ID/delete").bodyAsText()
        val post = app.deleteAccount(FUNDI_ID, "Fundi Bora", "call", app.csrfToken())

        assertTrue(page, page.contains("Kagua shop account is deleted with it, and its tablet is signed out."))
        assertTrue(page, page.contains("Delete this Fundi Bora account"))
        // What anonymise_user clears for a Fundi Bora account beyond the profile (V43).
        assertTrue(page, page.contains("Deleting also removes its ExpenseLog records"))
        assertTrue(page, page.contains("and its studio names."))
        val detail = store.audits.single { it.action == "delete-account" }.detail.orEmpty()
        assertTrue(detail, detail.contains("app=fundi_bora"))
        assertTrue(detail, detail.contains("linked_shop_deleted=true"))
        assertTrue(
            post.bodyAsText().contains(
                "Deleted the Fundi Bora account, its ExpenseLog records, and its Kagua shop account. " +
                    "Their assessments stay under a random ID.",
            ),
        )
    }

    @Test
    fun `row 73 - a deleted account has no Delete link`() = testApplication {
        val app = withAdmin(FakeAdminStore())
        app.signIn()

        val body = app.get("/admin/users").bodyAsText()

        assertTrue(body, body.contains("/admin/users/$CUSTOMER_ID/delete"))
        assertTrue(body, body.contains("/admin/users/$FUNDI_ID/delete"))
        assertFalse(body, body.contains("/admin/users/$DELETED_ID/delete"))
    }

    @Test
    fun `row 73 - the confirmation page names the app, the name and the number`() = testApplication {
        val app = withAdmin(FakeAdminStore())
        app.signIn()

        val kagua = app.get("/admin/users/$CUSTOMER_ID/delete")
        val shop = app.get("/admin/users/$SHOP_ID/delete").bodyAsText()

        assertEquals(HttpStatusCode.OK, kagua.status)
        val body = kagua.bodyAsText()
        assertTrue(body, body.contains("Delete this Kagua account"))
        assertTrue(body, body.contains("App: Kagua · Name: A Buyer · Number: +254700000000"))
        assertTrue(body, body.contains("<strong>Kagua</strong>") && body.contains("to confirm:"))
        // A shop has no number of its own; the page shows the Fundi Bora account's, as the list does.
        assertTrue(shop, shop.contains("App: Kagua · Name: — · Number: +254711111111 (the Fundi Bora account"))
        // No method is chosen in advance.
        assertFalse(body, body.contains("checked"))
    }

    @Test
    fun `row 73 - a number typed as 0712 is searched as +254712`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val body = app.get("/admin/users?q=0712%20345%20678").bodyAsText()

        assertEquals("+254712345678", store.sawSearch)
        // The box still shows what the admin typed.
        assertTrue(body, body.contains("value=\"0712 345 678\""))
        assertTrue(body, body.contains("full phone number, name or business"))
    }

    @Test
    fun `row 73 - a phone-shaped search is audited without its digits`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        for (typed in listOf("0712%20345%20678", "%2B254712345678", "0712", "(0712)-345.678")) {
            app.get("/admin/users?q=$typed")
        }

        val details = store.audits.filter { it.action == "search-users" }.map { it.detail.orEmpty() }
        assertEquals(4, details.size)
        details.forEach { detail ->
            assertEquals("searched by phone number", detail)
            assertFalse(detail, detail.any { it.isDigit() })
        }
    }

    @Test
    fun `row 73 - a number typed in five hyphenated groups is still a number`() = testApplication {
        // Java's UUID.fromString takes "07-12-34-56-78"; the id check the Users search makes for
        // row 102 must not, or the number would be searched as typed and audited with its digits.
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        app.get("/admin/users?q=07-12-34-56-78")

        assertEquals("+254712345678", store.sawSearch)
        assertEquals("searched by phone number", store.audits.single { it.action == "search-users" }.detail)
    }

    @Test
    fun `row 102 - a search by an account's whole id is searched unchanged`() = testApplication {
        // How the AI reply reports page links an account to its row on the Users page.
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val allDigits = "12345678-1234-4123-8123-123456789012"

        app.get("/admin/users?q=$REPORTING_ACCOUNT")
        assertEquals(REPORTING_ACCOUNT, store.sawSearch)
        // An id made only of digits is still an id, never a number.
        app.get("/admin/users?q=$allDigits")
        assertEquals(allDigits, store.sawSearch)
        assertEquals(
            listOf(REPORTING_ACCOUNT, allDigits),
            store.audits.filter { it.action == "search-users" }.map { it.detail },
        )
    }

    @Test
    fun `row 73 - a name search is audited as typed`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        app.get("/admin/users?q=Wanjiru")
        assertEquals("Wanjiru", store.sawSearch)
        app.get("/admin/users?q=2020%20Furniture")

        assertEquals("2020 Furniture", store.sawSearch)
        assertEquals(
            listOf("Wanjiru", "2020 Furniture"),
            store.audits.filter { it.action == "search-users" }.map { it.detail },
        )
    }

    @Test
    fun `row 73 - phone-shaped is digits with an optional plus once separators are gone`() {
        listOf("0712 345 678", "+254712345678", "0712", "(0712) 345-678", "0712.345.678", "0712\t345")
            .forEach { assertTrue("'$it' is phone-shaped", com.qualityverifier.server.routes.isPhoneShaped(it)) }
        listOf("Wanjiru", "2020 Furniture", "+", "", "()", "0712x", "++254712", "0712${Char(0xA0)}345")
            .forEach { assertFalse("'$it' is not phone-shaped", com.qualityverifier.server.routes.isPhoneShaped(it)) }
    }

    // ------------------------------------------------------------------ row 89: ExpenseLog records

    @Test
    fun `row 89 - an admin deletes a user's ExpenseLog records`() = testApplication {
        val store = FakeAdminStore()
        val expenseLog = ExpenseLogWorld()
        expenseLog.sending(FUNDI_ID)
        val app = withAdmin(store, expenseLog = expenseLog)
        app.signIn()

        val page = app.get("/admin/users/$FUNDI_ID/delete-expenselog-records").bodyAsText()
        val response = app.deleteExpenseLog(FUNDI_ID, "ExpenseLog", "message", app.csrfToken())

        assertTrue(page, page.contains("The server holds 212 ExpenseLog payments and 14 daily counts for this account."))
        assertEquals(HttpStatusCode.OK, response.status)
        // Once, from the portal, with no app version (V46).
        assertEquals(listOf<Int?>(null), expenseLog.records.deletionAppVersions)
        assertEquals(FUNDI_ID to TrackerDeletion(2, 1, sendingWithdrawn = true), expenseLog.records.deletions.single())
        val line = store.audits.single { it.action == "delete-expenselog-records" }
        assertEquals(FUNDI_ID, line.target)
        assertEquals("transactions=2; unread_days=1; sending_withdrawn=true; confirmed_by=message", line.detail)
        val body = response.bodyAsText()
        assertTrue(
            body,
            body.contains("Deleted 2 ExpenseLog payments and 1 daily count, and turned sending off. The account was not changed."),
        )
        // The account itself is untouched.
        assertTrue(store.accountsDeleted.isEmpty())
    }

    @Test
    fun `row 89 - without a CSRF token nothing is deleted`() = testApplication {
        val store = FakeAdminStore()
        val expenseLog = ExpenseLogWorld()
        expenseLog.sending(FUNDI_ID)
        val app = withAdmin(store, expenseLog = expenseLog)
        app.signIn()

        val response = app.deleteExpenseLog(FUNDI_ID, "ExpenseLog", "call", csrf = null)

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertTrue(expenseLog.records.deletions.isEmpty())
        assertTrue(store.audits.any { it.action == "csrf-rejected" })
        assertFalse(store.audits.any { it.action == "delete-expenselog-records" })
    }

    @Test
    fun `row 89 - ExpenseLog typed in any capitals passes, and another word is refused`() = testApplication {
        val store = FakeAdminStore()
        val expenseLog = ExpenseLogWorld()
        val app = withAdmin(store, expenseLog = expenseLog)
        app.signIn()
        val csrf = app.csrfToken()

        for (typed in listOf("Fundi Bora", "expense log", "")) {
            val refused = app.deleteExpenseLog(FUNDI_ID, typed, "call", csrf)
            assertEquals("for '$typed'", HttpStatusCode.BadRequest, refused.status)
            val body = refused.bodyAsText()
            assertTrue(body, body.contains("Type ExpenseLog to confirm. Nothing was deleted."))
            // Only the ExpenseLog page carries this; the Users list has the link's words too.
            assertTrue("the page again", body.contains("The server holds"))
        }
        assertTrue(expenseLog.records.deletions.isEmpty())

        val passed = app.deleteExpenseLog(FUNDI_ID, " expenselog ", "call", csrf)

        assertEquals(HttpStatusCode.OK, passed.status)
        assertEquals(1, expenseLog.records.deletions.size)
    }

    @Test
    fun `row 89 - the confirmation method is required`() = testApplication {
        val store = FakeAdminStore()
        val expenseLog = ExpenseLogWorld()
        val app = withAdmin(store, expenseLog = expenseLog)
        app.signIn()
        val csrf = app.csrfToken()

        val none = app.deleteExpenseLog(FUNDI_ID, "ExpenseLog", null, csrf)
        val email = app.deleteExpenseLog(FUNDI_ID, "ExpenseLog", "email", csrf)

        for (response in listOf(none, email)) {
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertTrue(response.bodyAsText().contains("Choose how the request was confirmed. Nothing was deleted."))
        }
        assertTrue(expenseLog.records.deletions.isEmpty())
        assertFalse(store.audits.any { it.action == "delete-expenselog-records" })

        app.deleteExpenseLog(FUNDI_ID, "ExpenseLog", "internal", csrf)

        val detail = store.audits.single { it.action == "delete-expenselog-records" }.detail.orEmpty()
        assertTrue(detail, detail.endsWith("confirmed_by=internal"))
    }

    @Test
    fun `row 89 - a Kagua row has no ExpenseLog link, and the route refuses it`() = testApplication {
        val store = FakeAdminStore()
        val expenseLog = ExpenseLogWorld()
        val app = withAdmin(store, expenseLog = expenseLog)
        app.signIn()
        val csrf = app.csrfToken()

        val list = app.get("/admin/users").bodyAsText()

        assertTrue(list, list.contains("/admin/users/$FUNDI_ID/delete-expenselog-records"))
        assertFalse(list, list.contains("/admin/users/$CUSTOMER_ID/delete-expenselog-records"))
        assertFalse(list, list.contains("/admin/users/$SHOP_ID/delete-expenselog-records"))
        for (id in listOf(CUSTOMER_ID, SHOP_ID)) {
            val page = app.get("/admin/users/$id/delete-expenselog-records")
            val post = app.deleteExpenseLog(id, "ExpenseLog", "call", csrf)
            for (response in listOf(page, post)) {
                assertEquals("for $id", HttpStatusCode.BadRequest, response.status)
                assertTrue(response.bodyAsText().contains("ExpenseLog uses Fundi Bora accounts only. Nothing was deleted."))
            }
        }
        assertTrue(expenseLog.records.deletions.isEmpty())
    }

    @Test
    fun `row 89 - a deleted account's ExpenseLog records are not deleted again`() = testApplication {
        val store = FakeAdminStore()
        val expenseLog = ExpenseLogWorld()
        val app = withAdmin(store, expenseLog = expenseLog)
        app.signIn()
        val csrf = app.csrfToken()
        app.deleteAccount(FUNDI_ID, "Fundi Bora", "call", csrf)

        val page = app.get("/admin/users/$FUNDI_ID/delete-expenselog-records")
        val post = app.deleteExpenseLog(FUNDI_ID, "ExpenseLog", "call", csrf)

        for (response in listOf(page, post)) {
            assertEquals(HttpStatusCode.Conflict, response.status)
            assertTrue(response.bodyAsText().contains("That account was deleted; its ExpenseLog records went with it."))
        }
        assertTrue(expenseLog.records.deletions.isEmpty())
        assertFalse(app.get("/admin/users").bodyAsText().contains("/admin/users/$FUNDI_ID/delete-expenselog-records"))
    }

    @Test
    fun `row 89 - the withdrawal leaves the phone unable to send until the person agrees again`() = testApplication {
        val store = FakeAdminStore()
        val expenseLog = ExpenseLogWorld()
        expenseLog.sending(FUNDI_ID)
        val gate = expenseLog.world.gate
        val app = withAdmin(store, expenseLog = expenseLog)
        app.signIn()

        // Read once, so the consent check holds the answer in its cache. The clock does not
        // move, so only the route's forget can make the next read see the withdrawal.
        assertTrue(gate.trackerSendingInForce(FUNDI_ID))

        app.deleteExpenseLog(FUNDI_ID, "ExpenseLog", "call", app.csrfToken())

        assertFalse("the route must clear the cached answer", gate.trackerSendingInForce(FUNDI_ID))
        // Nothing turns sending back on but a new agreement, which the app's own route records.
        expenseLog.world.consents.agree(
            FUNDI_ID,
            Agreement(Audience.FUNDI, TrackerConsentText.VERSION, TermsLanguage.ENGLISH, "a".repeat(64), 4),
            listOf(ConsentKind.TRACKER_SEND),
        )
        gate.forget(FUNDI_ID)
        assertTrue(gate.trackerSendingInForce(FUNDI_ID))
    }

    @Test
    fun `row 89 - a second deletion removes nothing and records zero counts`() = testApplication {
        val store = FakeAdminStore()
        val expenseLog = ExpenseLogWorld()
        expenseLog.sending(FUNDI_ID)
        val app = withAdmin(store, expenseLog = expenseLog)
        app.signIn()
        val csrf = app.csrfToken()

        app.deleteExpenseLog(FUNDI_ID, "ExpenseLog", "call", csrf)
        val again = app.deleteExpenseLog(FUNDI_ID, "ExpenseLog", "call", csrf)

        assertEquals(HttpStatusCode.OK, again.status)
        assertEquals(TrackerDeletion(0, 0, sendingWithdrawn = false), expenseLog.records.deletions[1].second)
        // One withdrawal, not two.
        assertEquals(
            1,
            expenseLog.world.consents.rows.count { it.kind == ConsentKind.TRACKER_SEND && it.action == ConsentAction.WITHDRAWN },
        )
        assertTrue(
            again.bodyAsText().contains(
                "Deleted 0 ExpenseLog payments and 0 daily counts. Sending was already off. The account was not changed.",
            ),
        )
        assertEquals(
            "transactions=0; unread_days=0; sending_withdrawn=false; confirmed_by=call",
            store.audits.filter { it.action == "delete-expenselog-records" }[1].detail,
        )
    }

    @Test
    fun `row 89 - without ExpenseLog's store the portal offers no ExpenseLog action`() = testApplication {
        // A server with no database has neither the store nor the consent check.
        val app = withAdmin(FakeAdminStore())
        app.signIn()

        val list = app.get("/admin/users").bodyAsText()
        val page = app.get("/admin/users/$FUNDI_ID/delete-expenselog-records")

        assertFalse(list, list.contains("delete-expenselog-records"))
        assertEquals(HttpStatusCode.NotFound, page.status)
    }

    @Test
    fun `the assessment list can be filtered to evaluators`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        app.get("/admin/assessments")
        assertEquals(false, store.sawTestersOnly)

        app.get("/admin/assessments?testers=1")
        assertEquals(true, store.sawTestersOnly)
    }

    @Test
    fun `an evaluator's critique is shown with the conversation`() = testApplication {
        val critique = TesterFeedback(
            sessionId = SESSION_ID,
            mistakes = "yes",
            mistakesDetail = "Called a dowel a tenon",
            adviceStars = 4,
            itemQuality = 7,
            extraFeedback = "Good on the joints",
        )
        val store = FakeAdminStore(byTester = true, critique = critique)
        val app = withAdmin(store, feedback = FakeFeedback(critique))
        app.signIn()

        val body = app.get("/admin/assessments/$SESSION_ID").bodyAsText()

        assertTrue("no critique panel", body.contains("The evaluator's review"))
        assertTrue(body.contains("Called a dowel a tenon"))
        assertTrue("the stars should be rendered", body.contains("4 of 5"))
        assertTrue(body.contains("7 of 10"))
        assertTrue(body.contains("Good on the joints"))
        // And the page says plainly that this is a staff run.
        assertTrue(body.contains("Exclude from pilot findings"))
    }

    @Test
    fun `a conversation with no critique shows no panel`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val body = app.get("/admin/assessments/$SESSION_ID").bodyAsText()

        assertFalse(body.contains("The evaluator's review"))
    }

    @Test
    fun `an evaluator's typed text is escaped, not rendered`() = testApplication {
        // Same rule as the conversation itself: this text comes from a person.
        val critique = TesterFeedback(
            sessionId = SESSION_ID,
            mistakes = "yes",
            mistakesDetail = "<script>alert('x')</script>",
            adviceStars = 1,
            itemQuality = 1,
            extraFeedback = null,
        )
        val store = FakeAdminStore(byTester = true, critique = critique)
        val app = withAdmin(store, feedback = FakeFeedback(critique))
        app.signIn()

        val body = app.get("/admin/assessments/$SESSION_ID").bodyAsText()

        assertFalse("a script tag reached the page", body.contains("<script>alert"))
        assertTrue("the text should still be readable", body.contains("&lt;script&gt;"))
    }

    // ---------------------------------------------------------- API keys

    @Test
    fun `a new key is shown once and never again`() = testApplication {
        // Only its hash is stored. A key that could be re-read from the portal would mean a
        // stolen admin session hands over the whole corpus without leaving a "key created"
        // line in the audit log.
        val keys = FakeApiKeyStore(labels = emptyList())
        val store = FakeAdminStore()
        val app = withAdmin(store, apiKeys = keys)
        app.signIn()
        val csrf = app.csrfToken()

        val body = app.submitForm(
            "/admin/api-keys",
            parameters { append("csrf", csrf); append("label", "research pull") },
        ).bodyAsText()

        val secret = keys.issued.keys.single()
        assertTrue("the key itself must appear once", body.contains(secret))
        // And not on the next page load.
        assertFalse(app.get("/admin/api-keys").bodyAsText().contains(secret))
        assertTrue(store.audits.any { it.action == "create-api-key" })
    }

    @Test
    fun `the page warns what a key can read`() = testApplication {
        // Somebody creating one should not have to infer the blast radius.
        val app = withAdmin(FakeAdminStore())
        app.signIn()

        val body = app.get("/admin/api-keys").bodyAsText()

        assertTrue(body.contains("These read everything"))
        assertTrue(body.contains("photograph"))
    }

    @Test
    fun `a key can be revoked`() = testApplication {
        val keys = FakeApiKeyStore()
        val store = FakeAdminStore()
        val app = withAdmin(store, apiKeys = keys)
        app.signIn()
        val csrf = app.csrfToken()
        val id = keys.issued.values.first()

        app.submitForm("/admin/api-keys/$id/revoke", parameters { append("csrf", csrf) })

        assertNull("a revoked key must not authenticate", keys.idFor(keys.anyKey()))
        assertTrue(store.audits.any { it.action == "revoke-api-key" })
    }

    @Test
    fun `creating a key without a CSRF token does nothing`() = testApplication {
        val keys = FakeApiKeyStore(labels = emptyList())
        val app = withAdmin(FakeAdminStore(), apiKeys = keys)
        app.signIn()

        app.submitForm("/admin/api-keys", parameters { append("label", "sneaky") })

        assertTrue(keys.issued.isEmpty())
    }

    @Test
    fun `a key needs a label, so it can be identified later`() = testApplication {
        val keys = FakeApiKeyStore(labels = emptyList())
        val app = withAdmin(FakeAdminStore(), apiKeys = keys)
        app.signIn()
        val csrf = app.csrfToken()

        val response = app.submitForm("/admin/api-keys", parameters { append("csrf", csrf) })

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertTrue(keys.issued.isEmpty())
    }

    @Test
    fun `the key list needs a session`() = testApplication {
        val app = withAdmin(FakeAdminStore())

        assertEquals(HttpStatusCode.Found, app.get("/admin/api-keys").status)
    }

    // ------------------------------------------------------------------ CSRF

    @Test
    fun `a mutating form without the token is refused`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()

        val response = app.submitForm("/admin/invites", parameters { append("label", "someone") })

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertEquals("nothing may be created", 0, store.invitesCreated)
        assertTrue("and it is recorded", store.audits.any { it.action == "csrf-rejected" })
    }

    @Test
    fun `a mutating form with the token is accepted`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val token = app.csrfToken()

        val response = app.submitForm(
            "/admin/invites",
            parameters { append("label", "a tester"); append("csrf", token) },
        )

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(1, store.invitesCreated)
        assertTrue(store.audits.any { it.action == "create-invite" })
    }

    @Test
    fun `a stale token from another session does not work`() = testApplication {
        val app = withAdmin(FakeAdminStore())
        app.signIn()

        val response = app.submitForm(
            "/admin/invites",
            parameters { append("label", "x"); append("csrf", "clearly-not-the-token") },
        )

        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    // ------------------------------------------------------------------ policy

    @Test
    fun `the last admin who can sign in cannot be disabled`() = testApplication {
        // Recovering from nobody being able to sign in needs a script over SSM, which is
        // the situation this portal exists to avoid.
        val store = FakeAdminStore(activeAdmins = 1)
        val app = withAdmin(store)
        app.signIn()
        val token = app.csrfToken()

        val response = app.submitForm(
            "/admin/admins/00000000-0000-0000-0000-000000000009/disable",
            parameters { append("csrf", token) },
        )

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(0, store.disabledCalls)
    }

    @Test
    fun `an admin cannot disable themselves`() = testApplication {
        val store = FakeAdminStore(activeAdmins = 3)
        val app = withAdmin(store)
        app.signIn()
        val token = app.csrfToken()

        val response = app.submitForm(
            "/admin/admins/$ADMIN_ID/disable",
            parameters { append("csrf", token) },
        )

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(0, store.disabledCalls)
    }

    @Test
    fun `a new admin needs a long password, because of what the account can read`() = testApplication {
        val store = FakeAdminStore()
        val app = withAdmin(store)
        app.signIn()
        val token = app.csrfToken()

        val response = app.submitForm(
            "/admin/admins",
            parameters {
                append("name", "Someone"); append("email", "new@example.com")
                append("password", "short"); append("csrf", token)
            },
        )

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(0, store.adminsCreated)
    }

    @Test
    fun `a photo the system does not know about is not served from disk`() = testApplication {
        // Content-addressed storage plus a path that takes a hash is exactly the shape
        // where "any 64 hex characters" quietly becomes "any file in the blob directory".
        val blobs = BlobStore(folder.newFolder())
        val orphan = BlobStore.hash("not referenced by anything".toByteArray())
        runBlocking { blobs.put(orphan, "not referenced by anything".toByteArray()) }
        val app = withAdmin(FakeAdminStore(knownBlobs = emptySet()), blobs)
        app.signIn()

        assertEquals(HttpStatusCode.NotFound, app.get("/admin/photos/$orphan").status)
        assertEquals(HttpStatusCode.BadRequest, app.get("/admin/photos/not-a-hash").status)
    }

    @Test
    fun `an export leaves photos out unless asked, and says which it did`() = testApplication {
        val bytes = "a photograph".toByteArray()
        val blobs = BlobStore(folder.newFolder())
        val sha = BlobStore.hash(bytes)
        runBlocking { blobs.put(sha, bytes) }
        val store = FakeAdminStore(
            conversation = listOf(
                AdminMessageRow("USER", "here it is", Instant.now(), listOf(sha)),
            ),
            knownBlobs = setOf(sha),
        )
        val app = withAdmin(store, blobs)
        app.signIn()

        val without = app.get("/admin/export/assessment/$SESSION_ID").bodyAsText()
        val with = app.get("/admin/export/assessment/$SESSION_ID?photos=true").bodyAsText()

        assertFalse("photos must be left out by default", without.contains("photos_base64"))
        assertTrue("the hash is still there", without.contains(sha))
        assertTrue("asked for, they are included", with.contains("photos_base64"))
        // Both are audited, and the entry says which kind it was — an export with photos
        // is a different thing to have taken away.
        val exports = store.audits.filter { it.action == "export-assessment" }
        assertEquals(2, exports.size)
        assertTrue(exports.any { it.detail == "without photos" })
        assertTrue(exports.any { it.detail == "with photos" })
    }

    // ------------------------------------------------------------------ AI reply reports (row 102)

    @Test
    fun `row 102 - the portal lists reports newest first`() = testApplication {
        val store = FakeAdminStore()
        store.aiReports = listOf(
            aiReport(NEWER_REPORT_SESSION, Instant.parse("2026-12-17T10:00:00Z"), note = "It said <b>glue</b> & clamp"),
            aiReport(OLDER_REPORT_SESSION, Instant.parse("2026-12-16T10:00:00Z"), reason = "offensive", language = "en", audience = Audience.BUYER),
        )
        val app = withAdmin(store)
        app.signIn()

        val body = app.get("/admin/ai-reports").bodyAsText()

        assertTrue(body.contains("<h1>AI reply reports</h1>"))
        assertTrue("the navigation links the page", body.contains("href=\"/admin/ai-reports\""))
        listOf("Received", "App", "Reason", "Shown in", "Note", "Account", "Reply").forEach {
            assertTrue(it, body.contains("<th>$it</th>"))
        }
        assertTrue("newest first, as the store gives them", body.indexOf(NEWER_REPORT_SESSION) < body.indexOf(OLDER_REPORT_SESSION))
        assertTrue(body.contains("Wrong or misleading"))
        assertTrue(body.contains("Offensive or harmful"))
        assertTrue(body.contains("Kiswahili"))
        assertTrue(body.contains("English"))
        // The note escaped, as every user's text on these pages is.
        assertTrue(body.contains("It said &lt;b&gt;glue&lt;/b&gt; &amp; clamp"))
        assertFalse(body.contains("<b>glue</b>"))
        assertTrue(body.contains("href=\"/admin/users?q=$REPORTING_ACCOUNT\""))
        assertTrue(body.contains("href=\"/admin/assessments/$NEWER_REPORT_SESSION\""))
        // Opening the page is audited, as opening an assessment is; the line holds no note.
        val line = store.audits.single { it.action == "read-ai-reports" }
        assertFalse(line.detail.orEmpty().contains("glue"))
        // The store's own order.
        assertTrue(PostgresAdminStore.AI_REPORTS_PAGE.contains("order by r.created_at desc"))
    }

    @Test
    fun `row 102 - the portal shows deleted for an account deleted since its report`() = testApplication {
        val store = FakeAdminStore()
        store.aiReports = listOf(
            aiReport(NEWER_REPORT_SESSION, Instant.now(), accountDeleted = true),
            // An account whose row is gone altogether: user_id set to null.
            aiReport(OLDER_REPORT_SESSION, Instant.now().minusSeconds(60)).copy(userId = null),
        )
        val app = withAdmin(store)
        app.signIn()

        val body = app.get("/admin/ai-reports").bodyAsText()

        assertEquals(2, Regex("""<span class="muted">deleted</span>""").findAll(body).count())
        assertFalse("no link to a deleted account", body.contains("/admin/users?q="))
    }

    @Test
    fun `row 102 - the portal home counts the last 7 days' reports`() = testApplication {
        val store = FakeAdminStore()
        store.aiReportsLastWeek = 3
        val app = withAdmin(store)
        app.signIn()

        val home = app.get("/admin").bodyAsText()
        val empty = app.get("/admin/ai-reports").bodyAsText()

        assertTrue(home, home.contains("<a href=\"/admin/ai-reports\">AI reply reports, last 7 days: 3</a>"))
        assertTrue(PostgresAdminStore.AI_REPORTS_LAST_WEEK.contains("created_at > now() - interval '7 days'"))
        assertTrue(empty.contains("No reports yet."))
    }

    private fun aiReport(
        sessionId: String,
        at: Instant,
        reason: String = "wrong",
        language: String = "sw",
        note: String? = null,
        audience: Audience = Audience.FUNDI,
        accountDeleted: Boolean = false,
    ) = AiReportRow(
        id = java.util.UUID.randomUUID().toString(),
        createdAt = at,
        audience = audience,
        reason = reason,
        shownLanguage = language,
        note = note,
        userId = REPORTING_ACCOUNT,
        accountDeleted = accountDeleted,
        sessionId = sessionId,
        messageId = java.util.UUID.randomUUID().toString(),
    )

    // ------------------------------------------------------------------ harness

    private fun ApplicationTestBuilder.withAdmin(
        store: AdminStore,
        blobs: BlobStore = BlobStore(folder.newFolder()),
        feedback: FeedbackStore = FakeFeedback(),
        apiKeys: FakeApiKeyStore = FakeApiKeyStore(),
        /** ExpenseLog's records and the terms, for row 89; production passes module's own. */
        expenseLog: ExpenseLogWorld? = null,
    ): HttpClient {
        application {
            module(
                version = "test",
                database = null,
                admin = Admin(store, blobs, feedback, apiKeys, FakeApiStore(), "a-signing-key-long-enough-to-be-real", secureCookie = false),
                terms = expenseLog?.world?.terms,
                tracker = expenseLog?.tracker,
            )
        }
        return createClient {
            install(HttpCookies)
            // Redirects are the assertion in several tests, so they must not be followed.
            followRedirects = false
        }
    }

    private suspend fun HttpClient.signInPassword() {
        submitForm(
            "/admin/login",
            parameters { append("email", "admin@example.com"); append("password", PASSWORD) },
        )
    }

    private suspend fun HttpClient.signIn() {
        signInPassword()
        submitForm("/admin/2fa", parameters { append("code", currentCode()) })
    }

    /** Signs out the way the page does. Keeps the device cookie — only the session goes. */
    private suspend fun HttpClient.signOut() {
        val csrf = csrfToken()
        submitForm("/admin/logout", parameters { append("csrf", csrf) })
    }

    /**
     * ExpenseLog's records and consents as row 89 needs them: the fake store, the terms world
     * whose consent check it shares, and the bundle `module` takes.
     */
    private class ExpenseLogWorld {
        val world = TermsWorld()
        val records = FakeTrackerStore().also { it.consents = world.consents }
        val tracker = Tracker(records, null)

        /** [userId] agreed to read and send under the wording in force, with two payments and one daily count held. */
        suspend fun sending(userId: String) {
            world.consents.agree(
                userId,
                Agreement(Audience.FUNDI, TrackerConsentText.VERSION, TermsLanguage.ENGLISH, "a".repeat(64), 3),
                listOf(ConsentKind.TRACKER_READ, ConsentKind.TRACKER_SEND),
            )
            listOf("SKA1B2C3D4", "SKA1B2C3D5").forEach { code ->
                records.transactions[FakeTrackerStore.Key(userId, MobileMoneyNetwork.MPESA, code)] =
                    TrackerTransactionRow(
                        network = MobileMoneyNetwork.MPESA, code = code, direction = MpesaDirection.OUT,
                        type = MpesaType.SEND, amountKes = BigDecimal("1500.00"), feeKes = null,
                        balanceAfterKes = null, occurredAtMillis = 1_762_934_400_000, counterparty = null,
                        counterpartyNameCode = null, counterpartyMaskedCode = null, parserVersion = 1,
                        appVersion = 3,
                    )
            }
            val day = LocalDate.of(2026, 12, 1)
            records.unread[Triple(userId, MobileMoneyNetwork.MPESA, day)] =
                TrackerUnreadDay(MobileMoneyNetwork.MPESA, day, unread = 2, parserVersion = 1, appVersion = 3)
        }
    }

    /** Posts row 89's form. A null leaves that field out of the form. */
    private suspend fun HttpClient.deleteExpenseLog(
        id: String,
        typed: String?,
        confirmedBy: String?,
        csrf: String?,
    ) = submitForm(
        "/admin/users/$id/delete-expenselog-records",
        parameters {
            csrf?.let { append("csrf", it) }
            typed?.let { append("confirm", it) }
            confirmedBy?.let { append("confirmed_by", it) }
        },
    )

    /** Posts row 73's Delete form. A null leaves that field out of the form. */
    private suspend fun HttpClient.deleteAccount(
        id: String,
        typed: String?,
        confirmedBy: String?,
        csrf: String?,
    ) = submitForm(
        "/admin/users/$id/delete",
        parameters {
            csrf?.let { append("csrf", it) }
            typed?.let { append("confirm", it) }
            confirmedBy?.let { append("confirmed_by", it) }
        },
    )

    private fun currentCode(): String =
        Totp.generate("12345678901234567890".toByteArray(), System.currentTimeMillis() / 1000 / 30)

    /** Scrapes the token out of a rendered page, the way a browser would submit it. */
    private suspend fun HttpClient.csrfToken(): String {
        val body = get("/admin/invites").bodyAsText()
        return Regex("""name="csrf" value="([^"]+)"""").find(body)?.groupValues?.get(1)
            ?: error("no CSRF token on the page")
    }

    private class FakeFeedback(private val critique: TesterFeedback? = null) : FeedbackStore {
        override suspend fun save(userId: String, feedback: TesterFeedback) =
            error("the portal never writes evaluator feedback")

        override suspend fun feedbackFor(sessionId: String) = critique
    }

    private inner class FakeAdminStore(
        private val disabled: Boolean = false,
        private val lockedUntil: Instant? = null,
        private val activeAdmins: Int = 3,
        private val conversation: List<AdminMessageRow> = listOf(
            AdminMessageRow("USER", "I am buying this.", Instant.now(), listOf(PHOTO_SHA)),
            AdminMessageRow("ASSISTANT", "Here is the plan.", Instant.now(), emptyList()),
        ),
        private val knownBlobs: Set<String> = setOf(PHOTO_SHA),
        private val totpConfirmed: Boolean = true,
        private val byTester: Boolean = false,
        private val latitude: Double? = null,
        private val longitude: Double? = null,
        private val accuracyM: Double? = null,
        val critique: TesterFeedback? = null,
    ) : AdminStore {
        /** Set by a test that cares; empty means every account reads "nothing assessed yet". */
        var quality: Map<String, List<QualityRecord.Piece>> = emptyMap()

        override suspend fun qualityRecords(userIds: List<String>) =
            quality.filterKeys { it in userIds }

        val audits = mutableListOf<AuditRow>()
        var failures = 0
            private set
        var signIns = 0
            private set
        var invitesCreated = 0
            private set
        val invitesGrantingTester = mutableListOf<Boolean>()
        val invitesGrantingShopMode = mutableListOf<Boolean>()
        val invitesFor = mutableListOf<Audience>()
        val testerChanges = mutableListOf<Pair<String, Boolean>>()
        var adminsCreated = 0
            private set
        var disabledCalls = 0
            private set
        var totpResets = 0
            private set
        var devicesRevokedFor = mutableListOf<String>()
            private set
        /** Hash -> the admin it belongs to. Set by a test to simulate a remembered browser. */
        val trusted = mutableMapOf<String, String>()
        var devicesTrusted = 0
            private set

        /** The AI reply reports the page lists, in the store's order (V48, row 102). */
        var aiReports: List<AiReportRow> = emptyList()
        /** What the home page's count says. */
        var aiReportsLastWeek = 0

        override suspend fun aiReports(limit: Int, offset: Int) = Page(aiReports, hasMore = false)

        override suspend fun overview() = Overview(1, 1, 1, 1, 1, emptyList(), aiReportsLastWeek = aiReportsLastWeek)

        override suspend fun credentialsFor(email: String): AdminCredentials? =
            if (email.lowercase() != "admin@example.com") null
            else AdminCredentials(
                id = ADMIN_ID,
                email = "admin@example.com",
                name = "An Admin",
                passwordHash = PASSWORD_HASH,
                totpSecret = secret,
                totpConfirmed = totpConfirmed,
                lockedUntil = lockedUntil,
                disabled = disabled,
            )

        override suspend fun createAdmin(
            email: String, name: String, passwordHash: String, createdBy: String?,
        ): Pair<String, String>? {
            adminsCreated++
            return "new-id" to Totp.newSecret()
        }

        override suspend fun confirmTotp(adminId: String) = Unit
        override suspend fun recordSignIn(adminId: String) { signIns++ }
        override suspend fun recordFailure(adminId: String, lockFor: Duration, threshold: Int): Int {
            failures++
            return failures
        }

        override suspend fun setPasswordHash(adminId: String, hash: String) = Unit

        override suspend fun setTester(userId: String, isTester: Boolean): Boolean {
            if (userId != CUSTOMER_ID) return false
            testerChanges += userId to isTester
            return true
        }

        override suspend fun resetTotp(adminId: String): String? {
            totpResets++
            return if (adminId == OTHER_ADMIN_ID) Totp.newSecret() else null
        }

        override suspend fun trustDevice(
            adminId: String, tokenHash: String, label: String?, expiresAt: Instant,
        ) {
            devicesTrusted++
            trusted[tokenHash] = adminId
        }

        override suspend fun trustedDevice(tokenHash: String): TrustedDevice? =
            trusted[tokenHash]?.let {
                TrustedDevice(
                    id = "device-1", adminId = it, label = "a browser",
                    createdAt = Instant.now(), lastUsedAt = null,
                    expiresAt = Instant.now().plusSeconds(3600),
                )
            }

        override suspend fun touchTrustedDevice(id: String) = Unit

        override suspend fun trustedDevices(adminId: String) =
            trusted.filterValues { it == adminId }.map {
                TrustedDevice("device-1", adminId, "a browser", Instant.now(), null, Instant.now().plusSeconds(3600))
            }

        override suspend fun revokeTrustedDevices(adminId: String): Int {
            devicesRevokedFor += adminId
            val before = trusted.size
            trusted.entries.removeAll { it.value == adminId }
            return before - trusted.size
        }
        override suspend fun setDisabled(adminId: String, disabled: Boolean) { disabledCalls++ }
        override suspend fun admins() = listOf(
            AdminRow(ADMIN_ID, "admin@example.com", "An Admin", Instant.now(), null, null, false, true),
            AdminRow(OTHER_ADMIN_ID, "other@example.com", "Other Admin", Instant.now(), null, null, false, true),
        )

        override suspend fun activeAdminCount() = activeAdmins
        override suspend fun invites() = listOf(
            InviteRow(
                "ABCD-2345", "a buyer", Instant.now(), null, 0,
                grantsTester = false, audience = Audience.BUYER,
            ),
            InviteRow(
                "EFGH-6789", "an evaluator", Instant.now(), null, 0,
                grantsTester = true, audience = Audience.BUYER,
            ),
            InviteRow(
                "IJKL-2345", "a fundi", Instant.now(), null, 0,
                grantsTester = false, audience = Audience.FUNDI,
            ),
        )

        override suspend fun createInvite(
            code: String,
            label: String?,
            grantsTester: Boolean,
            audience: Audience,
            grantsShopMode: Boolean,
        ): Boolean {
            invitesGrantingTester += grantsTester
            invitesGrantingShopMode += grantsShopMode
            invitesFor += audience
            invitesCreated++
            return true
        }

        override suspend fun revokeInvite(code: String) = true
        var sawUsersAudience: Audience? = null
            private set

        /** The search text the Users list handed the store last (row 73's number search). */
        var sawSearch: String? = null
            private set

        /** Accounts deleted in this test, so a second deletion answers as anonymise_user does. */
        private val deletedHere = mutableSetOf<String>()

        /**
         * The list as the database returns it. An account deleted in this test loses its
         * number and name, as anonymise_user's would, and a shop loses its owner's number once
         * the owner is deleted.
         */
        private fun rows(): List<UserRow> {
            val customerGone = CUSTOMER_ID in deletedHere
            val fundiGone = FUNDI_ID in deletedHere
            return listOf(
                UserRow(
                    CUSTOMER_ID, "+254700000000".takeUnless { customerGone },
                    "A Buyer".takeUnless { customerGone }, "individual", null,
                    Instant.now(), 1, deleted = customerGone, isTester = false,
                    audience = Audience.BUYER,
                ),
                // A closed account. anonymise_user nulls the phone, the name and the
                // business but keeps the row, so the list has to render one.
                UserRow(
                    DELETED_ID, null, null, null, null,
                    Instant.now(), 3, deleted = true, isTester = false,
                    audience = Audience.BUYER,
                ),
                UserRow(
                    FUNDI_ID, "+254711111111".takeUnless { fundiGone },
                    "A Maker".takeUnless { fundiGone }, "individual", null,
                    Instant.now(), 5, deleted = fundiGone, isTester = false,
                    audience = Audience.FUNDI,
                ),
                // The Fundi Bora account's Kagua shop (V43, row 53): no number of its own.
                UserRow(
                    SHOP_ID, null, null, null, null,
                    Instant.now(), 2, deleted = SHOP_ID in deletedHere || fundiGone,
                    isTester = false, audience = Audience.BUYER, shopMode = true,
                    shopOfUserId = FUNDI_ID, shopOfPhone = "+254711111111".takeUnless { fundiGone },
                ),
            )
        }

        override suspend fun users(
            limit: Int,
            offset: Int,
            search: String?,
            audience: Audience?,
        ): Page<UserRow> {
            sawUsersAudience = audience
            sawSearch = search
            return Page(rows(), hasMore = false)
        }

        /** Every account id the portal asked to delete, in order (row 73). */
        val accountsDeleted = mutableListOf<String>()

        /**
         * PostgreSQL refuses anything but a uuid in `?::uuid` with an error, which the portal
         * would answer 500; so must the fake, or a route that skipped its id check would pass.
         * The canonical form only: `UUID.fromString` accepts "1-1-1-1-1", which PostgreSQL
         * refuses.
         */
        private fun requireCanonicalUuid(userId: String) =
            require(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$").matches(userId)) {
                "not a uuid PostgreSQL accepts: $userId"
            }

        override suspend fun account(userId: String): AccountForDeletion? {
            requireCanonicalUuid(userId)
            val user = rows().firstOrNull { it.id == userId } ?: return null
            val isFundi = user.audience == Audience.FUNDI
            return AccountForDeletion(
                user = user,
                hasLiveShop = isFundi && SHOP_ID !in deletedHere && !user.deleted,
                expenseLogPayments = if (isFundi && !user.deleted) 212 else 0,
                expenseLogDailyCounts = if (isFundi && !user.deleted) 14 else 0,
            )
        }

        override suspend fun deleteAccount(userId: String): AccountDeleted {
            requireCanonicalUuid(userId)
            accountsDeleted += userId
            val before = account(userId)
            val anonymised = before != null && !before.user.deleted
            val shop = anonymised && before!!.hasLiveShop
            if (anonymised) deletedHere += userId
            return AccountDeleted(anonymised = anonymised, linkedShopDeleted = shop)
        }

        var sawSessionsAudience: Audience? = null
            private set

        override suspend fun sessions(
            limit: Int,
            offset: Int,
            userId: String?,
            itemTypeId: String?,
            testersOnly: Boolean,
            audience: Audience?,
        ): Page<AdminSessionRow> {
            sawTestersOnly = testersOnly
            sawSessionsAudience = audience
            return Page(listOf(header()), hasMore = false)
        }

        var sawTestersOnly: Boolean? = null
            private set

        override suspend fun sessionHeader(sessionId: String) =
            if (sessionId == SESSION_ID) header() else null

        private fun header() = AdminSessionRow(
            id = SESSION_ID, itemTypeId = "wooden-table", userPhone = "+256700000000",
            userName = "A Buyer", createdAt = Instant.now(), updatedAt = Instant.now(),
            messageCount = 2, verdictLevelId = "fair", photoCount = 1, clientDeleted = false,
            byTester = byTester, hasTesterFeedback = critique != null,
            latitude = latitude, longitude = longitude, locationAccuracyM = accuracyM,
        )

        override suspend fun conversation(sessionId: String) = conversation
        override suspend fun blobExists(sha: String) = sha in knownBlobs

        override suspend fun audit(
            adminId: String?, adminEmail: String, action: String,
            target: String?, detail: String?, ip: String?,
        ) {
            audits += AuditRow(adminEmail, action, target, detail, ip, Instant.now())
        }

        override suspend fun auditTrail(limit: Int, offset: Int) = Page(audits.toList(), hasMore = false)
    }

    private companion object {
        const val PASSWORD = "a-long-enough-password"
        val PASSWORD_HASH: String = Passwords.hash(PASSWORD)
        const val ADMIN_ID = "11111111-2222-3333-4444-555555555555"
        /** A second admin, the one a reset is performed against. */
        const val OTHER_ADMIN_ID = "99999999-8888-7777-6666-555555555555"
        const val SESSION_ID = "2ff77920-3928-46e5-8a77-5e16c1e901c6"
        val PHOTO_SHA = "b".repeat(64)

        /** Row 102: the account behind each AI reply report, and two reports' assessments. */
        const val REPORTING_ACCOUNT = "0f0f0f0f-0000-4000-8000-000000000102"
        const val NEWER_REPORT_SESSION = "1a1a1a1a-0000-4000-8000-000000000102"
        const val OLDER_REPORT_SESSION = "2b2b2b2b-0000-4000-8000-000000000102"

        /** A customer account, for the evaluator toggle. */
        const val CUSTOMER_ID = "33333333-4444-5555-6666-777777777777"
        /** An account somebody closed. Anonymised, but still a row. */
        const val DELETED_ID = "44444444-5555-6666-7777-888888888888"
        /** A Fundi Bora account, so the app column has something to distinguish. */
        const val FUNDI_ID = "55555555-6666-7777-8888-999999999999"
        /** [FUNDI_ID]'s Kagua shop account (V43, row 53), for row 73's deletions. */
        const val SHOP_ID = "66666666-7777-8888-9999-aaaaaaaaaaaa"
        const val DEVICE_COOKIE_NAME = "kagua_admin_device"

        fun assistantTurn(text: String) =
            AdminMessageRow("ASSISTANT", text, Instant.now(), emptyList())

        /**
         * A verdict turn in the shape the assistant actually sends: prose first, then the
         * fenced block for the app. The prose duplicate is deliberate — the prompt writes
         * both so that a block which will not parse still leaves a readable answer.
         */
        val VERDICT_TURN = """
            This table has a serious problem with its back left joint.

            ```qv-verdict
            {
              "verdict": "serious_concerns",
              "language": "en",
              "headline": "Wobbles badly",
              "summary": "The back left joint has opened up.",
              "defects": [
                {
                  "title": "Open mortise and tenon",
                  "area": "structural",
                  "severity": "serious",
                  "what_i_see": "A gap of about 3mm at the back left joint.",
                  "what_it_means": "It will loosen further under daily use.",
                  "what_to_do": "Re-glue and cramp the joint."
                }
              ],
              "unverified": ["Underside of the seat"],
              "questions": ["Is it repairable?"]
            }
            ```
        """.trimIndent()

        val PLAN_TURN = """
            I can work with that.

            ```qv-plan
            {
              "summary": "Six photos and two quick tests.",
              "language": "en",
              "photos": [
                {"title": "Whole table, standing back", "note": "All four legs in frame"},
                {"title": "Back left joint, close", "note": "Fill the frame with the joint"}
              ],
              "tests": [
                {
                  "title": "Rock it corner to corner",
                  "instruction": "Push opposite corners in opposite directions.",
                  "options": [{"label": "It moves"}, {"label": "It stays put"}]
                }
              ]
            }
            ```
        """.trimIndent()
    }
}
