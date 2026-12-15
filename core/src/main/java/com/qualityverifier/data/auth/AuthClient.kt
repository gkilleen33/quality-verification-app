package com.qualityverifier.data.auth

import android.util.Log
import com.qualityverifier.data.chat.ChatErrorKind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

@Serializable
private data class RegisterBody(
    @SerialName("invite_code") val inviteCode: String,
    val phone: String,
    val password: String,
    val name: String,
    @SerialName("account_type") val accountType: String,
    @SerialName("business_name") val businessName: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    @SerialName("accuracy_m") val accuracyMetres: Double? = null,
    @SerialName("user_agent") val userAgent: String? = null,
)

@Serializable
private data class SignInBody(
    val phone: String,
    val password: String,
    @SerialName("user_agent") val userAgent: String? = null,
)

@Serializable
private data class RefreshBody(@SerialName("refresh_token") val refreshToken: String)

@Serializable
private data class TokenBody(
    @SerialName("access_token") val accessToken: String = "",
    @SerialName("expires_in") val expiresIn: Long = 0,
    @SerialName("refresh_token") val refreshToken: String = "",
    @SerialName("user_id") val userId: String = "",
    /** Server V39 (row 12). Absent from an older server, which has no shop accounts. */
    @SerialName("shop_mode") val shopMode: Boolean = false,
)

@Serializable
private data class ErrorBody(val error: String = "", val detail: String? = null)

/** What the caller needs to show a person, rather than what the server said. */
sealed interface AuthResult {
    data object Success : AuthResult
    data class Failure(val kind: ChatErrorKind, val message: String) : AuthResult
}

/**
 * Registration, sign-in and refresh against our own server.
 *
 * Deliberately not sharing an interceptor with the chat client: these three calls are the
 * only ones that must *not* attach an access token or trigger a refresh, and building
 * that exception into a shared pipeline is how a refresh ends up recursing into itself.
 */
