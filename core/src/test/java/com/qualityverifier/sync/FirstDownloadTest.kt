package com.qualityverifier.sync

import com.qualityverifier.data.auth.AuthClient
import com.qualityverifier.data.auth.AuthResult
import com.qualityverifier.data.auth.RefreshOutcome
import com.qualityverifier.data.auth.TokenProvider
import com.qualityverifier.data.auth.TokenStore
import com.qualityverifier.data.db.SessionImageStore
import com.qualityverifier.data.session.SessionRepository
import com.qualityverifier.data.sync.AssessmentSync
import com.qualityverifier.data.sync.FirstDownload
import com.qualityverifier.data.sync.SyncClient
import com.qualityverifier.data.sync.SyncStatus
import com.qualityverifier.data.sync.SyncStep
import com.qualityverifier.data.workers.StudioRepository
import com.qualityverifier.data.workers.WorkerRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit

/**
 * Home says that assessments are still downloading after a person signs in (v0.7.2, release
 * scope row 81).
 *
 * The record behind the line: set by a sign-in and not by a registration, kept with the
 * tokens across a restart, cleared when a sync has read the server's list through, kept by
 * a sync that fails. Against the real AuthClient, SyncClient and AssessmentSync and a
 * stand-in server, wired as AppContainer wires them.
 */
class FirstDownloadTest {

    private lateinit var server: MockWebServer

    /** What the server answers a request for the list of assessments. */
    @Volatile private var listAnswer: () -> MockResponse = { MockResponse().setResponseCode(200).setBody("""{"sessions":[]}""") }

    @Volatile private var signInAccepted = true

