package com.qualityverifier.data.aireports

import android.util.Log
import com.qualityverifier.data.auth.AuthenticatedHttp
import com.qualityverifier.data.auth.TokenProvider
import com.qualityverifier.data.db.AiReplyReportEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/** What the server made of one report (row 102), as the phone acts on it. */
enum class AiReportSend {
    /** 201 stored, or 200 already reported: done. */
    ACCEPTED,

    /** 404: the session or reply is not on the server (yet). Kept for the next sync. */
    NOT_YET,

    /**
     * No answer (no connection, no token), the server failing (5xx), this build below the
     * minimum (426), terms to agree to first, a 401 after the refresh, or a proxy's 408 or 429.
     * Kept for the next sync.
     */
    UNREACHABLE,

    /** Any other 4xx: the server will never take it (403 another account's, 422 a bad field). Dropped. */
    REFUSED,
}

/** Sends one report. An interface so the repository's rules can be tested without a server. */
fun interface AiReportApi {
    suspend fun send(report: AiReplyReportEntity): AiReportSend
}

/** The body of `POST /v1/ai-reports`, as the server's AiReportDto reads it. No audience. */
@Serializable
private data class AiReportBody(
    val reportId: String,
    val sessionId: String,
    val messageId: String,
    val reason: String,
    val shownLanguage: String,
    val note: String? = null,
    val replySha256: String,
)

/**
 * `POST /v1/ai-reports` (server V48, row 102), beside the other clients in `core/`. Through
 * [AuthenticatedHttp], so the token refresh is the shared single-flight one; through the app's
 * own OkHttp client, so the request carries `X-App-Id` and `X-App-Version` like every other.
 */
class AiReportClient(
    client: OkHttpClient,
    tokens: TokenProvider,
    private val baseUrl: String,
    private val json: Json,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : AiReportApi {

    private val http = AuthenticatedHttp(client, tokens, TAG)

    override suspend fun send(report: AiReplyReportEntity): AiReportSend = withContext(io) {
        val body = json.encodeToString(
            AiReportBody.serializer(),
            AiReportBody(
                reportId = report.id,
                sessionId = report.sessionId,
                messageId = report.messageId,
                reason = report.reason,
                shownLanguage = report.shownLanguage,
                note = report.note,
                replySha256 = report.replySha256,
            ),
        ).toRequestBody(JSON)
        // Reading a 403's body can fail as the connection drops, after AuthenticatedHttp's own
        // catch: kept, as any other failure to hear the answer is.
        try {
            http.send { token ->
                Request.Builder().url(baseUrl + "v1/ai-reports")
                    .addHeader("Authorization", "Bearer $token").post(body).build()
            }?.use { response ->
                outcomeOf(response.code) { response.peekBody(512).string() }
            } ?: AiReportSend.UNREACHABLE
        } catch (e: IOException) {
            Log.i(TAG, "AI reply report answer not read: ${e.javaClass.simpleName}")
            AiReportSend.UNREACHABLE
        }
    }

    companion object {
        private const val TAG = "AiReportClient"
        private val JSON = "application/json; charset=utf-8".toMediaType()

        /**
         * What the phone does with each status. [body] is read only for a 403, to tell the terms
         * gate's `terms_required` (keep: the report waits for the agreement) from a refusal.
         */
        fun outcomeOf(code: Int, body: () -> String): AiReportSend = when {
            code in 200..299 -> AiReportSend.ACCEPTED
            code == 404 -> AiReportSend.NOT_YET
            // 426: this build is below the server's minimum; the updated app sends it.
            code == 426 -> AiReportSend.UNREACHABLE
            code == 403 && body().contains("terms_required") -> AiReportSend.UNREACHABLE
            // 401 after the refresh: the account is signed out or gone; a later sign-in of
            // another account clears the table, and the push at sign-out has had its try.
            code == 401 -> AiReportSend.UNREACHABLE
            // A proxy's "too slow" or "too many": try again later. The route sends neither.
            code == 408 || code == 429 -> AiReportSend.UNREACHABLE
            code in 400..499 -> {
                Log.w(TAG, "Server refused an AI reply report ($code); dropping it")
                AiReportSend.REFUSED
            }
            else -> AiReportSend.UNREACHABLE
        }
    }
}
