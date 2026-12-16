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

    /** The server as the repository sees it, counting each read of the answers. */
    private class CountingApi(val server: FakeApi = FakeApi()) : TrackerApi by server {
        var answerReads = 0

        override suspend fun answers(): QuestionAnswers? {
            answerReads++
            return server.answers()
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

    /** ExpenseLog's terms routes, agreeing to whatever is sent. */
    private class Terms(private val required: Boolean = true) : TermsApi {
        override suspend fun status() = TermsInfo(required, "2026-12-15", emptyList(), transferAgreed = !required)
        override suspend fun text(path: String): ByteArray? = null
        override suspend fun agree(version: String, language: String, sha256: String) = AgreeOutcome.Agreed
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
        val model = TermsViewModel(Terms(), bundled = { null }, owesAnswers = repository::oweAnswers)
        model.agree(ready())
        advanceUntilIdle()
        serverRecordsTheTerms()
        assertTrue(model.done.value)
        assertTrue("owed once the server holds the agreement", repository.answersOwed)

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
