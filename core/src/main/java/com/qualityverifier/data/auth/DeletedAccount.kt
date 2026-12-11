package com.qualityverifier.data.auth

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * What the phone does once the server has deleted its account (v0.7.2, release scope row 76).
 *
 * "Delete my account" used to end as signing out does: the tokens went, and the assessments,
 * messages and photos stayed until a different account signed in. Now they go when the server
 * confirms, by the same clear a different account signing in runs ([LocalAccountGuard]), so
 * whatever that clear covers, this covers. Signing out is unchanged and keeps everything.
 *
 * Three things it has to get right:
 *  - The clear blocks (Room refuses `clearAllTables` on the main thread) and the screens call
 *    this from the main thread, so it runs in [scope], which the container gives an IO
 *    dispatcher. In [scope] rather than the caller's, so a screen that goes away part-way
 *    does not cancel it.
 *  - No sync may write during the clear or after it. [whileSyncStopped] is
 *    `AssessmentSync.stoppedWhile`, and the tokens go inside it, after the clear: a sync
 *    that starts afterwards has nothing to ask the server with.
 *  - A process killed part-way still clears. The clear is owed from the moment the server
 *    confirms ([deleteOnServer]), and [finishOwed] runs at the next start.
 *
 * It cannot reach a PDF or a photo the person has already shared or saved outside the app.
 */
class DeletedAccountClear(
    private val guard: LocalAccountGuard,
    /** `DELETE /v1/account`: true once the server has deleted the account. */
    private val deleteAccount: suspend () -> Boolean,
    private val whileSyncStopped: suspend (suspend () -> Unit) -> Unit,
    /** Signs out locally. After the clear, never before it. */
    private val removeTokens: () -> Unit,
    private val scope: CoroutineScope,
) {

    /**
     * Asks the server to delete the account. True when it has, and from then the clear is
     * owed. False when it has not (no connection, an error): nothing is noted and nothing on
     * the phone is deleted, so the person sees the error and keeps their assessments.
     */
    suspend fun deleteOnServer(): Boolean {
        if (!deleteAccount()) return false
        // In [scope], for its dispatcher and so that it is written even if the screen that
        // asked has gone.
        scope.launch { guard.oweClear() }.join()
        return true
    }

    /**
     * Clears the phone, forgets whose it was, then removes the tokens. Returns when all
     * three are done.
     *
     * A clear that throws (a full disk, a database that will not open) stays owed, for the
     * next start and the next sign-in to finish. The tokens go all the same: the account no
     * longer exists, and a phone left signed in to it could only show errors.
     */
    suspend fun clearPhone() {
        scope.launch {
            whileSyncStopped {
                try {
                    guard.clearNow()
                } catch (e: Exception) {
                    Log.w(TAG, "Could not clear the phone after its account was deleted; still owed", e)
                }
                removeTokens()
            }
        }.join()
    }

    /**
     * Finishes a clear the last run owed and did not finish, at the start of the app.
     * Returns whether one was owed.
     *
     * The tokens go first here, and at once, so the app opens signed out and no screen
     * reads what is about to be cleared. The clear itself runs in [scope]; a sign-in that
     * arrives before it ends waits for it (see [LocalAccountGuard.beforeSigningIn]).
     */
    fun finishOwed(): Boolean {
        if (!guard.clearOwed) return false
        removeTokens()
        scope.launch {
            try {
                guard.finishOwedClear()
            } catch (e: Exception) {
                Log.w(TAG, "Could not finish clearing the phone after its account was deleted; still owed", e)
            }
        }
        return true
    }

    private companion object {
        const val TAG = "DeletedAccountClear"
    }
}
