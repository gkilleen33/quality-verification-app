package com.qualityverifier.tracker.ui

import com.qualityverifier.data.terms.AgreeOutcome
import com.qualityverifier.data.terms.TermsApi
import com.qualityverifier.data.terms.TermsInfo
import com.qualityverifier.data.terms.WithdrawOutcome
import com.qualityverifier.text.TermsDocument
import com.qualityverifier.tracker.data.FakeApi
import com.qualityverifier.tracker.data.FakeDao
import com.qualityverifier.tracker.data.MapPreferences
import com.qualityverifier.tracker.data.QuestionAnswers
import com.qualityverifier.tracker.data.TrackerApi
import com.qualityverifier.tracker.data.TrackerPreference
import com.qualityverifier.tracker.data.TrackerRepository
import com.qualityverifier.tracker.ui.terms.TermsLoad
import com.qualityverifier.tracker.ui.terms.TermsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Accepting ExpenseLog's terms records reading and sending on the server (row 96), and the step
 * after the terms takes them. When it cannot, for example with no signal, the phone records that
 * the answers are owed, and each opening that starts on Home takes them (row 98).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AnswersOwedTest {

    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    /**
     * The server as the repository sees it, counting each read of the answers. [duringRead] runs
     * after the server answered and before the answer reaches the phone, as a slow read allows.
     */
    private class CountingApi(val server: FakeApi = FakeApi()) : TrackerApi by server {
        var answerReads = 0
        var duringRead: suspend () -> Unit = {}

        override suspend fun answers(): QuestionAnswers? {
            answerReads++
            val answers = server.answers()
            duringRead()
            return answers
        }
    }

    private val api = CountingApi()
    private val prefs = TrackerPreference(MapPreferences())
    private val repository = TrackerRepository(FakeDao(), prefs, api, now = { 1_765_800_000_000 })

    /** What accepting the terms of 2026-12-15 records on the server: reading and sending. */
    private fun serverRecordsTheTerms() {
        api.server.agreed += listOf(TrackerPreference.READ, TrackerPreference.SEND)
    }

    private suspend fun opening(accessEnabled: Boolean = true, termsRequired: Boolean = false) =
        AtOpening.next(termsRequired, repository) { accessEnabled }

    /** ExpenseLog's terms routes, agreeing to whatever is sent. [atAgreement] runs as it arrives. */
    private class Terms(
        private val required: Boolean = true,
        private val atAgreement: () -> Unit = {},
    ) : TermsApi {
        override suspend fun status() = TermsInfo(required, "2026-12-15", emptyList(), transferAgreed = !required)
        override suspend fun text(path: String): ByteArray? = null
        override suspend fun agree(version: String, language: String, sha256: String): AgreeOutcome {
            atAgreement()
            return AgreeOutcome.Agreed
        }
        override suspend fun withdraw(): WithdrawOutcome = WithdrawOutcome.Withdrawn
    }

    private fun ready() = TermsLoad.Ready(
        document = TermsDocument.parse("# ExpenseLog: Terms of Use and Privacy Notice\n\nVersion: 2026-12-15\n"),
        version = "2026-12-15",
        language = "en",
        sha256 = "a".repeat(64),
        languages = listOf("en"),
        key = "ready",
    )

    @Test
    fun `row 98 - a failed read after the terms leaves the answers owed`() = runTest(dispatcher) {
        var owedWhenSent = false
        val terms = Terms(atAgreement = { owedWhenSent = repository.answersOwed })
        val model = TermsViewModel(terms, bundled = { null }, owesAnswers = repository::oweAnswers)
        model.agree(ready())
        advanceUntilIdle()
        serverRecordsTheTerms()
        assertTrue(model.done.value)
        assertTrue("owed once the server holds the agreement", repository.answersOwed)
        // Owed before the agreement left the phone, so closing the screen while its answer is on
        // the way cannot lose it.
        assertTrue(owedWhenSent)

        // The step after the terms: every read fails, as with no signal.
        api.server.online = false
        assertNull(repository.adoptServerAnswers())

        assertTrue(repository.answersOwed)
        assertFalse(prefs.switches.value.reading)
        assertFalse(prefs.sending)

        // Terms already agreed, on this phone or another, owe the answers too: the step after the
        // terms reads them in the same way.
        val signedInAgain = TrackerRepository(FakeDao(), TrackerPreference(MapPreferences()), FakeApi())
        val notRequired = TermsViewModel(Terms(required = false), bundled = { null }, owesAnswers = signedInAgain::oweAnswers)
        notRequired.reload()
        advanceUntilIdle()
        assertTrue(notRequired.done.value)
        assertTrue(signedInAgain.answersOwed)
    }

    @Test
    fun `row 98 - the next opening takes owed answers, turns reading and sending on, and clears the flag`() = runTest(dispatcher) {
        serverRecordsTheTerms()
        repository.oweAnswers()

        // Terms changed since: the terms screen first, and the answers stay owed until after it.
        assertEquals(AtOpening.TERMS, opening(termsRequired = true))
        assertTrue(repository.answersOwed)
        assertEquals(0, api.answerReads)

        assertEquals(AtOpening.HOME, opening())

        assertTrue(prefs.switches.value.reading)
        assertTrue(prefs.sending)
        assertFalse(repository.answersOwed)
        assertEquals("read once, and the same answers decide the sending question", 1, api.answerReads)
    }

    @Test
    fun `row 98 - an opening that takes owed answers goes to notification access when access is off`() = runTest(dispatcher) {
        serverRecordsTheTerms()
        repository.oweAnswers()

        assertEquals(AtOpening.ACCESS, opening(accessEnabled = false))
        assertTrue(prefs.switches.value.reading)
        assertFalse(repository.answersOwed)

        // Owed answers already taken: a later opening does not send the person to access again.
        assertEquals(AtOpening.HOME, opening(accessEnabled = false))
    }

    @Test
    fun `row 98 - an opening that cannot reach the server keeps the answers owed and changes nothing`() = runTest(dispatcher) {
        serverRecordsTheTerms()
        repository.oweAnswers()
        api.server.online = false

        assertEquals(AtOpening.HOME, opening(accessEnabled = false))

        assertTrue(repository.answersOwed)
        assertFalse(prefs.switches.value.reading)
        assertFalse(prefs.sending)
        assertEquals("tried once, not again for the sending question", 1, api.answerReads)

        // The next opening that reaches the server takes them.
        api.server.online = true
        assertEquals(AtOpening.HOME, opening())
        assertTrue(prefs.sending)
        assertFalse(repository.answersOwed)
    }

    @Test
    fun `row 98 - no read at an opening when nothing is owed`() = runTest(dispatcher) {
        // The server holds both agreements and this phone has both off, with nothing owed: an
        // opening takes nothing from the server's answers.
        serverRecordsTheTerms()
        assertFalse(repository.answersOwed)

        assertEquals(AtOpening.HOME, opening(accessEnabled = false))

        assertFalse("taken although nothing was owed", prefs.switches.value.reading)
        assertFalse(prefs.sending)
        // Only the sending question's read, as before row 98.
        assertEquals(1, api.answerReads)
    }

    @Test
    fun `row 98 - turning a switch on or off clears owed answers`() = runTest(dispatcher) {
        repository.oweAnswers()
        repository.agreeToReading(1_765_800_000_000)
        assertFalse("turning reading on", repository.answersOwed)

        repository.oweAnswers()
        repository.agreeToSending()
        assertFalse("turning sending on", repository.answersOwed)

        repository.oweAnswers()
        repository.stopSending()
        assertFalse("turning sending off", repository.answersOwed)

        repository.oweAnswers()
        repository.stopReading()
        assertFalse("turning reading off", repository.answersOwed)

        // Deleting the records from the server withdraws sending, the person's own choice too.
        repository.oweAnswers()
        repository.deleteFromServer()
        assertFalse("deleting the records from the server", repository.answersOwed)

        // A yes that does not reach the server turns nothing on, and the answers stay owed.
        repository.oweAnswers()
        api.server.online = false
        repository.agreeToReading(1_765_800_000_000)
        assertFalse(prefs.switches.value.reading)
        assertTrue(repository.answersOwed)
    }

    @Test
    fun `row 98 - a waiting withdrawal keeps its switch off when owed answers are taken`() = runTest(dispatcher) {
        repository.agreeToReading(1_765_800_000_000)
        repository.agreeToSending()
        // Sending turned off with the server out of reach; the withdrawal waits. Then the terms
        // are agreed while it still waits, so the answers are owed as well.
        api.server.online = false
        repository.stopSending()
        api.server.online = true
        repository.oweAnswers()

        assertEquals(AtOpening.HOME, opening())

        assertFalse("sending came back on over a waiting withdrawal", prefs.sending)
        assertTrue(TrackerPreference.SEND in prefs.pendingWithdrawals)
        assertTrue(prefs.switches.value.reading)
        assertFalse(repository.answersOwed)

        // Reading turned off the same way, which stops sending too: neither comes back.
        api.server.online = false
        repository.stopReading()
        api.server.online = true
        repository.oweAnswers()

        assertEquals(AtOpening.HOME, opening(accessEnabled = false))

        assertFalse("reading came back on over a waiting withdrawal", prefs.switches.value.reading)
        assertFalse(prefs.sending)
        assertTrue(TrackerPreference.READ in prefs.pendingWithdrawals)
    }

    @Test
    fun `row 98 - a switch turned while owed answers are on their way keeps the person's choice`() = runTest(dispatcher) {
        // Reading on here; the server holds reading and sending from the terms, owed.
        repository.agreeToReading(1_765_800_000_000)
        serverRecordsTheTerms()
        repository.oweAnswers()
        // A slow read: Home is showing, and the person turns reading off in Settings before the
        // answers arrive. The withdrawal reaches the server; the answers on their way predate it.
        api.duringRead = { repository.stopReading() }

        assertEquals(AtOpening.HOME, opening(accessEnabled = false))

        assertFalse("reading came back on over the person's choice", prefs.switches.value.reading)
        assertFalse(prefs.sending)
        assertTrue("the withdrawal was sent", prefs.pendingWithdrawals.isEmpty())
        assertFalse(repository.answersOwed)

        // A sign-out during the read is the same: nothing is taken for an account that left.
        repository.oweAnswers()
        api.duringRead = { repository.signedOut() }
        assertEquals(AtOpening.HOME, opening(accessEnabled = false))
        assertFalse(prefs.switches.value.reading)

        // And a different account that signs in and accepts the terms while the read hangs owes
        // answers afresh: the first account's answers are not applied to it.
        repository.oweAnswers()
        api.duringRead = {
            repository.signedOut()
            prefs.forget()
            repository.oweAnswers()
        }
        assertEquals(AtOpening.HOME, opening(accessEnabled = false))
        assertFalse("one account's answers applied to the next", prefs.switches.value.reading)
        assertTrue("the new account's answers are still owed", repository.answersOwed)
    }

    @Test
    fun `row 98 - owed answers that ask the sending question again open it, on one read`() = runTest(dispatcher) {
        // Reading on here; the server holds sending under the older wording only (row 86).
        repository.agreeToReading(1_765_800_000_000)
        api.server.agreed += TrackerPreference.SEND
        api.server.sendAskedAgain = true
        repository.oweAnswers()

        // The question first, as after the terms; it goes on to access itself once answered.
        assertEquals(AtOpening.SEND_QUESTION_AGAIN, opening(accessEnabled = false))
        assertFalse(prefs.sending)
        assertFalse(repository.answersOwed)
        assertEquals(1, api.answerReads)
    }

    @Test
    fun `row 98 - sign-out clears owed answers`() {
        repository.oweAnswers()
        repository.signedOut()
        assertFalse(repository.answersOwed)

        // ExpenseLog's sign-out calls it, after sending waiting withdrawals and before the tokens go.
        val signOut = File("src/main/java/com/qualityverifier/tracker/TrackerContainer.kt").readText()
            .substringAfter("suspend fun signOut()").substringBefore("init {")
        val withdrawals = signOut.indexOf("repository.sendWithdrawals()")
        val owed = signOut.indexOf("repository.signedOut()")
        val tokens = signOut.indexOf("tokenProvider.signOut()")
        assertTrue(withdrawals >= 0 && owed > withdrawals && tokens > owed)

        // A different account signing in on this phone starts with nothing owed.
        repository.oweAnswers()
        prefs.forget()
        assertFalse(repository.answersOwed)
    }
}
