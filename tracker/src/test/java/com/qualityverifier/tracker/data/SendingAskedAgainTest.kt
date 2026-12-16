package com.qualityverifier.tracker.data

import com.qualityverifier.data.auth.RefreshOutcome
import com.qualityverifier.data.auth.TokenProvider
import com.qualityverifier.data.auth.TokenStore
import com.qualityverifier.text.TrackerConsentText
import com.qualityverifier.tracker.listen.BuiltNotification
import com.qualityverifier.tracker.listen.NotificationReader
import com.qualityverifier.tracker.listen.ReaderOutcome
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * ExpenseLog asks the sending question again of anyone who agreed to send under the older
 * wording, which said "academic research only" (v0.7.2, release scope row 86). Until they agree
 * again, the phone sends nothing. The server's side is TrackerRouteTest's; here, what the phone
 * decides from the server's answer, and, by the lines that do it, where the question is shown.
 */
class SendingAskedAgainTest {

    private var clock = 1_762_900_000_000L
    private val dao = FakeDao()
    private val api = FakeApi()
    private val prefs = TrackerPreference(MapPreferences())
    private val repository = TrackerRepository(dao, prefs, api, now = { clock })

    private val payment = "SFA1B2C3D5 Confirmed. Ksh200.00 sent to JANE MERCHANT on 9/9/26 at 5:00 PM. New M-PESA balance is Ksh34.56. Transaction cost, Ksh0.00."

    private suspend fun takePayment() {
        val notification = BuiltNotification(title = "MPESA", text = payment, time = clock + 10)
        (NotificationReader.read(notification, BuiltNotification.SMS_APP) as ReaderOutcome.Messages)
            .messages.forEach { repository.take(it) }
    }

    /** A PesaLog 0.2.0 phone updated to 0.3.0: reading and sending on, agreed under the old wording. */
    private suspend fun updatedFromPesaLog020() {
        repository.agreeToReading(clock)
        repository.agreeToSending()
        clock += 1_000
        api.sendAskedAgain = true
    }

    @Test
    fun `row 86 - the phone asks the sending question again, and sends nothing while it waits`() = runTest {
        updatedFromPesaLog020()
        assertTrue(prefs.sending)

        assertTrue(repository.asksSendingAgain())

        // Sending is off at once, with nothing for the server to hear: the old agreement stays on record.
        assertFalse(prefs.sending)
        assertTrue(prefs.pendingWithdrawals.isEmpty())
        // A payment that arrives meanwhile is kept on the phone and not sent.
        takePayment()
        repository.push()
        assertTrue(api.uploaded.isEmpty())
        assertEquals(1, dao.rows.value.size)
        assertTrue(dao.rows.value.values.all { it.uploadedAt == null })
    }

    @Test
    fun `row 86 - a yes records the current wording and sends what was kept meanwhile`() = runTest {
        updatedFromPesaLog020()
        repository.asksSendingAgain()
        takePayment()

        // The yes on the sending question: the client sends TrackerConsentText.VERSION with it.
        // Nothing is recorded on the phone for a yes (TrackerNav records only a "Not now").
        assertEquals(ConsentOutcome.Agreed, repository.agreeToSending())
        api.sendAskedAgain = false

        assertTrue(prefs.sending)
        assertNull(prefs.sendingAskedAgainFor)
        repository.push()
        assertEquals(1, api.uploaded.size)
        assertFalse(repository.asksSendingAgain())

        // Another phone still on PesaLog 0.2.0 later records an agreement to the older wording:
        // this phone asks again rather than send under it.
        api.sendAskedAgain = true
        assertTrue(repository.asksSendingAgain())
        assertFalse(prefs.sending)
    }

    @Test
    fun `row 86 - after Not now, it is not asked again for this wording, and sending stays off`() = runTest {
        updatedFromPesaLog020()
        assertTrue(repository.asksSendingAgain())
        // "Not now": nothing is recorded on the server, as for a no today.
        repository.sendingAskedAgainAnswered()

        assertFalse("asked again at the next opening", repository.asksSendingAgain())
        assertFalse(prefs.sending)
        takePayment()
        repository.push()
        assertTrue(api.uploaded.isEmpty())

        // A different account signing in on this phone is asked for its own agreement.
        prefs.forget()
        assertNull(prefs.sendingAskedAgainFor)
    }

    @Test
    fun `row 86 - offline, the app is not held up and nothing changes until an opening reaches the server`() = runTest {
        updatedFromPesaLog020()
        api.online = false

        assertFalse(repository.asksSendingAgain())
        assertTrue("sending turned off without an answer from the server", prefs.sending)

        api.online = true
        assertTrue(repository.asksSendingAgain())
    }

    @Test
    fun `row 86 - who is asked`() {
        val old = QuestionAnswers(readAgreed = true, sendAgreed = false, sendAskedAgain = true)
        val reading = TrackerSwitches(readingSince = 1L, sending = true)
        fun asks(
            answers: QuestionAnswers = old,
            switches: TrackerSwitches = reading,
            pending: Set<String> = emptySet(),
            askedFor: String? = null,
        ) = SendingAskedAgain.asks(answers, switches, pending, askedFor)

        assertTrue(asks())
        // Sending already off on this phone (0.2.0 had it refused): still asked.
        assertTrue(asks(switches = reading.copy(sending = false)))
        // The server holds no older agreement: never agreed, withdrawn, or agreed to the current wording.
        assertFalse(asks(answers = old.copy(sendAskedAgain = false)))
        // Not reading on this phone: sending is never asked without reading.
        assertFalse(asks(switches = TrackerSwitches(readingSince = null, sending = false)))
        // A withdrawal the server has still to hear: the person stopped, and that stands.
        assertFalse(asks(pending = setOf(TrackerPreference.SEND)))
        assertFalse(asks(pending = setOf(TrackerPreference.READ)))
        // Answered for this wording already; asked again for a later one.
        assertFalse(asks(askedFor = TrackerConsentText.VERSION))
        assertTrue(asks(askedFor = "2026-11-24"))
    }

