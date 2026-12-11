package com.qualityverifier.auth

import com.qualityverifier.data.auth.LocalAccountGuard
import com.qualityverifier.data.auth.LocalAccountOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whose local data the phone holds, decided at each sign-in.
 *
 * Getting this wrong one way shows one maker another's pieces and pushes the first maker's
 * unsynced workers to the server under the second account. Getting it wrong the other way
 * deletes a returning maker's work that the server has never seen.
 */
class LocalAccountGuardTest {

    @Test
    fun `a first sign-in records the account and clears nothing`() {
        // Also an install from before the record existed. No evidence the data is anybody
        // else's, so a returning user's unsynced work is kept.
        val owner = FakeOwner(recorded = null)
        val guard = LocalAccountGuard(owner) { owner.clears++ }

        assertFalse(guard.beforeSigningIn(MAKER_A))

        assertEquals(0, owner.clears)
        assertEquals(MAKER_A, owner.userId())
    }

    @Test
    fun `the same account signing back in keeps everything`() {
        val owner = FakeOwner(recorded = MAKER_A)
        val guard = LocalAccountGuard(owner) { owner.clears++ }

        assertFalse(guard.beforeSigningIn(MAKER_A))

        assertEquals(0, owner.clears)
        assertEquals(MAKER_A, owner.userId())
    }

    @Test
    fun `a different account clears the previous one's data, then is recorded`() {
        val owner = FakeOwner(recorded = MAKER_A)
        var recordedWhenCleared: String? = "not cleared"
        val guard = LocalAccountGuard(owner) {
            owner.clears++
            recordedWhenCleared = owner.userId()
        }

        assertTrue(guard.beforeSigningIn(MAKER_B))

        assertEquals(1, owner.clears)
        // Recorded only after the clear: a process killed mid-clear clears again next time
        // rather than believing the data is already B's.
        assertEquals(MAKER_A, recordedWhenCleared)
        assertEquals(MAKER_B, owner.userId())
    }

    @Test
    fun `a clear that fails records nothing`() {
        // The sign-in fails with it. Recording B here would leave A's data in place under
        // B's name, and the next sign-in as B would keep it.
        val owner = FakeOwner(recorded = MAKER_A)
        val guard = LocalAccountGuard(owner) { error("disk full") }

        runCatching { guard.beforeSigningIn(MAKER_B) }

        assertEquals(MAKER_A, owner.userId())
    }

    @Test
    fun `an upgraded install still signed in learns its owner from the tokens`() {
        // Without this, the first account switch after the upgrade would find nothing
        // recorded and keep the old account's data.
        val owner = FakeOwner(recorded = null)
        val guard = LocalAccountGuard(owner) { owner.clears++ }

        guard.adoptIfUnrecorded { MAKER_A }
        assertTrue(guard.beforeSigningIn(MAKER_B))

        assertEquals(1, owner.clears)
    }

    @Test
    fun `an existing record is not overwritten from the tokens, and none is invented`() {
        val recorded = FakeOwner(recorded = MAKER_A)
        LocalAccountGuard(recorded) {}.adoptIfUnrecorded { error("must not be read") }
        assertEquals(MAKER_A, recorded.userId())

        val signedOut = FakeOwner(recorded = null)
        LocalAccountGuard(signedOut) {}.adoptIfUnrecorded { null }
        assertNull(signedOut.userId())
    }

    // ------------------------------------------------- a deleted account (v0.7.2, row 76)

    @Test
    fun `row 76 - a deleted account's data is cleared and the phone is nobody's`() {
        val owner = FakeOwner(recorded = MAKER_A)
        var owedWhenCleared = false
        val guard = LocalAccountGuard(owner) {
            owner.clears++
            owedWhenCleared = owner.clearOwed()
        }

        guard.clearForDeletedAccount()

        assertEquals(1, owner.clears)
        // Owed before the clear starts, so a process killed during it clears again at its
        // next start. Still owed after it, while the tokens go: a process killed there must
        // not open signed in to the deleted account.
        assertTrue(owedWhenCleared)
        assertTrue(owner.clearOwed())
        assertEquals(MAKER_A, owner.userId())

        guard.forgetDeletedAccount()

        assertFalse(owner.clearOwed())
        assertNull(owner.userId())
    }