class AuthClient(
    private val client: OkHttpClient,
    private val store: TokenStore,
    private val baseUrl: String,
    private val json: Json,
    private val deviceName: String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /**
     * Called once a sign-in or registration has succeeded. The container uses it to ask
     * the server about app versions again, as the build plan requires after sign-in.
     */
    private val onSignedIn: () -> Unit = {},
    /**
     * Called with the account's id once the server has accepted a sign-in or registration,
     * before the tokens are saved. The container uses it to clear the previous account's
     * local data (see [LocalAccountGuard]). Runs on [io]; if it throws, the sign-in fails
     * and nothing is saved. Suspending, so the container can first wait for the previous
     * account's push at sign-out to finish reading the rows the clear would delete.
     */
    private val beforeSaving: suspend (userId: String) -> Unit = {},
    /**
     * Called once an account has entered and its tokens are saved, with how it entered: true
     * for a sign-in, false for a registration (v0.7.2, row 81). A sign-in has assessments to
     * fetch and a registration has none, and Home's "Getting your pieces" line depends on
     * which it was. Runs on [io]; never allowed to fail the sign-in it follows.
     */
    private val afterEntering: (bySignIn: Boolean) -> Unit = {},
) {

    /**
     * Whether this account is one of our evaluators, and whether it has terms to agree to.
     * Null if the call failed.
     *
     * Deliberately does not fail the sign-in. Being unable to answer a secondary question
     * is not a reason to refuse somebody entry: the evaluator flag defaults to false with
     * the next sync putting it right, and an unknown terms answer shows Fundi Bora's terms
     * screen, which asks the server again.
     */
    private fun fetchProfile(accessToken: String): ProfileBody? = try {
        val request = Request.Builder().url(baseUrl + "v1/me")
            .addHeader("Authorization", "Bearer $accessToken").get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val text = response.body?.string() ?: return@use null
            json.decodeFromString<ProfileBody>(text)
        }
    } catch (e: Exception) {
        Log.w(TAG, "Could not read the profile after signing in", e)
        null
    }

    suspend fun register(
        inviteCode: String,
        phone: String,
        password: String,
        name: String,
        accountType: String,
        businessName: String?,
        latitude: Double?,
        longitude: Double?,
        accuracyMetres: Double?,
    ): AuthResult = post(
        path = "v1/auth/register",
        body = json.encodeToString(
            RegisterBody(
                inviteCode = inviteCode.trim(),
                phone = phone.trim(),
                password = password,
                name = name.trim(),
                accountType = accountType,
                businessName = businessName?.trim()?.takeIf { it.isNotBlank() },
                latitude = latitude,
                longitude = longitude,
                accuracyMetres = accuracyMetres,
                userAgent = deviceName,
            )
        ),
        bySignIn = false,
    )

    suspend fun signIn(phone: String, password: String): AuthResult = post(
        path = "v1/auth/sign-in",
        body = json.encodeToString(SignInBody(phone.trim(), password, deviceName)),
        bySignIn = true,
    )

    /**
     * Exchanges a refresh token. Returns an outcome rather than a result because the
     * caller — [TokenProvider] — has to tell "refused, sign in again" from "offline, keep
     * what we have", and those lead to opposite actions.
     */
    suspend fun refresh(refreshToken: String): RefreshOutcome = withContext(io) {
        val request = Request.Builder()
            .url(baseUrl + "v1/auth/refresh")
            .post(json.encodeToString(RefreshBody(refreshToken)).toRequestBody(JSON))
            .build()
        try {
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                when {
                    response.isSuccessful -> {
                        val decoded = json.decodeFromString<TokenBody>(text)
                        RefreshOutcome.Renewed(
                            accessToken = decoded.accessToken,
                            expiresInSeconds = decoded.expiresIn,
                            refreshToken = decoded.refreshToken,
                            userId = decoded.userId,
                        )
                    }
                    // 401 is the only answer that means the token is genuinely dead. A
                    // 500 or a 503 must not sign somebody out for a server having a bad
                    // afternoon.
                    response.code == 401 -> RefreshOutcome.Rejected
                    else -> {
                        Log.w(TAG, "Refresh got HTTP ${response.code}")
                        RefreshOutcome.Unavailable
                    }
                }
            }
        } catch (e: IOException) {
            RefreshOutcome.Unavailable
        } catch (e: Exception) {
            // A malformed 200 is not a dead token either.
            Log.w(TAG, "Refresh failed unexpectedly", e)
            RefreshOutcome.Unavailable
        }
    }

    private suspend fun post(path: String, body: String, bySignIn: Boolean): AuthResult = withContext(io) {
        val request = Request.Builder()
            .url(baseUrl + path)
            .post(body.toRequestBody(JSON))
            .build()
        try {
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val decoded = json.decodeFromString<TokenBody>(text)
                    // The user id too: without it the phone cannot tell whose local data
                    // it holds. The server has always sent it.
                    if (decoded.accessToken.isBlank() || decoded.refreshToken.isBlank() ||
                        decoded.userId.isBlank()
                    ) {
                        return@use AuthResult.Failure(
                            ChatErrorKind.UNKNOWN,
                            "Something went wrong. Please try again.",
                        )
                    }
                    // Before the save, so no sync can run for this account while the
                    // previous one's rows are still there to push.
                    beforeSaving(decoded.userId)
                    store.save(
                        accessToken = decoded.accessToken,
                        expiresInSeconds = decoded.expiresIn,
                        refreshToken = decoded.refreshToken,
                        userId = decoded.userId,
                    )
                    // A sign-in has assessments to fetch, a registration none (row 81). Stored
                    // straight after the tokens, before the profile is read over the network:
                    // an app killed in between must not open signed in with no word that its
                    // pieces are still to come. Set either way, so no earlier account's is left.
                    store.setFirstDownloadPending(bySignIn)
                    // From the sign-in answer itself (row 12), so a shop's tablet behaves as
                    // one from its first screen even if the profile read below fails.
                    store.setShopMode(decoded.shopMode)
                    // Fetched here, not left to the next sync. An evaluator who registers
                    // and goes straight into an assessment — which is exactly what somebody
                    // handed a code does — would otherwise finish it before the phone knew
                    // they were an evaluator, and never be asked for the review the
                    // walkthrough existed to produce.
                    // The terms answer is forgotten first, so a failed read leaves "not
                    // asked" rather than whatever the store last held.
                    store.setTermsRequired(null)
                    // The same for the own number (row 52): never another account's.
                    store.setOwnPhone(null)
                    fetchProfile(decoded.accessToken)?.let { profile ->
                        store.setTester(profile.isTester)
                        store.setTermsRequired(profile.termsRequired)
                        store.setShopMode(profile.shopMode)
                        profile.phone?.let(store::setOwnPhone)
                    }
                    // Never allowed to fail the sign-in it follows. Before onSignedIn, so the
                    // first screen already knows whether a first download is to come.
                    runCatching { afterEntering(bySignIn) }
                        .onFailure { Log.w(TAG, "Post-sign-in hook failed", it) }
                    runCatching { onSignedIn() }
                        .onFailure { Log.w(TAG, "Post-sign-in hook failed", it) }
                    AuthResult.Success
                } else {
                    AuthResult.Failure(kindFor(response.code), messageFor(response.code, text))
                }
            }
        } catch (e: IOException) {
            AuthResult.Failure(
                ChatErrorKind.NETWORK,
                "No internet connection. Please try again when you're back online.",
            )
        } catch (e: Exception) {
            Log.w(TAG, "Auth request failed", e)
            AuthResult.Failure(ChatErrorKind.UNKNOWN, "Something went wrong. Please try again.")
        }
    }

    private fun kindFor(status: Int): ChatErrorKind = when (status) {
        400, 409 -> ChatErrorKind.REQUEST
        401, 403 -> ChatErrorKind.AUTH
        429 -> ChatErrorKind.RATE_LIMIT
        in 500..599 -> ChatErrorKind.SERVER
        else -> ChatErrorKind.UNKNOWN
    }

    /**
     * Wording for a person, keyed on the server's error code rather than passed through.
     *
     * The server's own strings are deliberately terse and sometimes deliberately vague —
     * "invite_unusable" covers unknown, revoked and already-redeemed so the endpoint
     * cannot be used to test guessed codes. What a customer needs is a sentence telling
     * them what to do next.
     */
    private fun messageFor(status: Int, body: String): String {
        val code = runCatching { json.decodeFromString<ErrorBody>(body).error }.getOrNull()
        return when (code) {
            "invite_unusable" ->
                "That invite code can't be used. Check it, or ask us for a new one."
            "phone_taken" ->
                "That number already has an account. Sign in instead."
            "invalid_credentials" ->
                "That number and password don't match. Please try again."
            "locked" ->
                "Too many attempts. Please wait a few minutes and try again."
            "invalid_request" ->
                runCatching { json.decodeFromString<ErrorBody>(body).detail }.getOrNull()
                    ?: "Please check what you've entered."
            else -> when {
                status >= 500 -> "Our server is having trouble. Please try again shortly."
                else -> "Something went wrong. Please try again."
            }
        }
    }

    private companion object {
        const val TAG = "AuthClient"
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

@Serializable
private data class ProfileBody(
    @SerialName("is_tester") val isTester: Boolean = false,
    /** Absent from a server older than the terms (v0.5.0), and then false, as it was. */
    @SerialName("terms_required") val termsRequired: Boolean = false,
    /** Absent from a server before V39, and then false: no shop accounts existed. */
    @SerialName("shop_mode") val shopMode: Boolean = false,
    /** The account's own number (row 52). Absent from a server before v0.7.0. */
    val phone: String? = null,
)