    // ------------------------------------------------------------------ the server's answer

    private object SignedIn : TokenStore {
        override fun accessToken() = "access"
        override fun refreshToken() = "refresh"
        override fun accessTokenExpiresAt() = Long.MAX_VALUE
        override fun userId() = "fundi"
        override fun isTester() = false
        override fun setTester(value: Boolean) = Unit
        override fun save(accessToken: String, expiresInSeconds: Long, refreshToken: String, userId: String) = Unit
        override fun clear() = Unit
    }

    @Test
    fun `row 86 - the phone reads send_asked_again from the status, and a server without it asks nothing`() = runTest {
        val server = MockWebServer().also { it.start() }
        try {
            val client = TrackerClient(
                client = OkHttpClient(),
                tokens = TokenProvider(store = SignedIn, refresher = { RefreshOutcome.Rejected }),
                baseUrl = server.url("/").toString(),
                json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false },
            )
            server.enqueue(
                MockResponse().setBody(
                    """{"terms_required":false,"terms":null,"transfer_agreed":true,""" +
                        """"read_agreed":true,"send_agreed":false,"send_asked_again":true}""",
                ),
            )
            assertEquals(QuestionAnswers(readAgreed = true, sendAgreed = false, sendAskedAgain = true), client.answers())

            // The server before this release sends no such field.
            server.enqueue(
                MockResponse().setBody(
                    """{"terms_required":false,"terms":null,"transfer_agreed":true,"read_agreed":true,"send_agreed":true}""",
                ),
            )
            assertEquals(QuestionAnswers(readAgreed = true, sendAgreed = true, sendAskedAgain = false), client.answers())
        } finally {
            server.shutdown()
        }
    }

    // ------------------------------------------------------------------ where it is asked, by its lines

    private val nav = File("src/main/java/com/qualityverifier/tracker/ui/TrackerNav.kt").readText()

    @Test
    fun `row 86 - asked after the terms screen and before Home, and at an opening straight to Home`() {
        // After the terms screen: after the first question, before notification access and Home.
        // From row 96 the order is AfterTerms.next's, which afterTerms asks with the server's
        // answers and whether the sending question is to be asked again.
        val afterTerms = nav.substringAfter("fun afterTerms()").substringBefore("NavHost(")
        assertTrue(afterTerms.contains("AfterTerms.next("))
        assertTrue(afterTerms.contains("asksSendingAgain = container.repository.asksSendingAgain(answers)"))
        assertTrue(afterTerms.contains("AfterTerms.SEND_QUESTION_AGAIN -> Routes.consent(Question.SEND, again = true)"))
        assertTrue(afterTerms.contains("AfterTerms.READ_QUESTION -> Routes.consent(Question.READ)"))
        assertTrue(afterTerms.contains("AfterTerms.ACCESS -> Routes.access()"))
        assertTrue(afterTerms.contains("AfterTerms.HOME -> Routes.HOME"))
        val order = File("src/main/java/com/qualityverifier/tracker/ui/AfterTerms.kt").readText()
            .substringAfter("fun next(")
        val read = order.indexOf("-> READ_QUESTION")
        val again = order.indexOf("asksSendingAgain -> SEND_QUESTION_AGAIN")
        val access = order.indexOf("-> ACCESS")
        val home = order.indexOf("else -> HOME")
        assertTrue(read >= 0 && again >= 0 && access >= 0 && home >= 0)
        assertTrue(read < again && again < access && access < home)

        // Opening straight to Home: the terms first, then the question, as the terms screen replaces Home.
        // From row 98 the order is AtOpening.next's, which the opening asks with the terms' answer.
        val opening = nav.substringAfter("LaunchedEffect(Unit) {").substringBefore("fun afterTerms()")
        assertTrue(opening.contains("termsRequired = container.terms.status()?.required == true"))
        assertTrue(
            Regex("""AtOpening\.SEND_QUESTION_AGAIN ->\s*navController\.navigate\(Routes\.consent\(Question\.SEND, again = true\)\)""")
                .containsMatchIn(opening),
        )
        val atOpening = File("src/main/java/com/qualityverifier/tracker/ui/AtOpening.kt").readText()
            .substringAfter("fun next(")
        val terms = atOpening.indexOf("if (termsRequired) return TERMS")
        val asked = atOpening.indexOf("readOrNull { repository.asksSendingAgain() } ?: false")
        val question = atOpening.indexOf("asksAgain -> SEND_QUESTION_AGAIN")
        assertTrue(terms >= 0 && asked > terms && question > asked)

        // Once per opening: a turn of the phone restores the screen rather than opening a fresh one.
        assertTrue(opening.contains("if (start != Routes.HOME || openingChecked) return@LaunchedEffect"))
        assertTrue(nav.contains("var openingChecked by rememberSaveable { mutableStateOf(false) }"))

        // "Not now" (sending still off when the screen is done) is remembered; a yes is not.
        assertTrue(
            Regex("""if \(again && !container\.repository\.switches\.value\.sending\) \{\s*container\.repository\.sendingAskedAgainAnswered\(\)""")
                .containsMatchIn(nav),
        )
    }
}