    @Test
    fun `row 76 - a clear the app was killed during is finished at the next start`() {
        // The server confirmed, the clear began, and the process died part-way: the record
        // on disk still says a clear is owed and names the deleted account.
        val owner = FakeOwner(recorded = MAKER_A)
        runCatching { LocalAccountGuard(owner) { error("killed part-way") }.clearForDeletedAccount() }
        assertTrue(owner.clearOwed())
        assertEquals(MAKER_A, owner.userId())

        // The next start: a new guard over the same record.
        val restarted = LocalAccountGuard(owner) { owner.clears++ }
        assertTrue(restarted.clearOwed)
        assertTrue(restarted.finishOwedClear())

        assertEquals(1, owner.clears)
        assertFalse(owner.clearOwed())
        assertNull(owner.userId())
        // Nothing left to finish, so a second start clears nothing.
        assertFalse(restarted.finishOwedClear())
        assertEquals(1, owner.clears)
    }

    @Test
    fun `row 76 - a clear owed since the server confirmed is finished at the next start`() {
        // Killed between the server's answer and the clear: only the note was written.
        val owner = FakeOwner(recorded = MAKER_A)
        LocalAccountGuard(owner) { owner.clears++ }.oweClear()
        assertEquals(0, owner.clears)

        assertTrue(LocalAccountGuard(owner) { owner.clears++ }.finishOwedClear())

        assertEquals(1, owner.clears)
        assertNull(owner.userId())
    }

    @Test
    fun `row 76 - a sign-in finds an owed clear and does it first, whoever signs in`() {
        // The clear at the start failed, or the app was never restarted. The data must not
        // be there for the next account, and not for the same id either: it was deleted.
        listOf(MAKER_A, MAKER_B).forEach { next ->
            val owner = FakeOwner(recorded = MAKER_A)
            val guard = LocalAccountGuard(owner) { owner.clears++ }
            guard.oweClear()

            assertTrue(guard.beforeSigningIn(next))

            assertEquals(1, owner.clears)
            assertFalse(owner.clearOwed())
            assertEquals(next, owner.userId())
        }
    }

    @Test
    fun `row 76 - nobody recorded after a deleted account, so the next sign-in clears nothing`() {
        val owner = FakeOwner(recorded = MAKER_A)
        val guard = LocalAccountGuard(owner) { owner.clears++ }
        guard.clearForDeletedAccount()
        guard.forgetDeletedAccount()

        assertFalse(guard.beforeSigningIn(MAKER_B))

        assertEquals(1, owner.clears)
        assertEquals(MAKER_B, owner.userId())
    }

    @Test
    fun `row 76 - signing out and back in owes no clear and keeps everything`() {
        // Signing out never reaches the guard; the same account's next sign-in is all it sees.
        val owner = FakeOwner(recorded = MAKER_A)
        val guard = LocalAccountGuard(owner) { owner.clears++ }

        assertFalse(guard.clearOwed)
        assertFalse(guard.finishOwedClear())
        assertFalse(guard.beforeSigningIn(MAKER_A))

        assertEquals(0, owner.clears)
        assertEquals(MAKER_A, owner.userId())
    }

    // ---------------------------------------------------------------- harness

    private class FakeOwner(private var recorded: String?) : LocalAccountOwner {
        var clears = 0
        private var owed = false
        override fun userId() = recorded
        override fun record(userId: String) {
            recorded = userId
        }
        override fun clearOwed() = owed
        override fun oweClear() {
            owed = true
        }
        override fun forget() {
            recorded = null
            owed = false
        }
    }

    private companion object {
        const val MAKER_A = "11111111-2222-3333-4444-555555555555"
        const val MAKER_B = "99999999-8888-7777-6666-555555555555"
    }
}