    @Before
    fun setUp() {
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    return when {
                        request.method == "POST" && path == "/v1/auth/sign-in" && !signInAccepted ->
                            MockResponse().setResponseCode(401).setBody("""{"error":"invalid_credentials"}""")
                        request.method == "POST" && path.startsWith("/v1/auth/") ->
                            MockResponse().setResponseCode(200).setBody(TOKENS)
                        request.method == "GET" && path == "/v1/me" -> MockResponse().setResponseCode(200).setBody("{}")
                        request.method == "GET" && path == "/v1/sessions" -> listAnswer()
                        else -> MockResponse().setResponseCode(503)
                    }
                }
            }
            start()
        }
    }

    @After
    fun tearDown() = server.shutdown()

    /** The tokens' file, in memory: what a restart finds is whatever is in here. */
    private class TokensOnPhone : TokenStore {
        private var access: String? = null
        private var refresh: String? = null
        private var user: String? = null
        private var firstDownload = false
        override fun accessToken() = access
        override fun refreshToken() = refresh
        override fun userId() = user
        override fun accessTokenExpiresAt() = System.currentTimeMillis() + 60 * 60 * 1000
        override fun save(accessToken: String, expiresInSeconds: Long, refreshToken: String, userId: String) {
            access = accessToken
            refresh = refreshToken
            user = userId
        }
        override fun isTester() = false
        override fun setTester(value: Boolean) = Unit
        override fun firstDownloadPending() = firstDownload
        override fun setFirstDownloadPending(value: Boolean) {
            firstDownload = value
        }
        override fun clear() {
            access = null
            refresh = null
            user = null
            firstDownload = false
        }
    }

    /** The app as it starts: a sync and an auth client over the tokens on the phone. */
    private inner class App(val tokens: TokensOnPhone) {
        private val http = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
        private val json = Json { ignoreUnknownKeys = true }
        val sync = AssessmentSync(
            client = SyncClient(
                client = http,
                tokens = TokenProvider(tokens, { RefreshOutcome.Unavailable }),
                baseUrl = server.url("/").toString(),
                json = json,
                io = Dispatchers.Unconfined,
            ),
            sessions = stub<SessionRepository>(
                "pendingRemoteDeletes" to { emptyList<String>() },
                "pendingTesterFeedback" to { emptyList<Any>() },
                "unsyncedPieceLabels" to { emptyList<Any>() },
                "unsyncedPieceStudios" to { emptyList<Any>() },
                "knownSessions" to { emptyMap<String, Long>() },
                "dismissedSessions" to { emptySet<String>() },
            ),
            images = stub<SessionImageStore>(),
            tokens = tokens,
            workers = stub<WorkerRepository>(),
            studios = stub<StudioRepository>(),
            rosterEnabled = false,
            io = Dispatchers.Unconfined,
            now = { 1_000L },
        )
        val auth = AuthClient(
            client = http,
            store = tokens,
            baseUrl = server.url("/").toString(),
            json = json,
            deviceName = "test",
            io = Dispatchers.Unconfined,
            // As AppContainer wires it.
            afterEntering = { bySignIn -> sync.entered(bySignIn) },
        )

        suspend fun signIn() = auth.signIn("+254700000001", "a password")

        suspend fun register() = auth.register(
            inviteCode = "INVITE", phone = "+254700000001", password = "a password", name = "Wanjiru",
            accountType = "individual", businessName = null, latitude = null, longitude = null, accuracyMetres = null,
        )
    }

    @Test
    fun `row 81 - a sign-in says a first download is to come`() = runTest {
        val app = App(TokensOnPhone())
        assertFalse(app.sync.firstDownloadPending.value)

        assertEquals(AuthResult.Success, app.signIn())

        assertTrue(app.sync.firstDownloadPending.value)
        assertTrue(app.tokens.firstDownloadPending())
        // Home shows the line while that sync runs, and before it has started.
        assertTrue(FirstDownload.shows(pending = true, status = app.sync.status.value, syncing = true))
        assertTrue(FirstDownload.shows(pending = true, status = app.sync.status.value, syncing = false))
    }

    @Test
    fun `row 81 - a registration does not, since a new account has nothing to fetch`() = runTest {
        val app = App(TokensOnPhone())

        assertEquals(AuthResult.Success, app.register())

        assertFalse(app.sync.firstDownloadPending.value)
        assertFalse(app.tokens.firstDownloadPending())
    }

    @Test
    fun `row 81 - a sign-in the server refuses sets nothing`() = runTest {
        signInAccepted = false
        val app = App(TokensOnPhone())

        assertTrue(app.signIn() is AuthResult.Failure)

        assertFalse(app.sync.firstDownloadPending.value)
    }

    @Test
    fun `row 81 - the first sync that reads the server's list through ends it`() = runTest {
        val app = App(TokensOnPhone())
        app.signIn()

        val result = app.sync.run()

        assertTrue(result.reachedServer)
        assertFalse(app.sync.firstDownloadPending.value)
        assertFalse(app.tokens.firstDownloadPending())
        assertFalse(FirstDownload.shows(app.sync.firstDownloadPending.value, app.sync.status.value, syncing = false))
    }

    @Test
    fun `row 81 - a sync that fails keeps it, and the red box takes the line's place until a retry`() = runTest {
        listAnswer = { MockResponse().setResponseCode(503) }
        val app = App(TokensOnPhone())
        app.signIn()

        val result = app.sync.run()

        assertFalse(result.reachedServer)
        assertTrue(app.sync.firstDownloadPending.value)
        assertTrue(app.tokens.firstDownloadPending())
        val failed = app.sync.status.value
        assertTrue(SyncStep.PULL in failed.failed)
        // "Can't reach the server" says it; "Getting your pieces" would not be true.
        assertFalse(FirstDownload.shows(pending = true, status = failed, syncing = false))
        // "Try again": a sync is running, so the line is back.
        assertTrue(FirstDownload.shows(pending = true, status = failed, syncing = true))

        // The retry reaches the server, and the first download is over.
        listAnswer = { MockResponse().setResponseCode(200).setBody("""{"sessions":[]}""") }
        app.sync.run()
        assertFalse(app.sync.firstDownloadPending.value)
    }

    @Test
    fun `row 81 - the record is kept across a restart of the app`() = runTest {
        val phone = TokensOnPhone()
        App(phone).signIn()

        // The app is closed mid-download and opened again: a new sync over the same tokens.
        val restarted = App(phone)

        assertTrue(restarted.sync.firstDownloadPending.value)
        restarted.sync.run()
        assertFalse(restarted.sync.firstDownloadPending.value)
        assertFalse(App(phone).sync.firstDownloadPending.value)
    }

    @Test
    fun `row 81 - an ordinary sync never shows the line`() = runTest {
        // Signed in on an earlier day, or registered here: nothing is pending.
        val app = App(TokensOnPhone())
        app.register()

        assertFalse(FirstDownload.shows(app.sync.firstDownloadPending.value, SyncStatus(), syncing = true))
        app.sync.run()
        assertFalse(FirstDownload.shows(app.sync.firstDownloadPending.value, app.sync.status.value, syncing = false))
    }

    @Test
    fun `row 81 - a registration after another account's unfinished download starts with nothing pending`() = runTest {
        // One account signs in and signs out before its download ends; a new one registers
        // on the same phone, in the same run of the app.
        val phone = TokensOnPhone()
        val app = App(phone)
        app.signIn()
        phone.clear()

        app.register()

        assertFalse(app.sync.firstDownloadPending.value)
    }

    /** An interface whose named methods answer, suspend ones included, and whose others fail. */
    private inline fun <reified T : Any> stub(vararg answers: Pair<String, () -> Any?>): T {
        val byName = answers.toMap()
        return Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { proxy, method, _ ->
            when (method.name) {
                "toString" -> "stub ${T::class.java.simpleName}"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> false
                else -> byName[method.name]?.invoke()
                    ?: throw UnsupportedOperationException("${T::class.java.simpleName}.${method.name} is not stubbed")
            }
        } as T
    }

    private companion object {
        const val TOKENS = """{"access_token":"access","expires_in":900,"refresh_token":"refresh","user_id":"u1"}"""
    }
}
