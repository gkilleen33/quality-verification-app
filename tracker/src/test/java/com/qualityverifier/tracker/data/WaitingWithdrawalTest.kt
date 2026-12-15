package com.qualityverifier.tracker.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * After ExpenseLog's terms the phone takes the server's answers (row 96). A switch turned off
 * here, whose withdrawal has not reached the server yet, is the newer answer and stays off.
 */
class WaitingWithdrawalTest {

    private val api = FakeApi()
    private val prefs = TrackerPreference(MapPreferences())
    private val repository = TrackerRepository(FakeDao(), prefs, api, now = { 1_765_800_000_000 })

    @Test
    fun `row 96 - the phone does not turn on a switch whose withdrawal is waiting`() = runTest {
        repository.agreeToReading(1_765_800_000_000)
        repository.agreeToSending()

        // Sending turned off with the server out of reach; the server still holds the agreement.
        api.online = false
        repository.stopSending()
        api.online = true
        repository.adoptServerAnswers()

        assertFalse("sending came back on over a waiting withdrawal", prefs.sending)
        assertTrue(TrackerPreference.SEND in prefs.pendingWithdrawals)
        assertTrue("reading, never turned off, stays on", prefs.switches.value.reading)

        // Reading turned off the same way, which stops sending too: neither comes back.
        api.online = false
        repository.stopReading()
        api.online = true
        repository.adoptServerAnswers()

        assertFalse("reading came back on over a waiting withdrawal", prefs.switches.value.reading)
        assertFalse(prefs.sending)
        assertTrue(TrackerPreference.READ in prefs.pendingWithdrawals)
    }

    @Test
    fun `row 96 - with nothing waiting the phone turns on what the server holds`() = runTest {
        // What the terms of 2026-12-15 record: reading and sending, taken as they are.
        api.agreed += listOf(TrackerPreference.READ, TrackerPreference.SEND)

        repository.adoptServerAnswers()

        assertTrue(prefs.switches.value.reading)
        assertTrue(prefs.sending)
    }
}
