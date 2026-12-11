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

    /** What the server answers a request for one assessment. */
    @Volatile private var detailAnswer: () -> MockResponse = { MockResponse().setResponseCode(503) }

    /** Run as the server answers the profile read that follows a sign-in. */
    @Volatile private var atProfileRead: () -> Unit = {}

    @Volatile private var signInAccepted = true

    private val written: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf<String>())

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
                        request.method == "GET" && path == "/v1/me" -> {
                            atProfileRead()
                            MockResponse().setResponseCode(200).setBody("{}")
                        }
                        request.method == "GET" && path == "/v1/sessions" -> listAnswer()
                        request.method == "GET" && path == "/v1/sessions/$SESSION" -> detailAnswer()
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
        @Volatile private var firstDownload = false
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
                "applyPieceStage" to { Unit },
                "writeSynced" to { written += "assessment"; Unit },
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
    fun `row 81 - a download cut short part-way keeps the record and shows the red box, not a short list alone`() = runTest {
        // The list is read, and then the signal goes: the server will not hand over the one
        // assessment it listed. Home must not show a short list with nothing to say why.
        listAnswer = { MockResponse().setResponseCode(200).setBody("""{"sessions":[$SESSION_JSON]}""") }
        val app = App(TokensOnPhone())
        app.signIn()

        val result = app.sync.run()

        assertTrue(result.reachedServer)
        assertEquals(1, result.missed)
        assertTrue(written.isEmpty())
        assertTrue("the first download was called finished", app.sync.firstDownloadPending.value)
        assertTrue(app.tokens.firstDownloadPending())
        // Said as "can't reach the server", with its "Try again".
        assertTrue(SyncStep.PULL in app.sync.status.value.failed)
        assertFalse(FirstDownload.shows(pending = true, status = app.sync.status.value, syncing = false))

        // "Try again", with the signal back: the assessment arrives and the download is over.
        detailAnswer = { MockResponse().setResponseCode(200).setBody("""{"session":$SESSION_JSON,"messages":[]}""") }
        app.sync.run()
        assertEquals(listOf("assessment"), written.toList())
        assertFalse(app.sync.firstDownloadPending.value)
        assertTrue(app.sync.status.value.failed.isEmpty())
    }

    @Test
    fun `row 81 - an assessment the server can never hand over does not keep the red box up for good`() = runTest {
        // Not a lost signal: the phone is online, and this one assessment fails every time.
        // The first miss is treated as a download cut short; the retry's is not.
        listAnswer = { MockResponse().setResponseCode(200).setBody("""{"sessions":[$SESSION_JSON]}""") }
        detailAnswer = { MockResponse().setResponseCode(500) }
        val app = App(TokensOnPhone())
        app.signIn()

        app.sync.run()
        assertTrue(app.sync.firstDownloadPending.value)
        assertTrue(SyncStep.PULL in app.sync.status.value.failed)

        // "Try again": the same assessment fails again.
        val again = app.sync.run()

        assertEquals(1, again.missed)
        assertEquals(0, again.newlyMissed)
        assertFalse("the first download never ends", app.sync.firstDownloadPending.value)
        assertTrue("can't reach the server, on a phone that can", app.sync.status.value.failed.isEmpty())
    }

    @Test
    fun `row 81 - on an ordinary sync an assessment the server will not hand over is not a failed sync`() = runTest {
        // As before v0.7.2: it is fetched next time, and no red box shows for it.
        listAnswer = { MockResponse().setResponseCode(200).setBody("""{"sessions":[$SESSION_JSON]}""") }
        val app = App(TokensOnPhone())
        app.register()

        val result = app.sync.run()

        assertEquals(1, result.missed)
        assertTrue(app.sync.status.value.failed.isEmpty())
    }

    @Test
    fun `row 81 - the record is on the phone before the profile is read, so a kill during sign-in keeps it`() = runTest {
        val phone = TokensOnPhone()
        var pendingAtProfileRead: Boolean? = null
        atProfileRead = { pendingAtProfileRead = phone.firstDownloadPending() }

        App(phone).signIn()

        assertEquals(true, pendingAtProfileRead)
    }

    @Test
    fun `row 81 - a sync begun for one account does not end the next account's first download`() = runTest {
        // One maker signs out while a sync of theirs is still waiting on the server; another
        // signs in before it answers.
        val phone = TokensOnPhone()
        val app = App(phone)
        app.signIn()
        listAnswer = {
            // The next account signs in while the first one's list request is in flight.
            phone.save("access-2", 900, "refresh-2", "u2")
            phone.setFirstDownloadPending(true)
            MockResponse().setResponseCode(200).setBody("""{"sessions":[]}""")
        }

        app.sync.run()

        assertTrue("the first account's sync ended the second's download", phone.firstDownloadPending())
        assertTrue(app.sync.firstDownloadPending.value)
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
        const val SESSION = "2ff77920-3928-46e5-8a77-5e16c1e901c6"
        const val SESSION_JSON = """{"id":"$SESSION","item_type_id":"wooden-stool","created_at":1,"updated_at":2}"""
    }
}
