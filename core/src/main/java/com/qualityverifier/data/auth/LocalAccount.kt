package com.qualityverifier.data.auth

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences

/**
 * Which account the phone's local data belongs to.
 *
 * Kept apart from [TokenStore] because it has to outlive sign-out: the question it answers
 * is asked at the next sign-in, after the tokens are gone.
 */
interface LocalAccountOwner {
    fun userId(): String?
    fun record(userId: String)

    /**
     * Whether the local data is owed a clear that has not finished (v0.7.2, row 76): the
     * server has deleted the account, and the phone's copy has not all gone yet. Kept here
     * for the reason the owner is: it has to outlive the tokens, and the process.
     */
    fun clearOwed(): Boolean

    fun oweClear()

    /** Nobody's, once the clear is done. Takes the owed clear with it, in one write. */
    fun forget()
}

/**
 * Plain [android.content.SharedPreferences], not the encrypted file the tokens live in.
 *
 * A user id is a random UUID and discloses nothing. The encrypted file also wipes itself
 * when the Keystore is lost, and a wiped record here would read as "nobody recorded",
 * which keeps the previous account's data for the next one: the one failure this exists
 * to prevent.
 */
class PrefsLocalAccountOwner(private val prefs: SharedPreferences) : LocalAccountOwner {

    // The app's constructor. The one taking the prefs directly lets plain JVM tests run.
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    override fun userId(): String? = prefs.getString(KEY_USER, null)?.takeIf { it.isNotBlank() }

    // commit(), not apply(): the tokens are saved straight after this, and a process killed
    // in between must not leave the new account signed in with the old owner recorded.
    @SuppressLint("ApplySharedPref")
    override fun record(userId: String) {
        prefs.edit().putString(KEY_USER, userId).commit()
    }

    override fun clearOwed(): Boolean = prefs.getBoolean(KEY_CLEAR_OWED, false)

    // commit(): the clear starts straight after this, and a process killed during it must
    // find the record at its next start.
    @SuppressLint("ApplySharedPref")
    override fun oweClear() {
        prefs.edit().putBoolean(KEY_CLEAR_OWED, true).commit()
    }

    // One commit for both, so a process killed here leaves either the whole record or none
    // of it: never an owner with nothing owed while the data is half gone.
    @SuppressLint("ApplySharedPref")
    override fun forget() {
        prefs.edit().remove(KEY_USER).remove(KEY_CLEAR_OWED).commit()
    }

    private companion object {
        const val PREFS_NAME = "kagua_local_account"
        const val KEY_USER = "user_id"
        const val KEY_CLEAR_OWED = "clear_owed"
    }
}

/**
 * Clears the phone's local data when a different account signs in, and when the account is
 * deleted (v0.7.2, row 76).
 *
 * Signing out clears only the tokens. Room and the photos stay, so that somebody who signs
 * out and back in keeps work the server has not seen yet. Without this, the next account
 * to sign in would see the last one's pieces and workers, and its first sync would push
 * the last one's unsynced roster and names to the server under the new account.
 *
 * Called by [AuthClient] once the server has accepted a sign-in or registration and before
 * the tokens are saved. Nothing can sync for the new account until the tokens exist, and
 * no screen of the signed-in app exists until the sign-in returns, so the clear lands
 * before either can read the old data.
 */
class LocalAccountGuard(
    private val owner: LocalAccountOwner,
    /** Every Room table the app owns, and the photos. Blocking; called off the main thread. */
    private val clearLocalData: () -> Unit,
) {

    /**
     * Records [userId] as the owner, clearing first if somebody else was. Returns whether
     * it cleared.
     *
     * Nothing recorded means a first sign-in, or an install from before this existed whose
     * owner [adoptIfUnrecorded] could not learn. Either way there is no evidence the data
     * belongs to anybody else, and deleting a returning user's unsynced work on a guess
     * would lose what the server has never seen.
     *
     * If the clear throws, nothing is recorded and the exception reaches the sign-in,
     * which fails: better than signing the new account in on top of the old one's data.
     *
     * A clear still owed to a deleted account (row 76) is done here too, whoever signs in:
     * the one at the start of the app failed, or has not run because the app was not
     * restarted. One at a time with [clearForDeletedAccount] and [finishOwedClear], so a
     * sign-in during either waits for it and cannot have its own first sync cleared behind it.
     */
    @Synchronized
    fun beforeSigningIn(userId: String): Boolean {
        val recorded = owner.userId()
        val owed = owner.clearOwed()
        val clear = owed || (recorded != null && recorded != userId)
        if (clear) clearLocalData()
        if (owed) owner.forget()
        owner.record(userId)
        return clear
    }

    /** Whether a deleted account's clear is still owed (row 76). */
    val clearOwed: Boolean get() = owner.clearOwed()

    /**
     * Notes that the local data is owed a clear, the moment the server confirms it has
     * deleted the account (row 76), so that a process killed before
     * [clearForDeletedAccount] finishes still clears at its next start.
     */
    fun oweClear() = owner.oweClear()

    /**
     * Clears the local data now, for the account the server has just deleted (v0.7.2, row
     * 76). Blocking, as the clear is; called off the main thread.
     *
     * The clear stays owed afterwards, until [forgetDeletedAccount]: the caller removes the
     * tokens in between, and a process killed before they are gone must find the clear
     * owed at its next start, or it would open signed in to an account that no longer
     * exists. If the clear throws, it stays owed, and the exception reaches the caller.
     */
    @Synchronized
    fun clearForDeletedAccount() {
        owner.oweClear()
        clearLocalData()
    }

    /**
     * The phone is nobody's, and nothing is owed: the last step after a deleted account's
     * data and tokens have both gone.
     */
    @Synchronized
    fun forgetDeletedAccount() = owner.forget()

    /**
     * Finishes a clear a deleted account is still owed, at the start of the app. Returns
     * whether there was one. Blocking; called off the main thread.
     */
    @Synchronized
    fun finishOwedClear(): Boolean {
        if (!owner.clearOwed()) return false
        clearLocalData()
        owner.forget()
        return true
    }

    /**
     * Records the account already signed in on an install from before this existed.
     *
     * Its tokens still name the account, so the record can be filled in at start rather
     * than waiting for a sign-in that would find nothing recorded. Reads [signedInUserId]
     * only when nothing is recorded, so after the first start it costs nothing.
     */
    fun adoptIfUnrecorded(signedInUserId: () -> String?) {
        if (owner.userId() != null) return
        signedInUserId()?.takeIf { it.isNotBlank() }?.let(owner::record)
    }
}
