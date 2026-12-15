package com.qualityverifier.tracker.ui.terms

import com.qualityverifier.data.terms.AgreeOutcome
import com.qualityverifier.data.terms.TermsApi
import com.qualityverifier.data.terms.TermsInfo
import com.qualityverifier.data.terms.WithdrawOutcome
import com.qualityverifier.text.TermsDocument
import com.qualityverifier.tracker.data.FakeApi
import com.qualityverifier.tracker.data.FakeDao
import com.qualityverifier.tracker.data.MapPreferences
import com.qualityverifier.tracker.data.TrackerPreference
import com.qualityverifier.tracker.data.TrackerRepository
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * From the terms of 2026-12-15, accepting ExpenseLog's terms records reading and sending unless
 * the server's newest row for each is a withdrawal (row 96). So a switch turned off on this
 * phone while the server was out of reach must reach the server before the terms do.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WithdrawalBeforeTermsTest {

    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val api = FakeApi()
    private val prefs = TrackerPreference(MapPreferences())
    private val repository = TrackerRepository(FakeDao(), prefs, api, now = { 1_765_800_000_000 })

    /** The terms routes; records which withdrawals the server held when the agreement arrived. */
    private class Terms(
        private val outcome: AgreeOutcome = AgreeOutcome.Agreed,
        private val withdrawnSoFar: () -> List<String> = { emptyList() },
    ) : TermsApi {
        var withdrawnAtAgreement: List<String>? = null

        override suspend fun status(): TermsInfo? = null
        override suspend fun text(path: String): ByteArray? = null
        override suspend fun agree(version: String, language: String, sha256: String): AgreeOutcome {
            withdrawnAtAgreement = withdrawnSoFar()
            return outcome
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
    fun `row 96 - a withdrawal made offline is sent before the terms agreement`() = runTest(dispatcher) {
        repository.agreeToReading(1_765_800_000_000)
        repository.agreeToSending()
        // Sending turned off in Settings with the server out of reach: the withdrawal waits.
        api.online = false
        repository.stopSending()
        assertTrue(TrackerPreference.SEND in prefs.pendingWithdrawals)
        api.online = true

        val terms = Terms(withdrawnSoFar = { api.withdrawn.toList() })
        val model = TermsViewModel(terms, bundled = { null }, beforeAgreeing = { repository.sendWithdrawals() })
        model.agree(ready())
        advanceUntilIdle()

        // The server had the withdrawal before the agreement, so it records no sending.
        assertEquals(listOf("tracker_send"), terms.withdrawnAtAgreement)
        assertTrue(prefs.pendingWithdrawals.isEmpty())
        assertTrue(model.done.value)
    }

    @Test
    fun `row 96 - the terms screen stays busy after the agreement until ExpenseLog moves on`() = runTest(dispatcher) {
        // Agreed: the next screen reads the server's answers first, perhaps three times, and
        // Continue must not send the agreement again meanwhile.
        val agreed = TermsViewModel(Terms(), bundled = { null })
        agreed.agree(ready())
        advanceUntilIdle()
        assertTrue(agreed.done.value)
        assertTrue(agreed.busy.value)

        // Not sent: the screen is ready to try again, as before.
        val offline = TermsViewModel(Terms(outcome = AgreeOutcome.Offline), bundled = { null })
        offline.agree(ready())
        advanceUntilIdle()
        assertFalse(offline.done.value)
        assertFalse(offline.busy.value)
    }
}
