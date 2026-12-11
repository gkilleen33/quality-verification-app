package com.qualityverifier.data.auth

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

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
 *    confirms ([deleteOnServer]) until the tokens have gone too, and [finishOwed] runs at
 *    the next start.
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
     * Clears the phone, removes the tokens, then forgets whose the phone was. Returns when
     * all of it is done.
     *
     * In that order, with the clear owed until the last step: a process killed anywhere
     * before it finds the clear owed at its next start, which also signs it out.
     *
     * A clear that throws (a full disk, a database that will not open) stays owed, for the
     * next start and the next sign-in to finish. The tokens go all the same: the account no
     * longer exists, and a phone left signed in to it could only show errors.
     *
     * @param alsoClear what the app keeps outside the container: Fundi Bora's report PDFs,
     *   which `:core` cannot see. Run after the container's own clear and before the tokens
     *   go, with the sync stopped and the requests in flight cancelled, so a download that
     *   was under way cannot write a file behind it. Blocking; called on [scope]'s threads.
     */
    suspend fun clearPhone(alsoClear: () -> Unit = {}) {
        scope.launch {
            whileSyncStopped {
                val cleared = try {
                    guard.clearForDeletedAccount()
                    true
                } catch (e: Exception) {
                    Log.w(TAG, "Could not clear the phone after its account was deleted; still owed", e)
                    false
                }
                try {
                    alsoClear()
                } catch (e: Exception) {
                    Log.w(TAG, "Could not clear the app's own files after its account was deleted", e)
                }
                removeTokens()
                if (cleared) guard.forgetDeletedAccount()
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
     *
     * Android may also have kept the deleted account's screens to restore. [takeLeftAtStart]
     * tells the app's navigation, once, to open on its first screen instead.
     */
    fun finishOwed(): Boolean {
        if (!guard.clearOwed) return false
        leftAtStart.set(true)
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

    private val leftAtStart = AtomicBoolean(false)

    /**
     * True once, in a process that began by finishing a deleted account's clear
     * ([finishOwed]). The app is signed out, but Android restores the screens it saved, and
     * those were the deleted account's: Home, with nothing on it and nobody signed in. The
     * navigation reads this when it is first drawn and leaves for its first screen. Once
     * only, so a later rotation on the sign-up screen does not send anybody back.
     */
    fun takeLeftAtStart(): Boolean = leftAtStart.getAndSet(false)

    private companion object {
        const val TAG = "DeletedAccountClear"
    }
}
