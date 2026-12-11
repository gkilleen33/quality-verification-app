package com.qualityverifier.sync

import com.qualityverifier.data.auth.RefreshOutcome
import com.qualityverifier.data.auth.TokenProvider
import com.qualityverifier.data.auth.TokenStore
import com.qualityverifier.data.db.SessionImageStore
import com.qualityverifier.data.session.SessionRepository
import com.qualityverifier.data.sync.AssessmentSync
import com.qualityverifier.data.sync.SyncClient
import com.qualityverifier.data.workers.StudioRepository
import com.qualityverifier.data.workers.WorkerRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * No sync writes while the phone is being cleared after its account was deleted, or after
 * (v0.7.2, release scope row 76).
 *
 * A person signs in on a phone, the first sync starts downloading their assessments, and
 * they delete the account from Settings. Without this the sync, still running, writes the
 * next assessment and its photos onto the phone that has just been cleared.
 *
 * Against the real SyncClient and a stand-in server, with real threads: the sync is held
 * inside a request, as it is on a slow connection, while the clear asks it to stop.
 */
class AssessmentSyncStopTest {

    private lateinit var server: MockWebServer

    /** The server has been asked for the list of assessments. */
    private val listAsked = CountDownLatch(1)

    /** Lets the server answer that request. */
    private val answerList = CountDownLatch(1)

    private val asked: MutableList<String> = Collections.synchronizedList(mutableListOf<String>())
    private val written: MutableList<String> = Collections.synchronizedList(mutableListOf<String>())

    /** Run inside the write of a downloaded assessment, before it lands. */
    @Volatile private var duringWrite: () -> Unit = {}

    @Before
    fun setUp() {
        server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    asked += "${request.method} $path"
                    return when {
                        request.method == "GET" && path == "/v1/sessions" -> {
                            listAsked.countDown()
                            answerList.await(10, TimeUnit.SECONDS)
                            MockResponse().setResponseCode(200).setBody("""{"sessions":[$SESSION_JSON]}""")
                        }
                        request.method == "GET" && path == "/v1/sessions/$SESSION" ->
                            MockResponse().setResponseCode(200).setBody("""{"session":$SESSION_JSON,"messages":[]}""")
                        // The profile and anything else: not what this test is about.
                        else -> MockResponse().setResponseCode(503)
                    }
                }
            }
            start()
        }
    }

    @After
    fun tearDown() {
        answerList.countDown()
        server.shutdown()
    }

    private fun sync(): AssessmentSync {
        val client = SyncClient(
            client = OkHttpClient.Builder().readTimeout(15, TimeUnit.SECONDS).build(),
            tokens = TokenProvider(Tokens, { RefreshOutcome.Unavailable }),
            baseUrl = server.url("/").toString(),
            json = Json { ignoreUnknownKeys = true },
            io = Dispatchers.Unconfined,
        )
        val sessions = stub<SessionRepository>(
            "pendingRemoteDeletes" to { emptyList<String>() },
            "pendingTesterFeedback" to { emptyList<Any>() },
            "unsyncedPieceLabels" to { emptyList<Any>() },
            "unsyncedPieceStudios" to { emptyList<Any>() },
            "knownSessions" to { emptyMap<String, Long>() },
            "dismissedSessions" to { emptySet<String>() },
            "applyPieceStage" to { written += "stage"; Unit },
            "writeSynced" to { duringWrite(); written += "assessment"; Unit },
        )
        return AssessmentSync(
            client = client,
            sessions = sessions,
            images = stub<SessionImageStore>(),
            tokens = Tokens,
            workers = stub<WorkerRepository>(),
            studios = stub<StudioRepository>(),
            rosterEnabled = false,
            io = Dispatchers.Unconfined,
            now = { 1_000L },
        )
    }

    @Test
    fun `an undisturbed sync writes the assessment the server lists`() = runBlocking {
        // The harness, checked: without a stop, this server and these stubs do write.
        answerList.countDown()

        val result = sync().run()

        assertEquals(1, result.fetched)
        assertEquals(listOf("assessment"), written.toList())
    }

    @Test
    fun `row 76 - a running sync stops without writing, and the clear waits for it`() = runBlocking {
        val sync = sync()

        val running = async(Dispatchers.IO) { runCatching { sync.run() } }
        assertTrue("the sync never asked for its list", listAsked.await(10, TimeUnit.SECONDS))

        // The clear: asks the sync to stop while it is inside that request, then lets the
        // server answer, as cancelling the request does in the app. What the sync had
        // written by the time the clear was let in is read inside it.
        val clear = async(Dispatchers.IO) {
            sync.stoppedWhile(whileWaiting = { answerList.countDown() }) { written.toList() }
        }

        val outcome = running.await()
        val writtenBeforeClear = clear.await()

        // Stopped as a cancellation, which no screen reports as a failed sync.
        assertTrue("${outcome.exceptionOrNull()}", outcome.exceptionOrNull() is CancellationException)
        assertEquals(null, sync.status.value.failedAt)
        // It had the list of assessments in hand and fetched none of them.
        assertTrue("wrote before the clear: $writtenBeforeClear", writtenBeforeClear.isEmpty())
        assertTrue("wrote: $written", written.isEmpty())
        assertFalse("asked: $asked", asked.any { it == "GET /v1/sessions/$SESSION" })
    }

    @Test
    fun `row 76 - the clear starts only once a sync that is writing has finished`() = runBlocking {
        // The sync is past its last check and inside the write of an assessment. The clear
        // must not run beside that write: it would delete the rows and the write would then
        // put the assessment back.
        val inWrite = CountDownLatch(1)
        val finishWrite = CountDownLatch(1)
        duringWrite = {
            inWrite.countDown()
            finishWrite.await(10, TimeUnit.SECONDS)
        }
        answerList.countDown()
        val sync = sync()
        val cleared: MutableList<List<String>> = Collections.synchronizedList(mutableListOf<List<String>>())

        val running = async(Dispatchers.IO) { runCatching { sync.run() } }
        assertTrue("the sync never reached its write", inWrite.await(10, TimeUnit.SECONDS))
        val clear = async(Dispatchers.IO) { sync.stoppedWhile { cleared += written.toList() } }

        // Time enough for a clear that did not wait to have run.
        delay(300)
        assertTrue("the clear ran beside the write", cleared.isEmpty())

        finishWrite.countDown()
        running.await()
        clear.await()
        // It ran once, after the write had landed, so what it clears includes that write.
        assertEquals(listOf(listOf("assessment")), cleared.toList())
    }

    @Test
    fun `row 76 - requests are cancelled again and again while the clear waits for the sync`() = runBlocking {
        // The sync may pass its last check and start one more request just after the first
        // cancel. One cancel would leave the clear waiting on that request for as long as
        // the server took.
        val inWrite = CountDownLatch(1)
        val finishWrite = CountDownLatch(1)
        duringWrite = {
            inWrite.countDown()
            finishWrite.await(10, TimeUnit.SECONDS)
        }
        answerList.countDown()
        val sync = sync()
        val thirdCancel = CountDownLatch(3)

        val running = async(Dispatchers.IO) { runCatching { sync.run() } }
        assertTrue(inWrite.await(10, TimeUnit.SECONDS))
        val clear = async(Dispatchers.IO) { sync.stoppedWhile(whileWaiting = { thirdCancel.countDown() }) { } }

        assertTrue("cancelled once and never again", thirdCancel.await(10, TimeUnit.SECONDS))
        finishWrite.countDown()
        running.await()
        clear.await()
    }

    @Test
    fun `row 76 - a clear given up while it waits leaves the sync able to run`() = runBlocking {
        // The stop is asked for, and its caller is cancelled before the sync lets it in. The
        // flag must come down with it, or no sync would ever run again in this process.
        val inWrite = CountDownLatch(1)
        val finishWrite = CountDownLatch(1)
        duringWrite = {
            inWrite.countDown()
            finishWrite.await(10, TimeUnit.SECONDS)
        }
        answerList.countDown()
        val sync = sync()
        var cleared = false

        val running = async(Dispatchers.IO) { runCatching { sync.run() } }
        assertTrue(inWrite.await(10, TimeUnit.SECONDS))
        val asked = CountDownLatch(1)
        val clear = launch(Dispatchers.IO) {
            sync.stoppedWhile(whileWaiting = { asked.countDown() }) { cleared = true }
        }
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        clear.cancelAndJoin()

        finishWrite.countDown()
        running.await()
        assertFalse("the clear ran after it was given up", cleared)

        // The next sync is an ordinary one.
        duringWrite = {}
        written.clear()
        assertEquals(1, sync.run().fetched)
        assertEquals(listOf("assessment"), written.toList())
    }

    @Test
    fun `row 76 - a sync that asks while the phone is being cleared waits for the clear`() = runBlocking {
        val sync = sync()
        answerList.countDown()
        val clearing = CompletableDeferred<Unit>()
        val finishClear = CompletableDeferred<Unit>()

        val clear = async(Dispatchers.IO) {
            sync.stoppedWhile {
                clearing.complete(Unit)
                finishClear.await()
                asked.toList() to written.toList()
            }
        }
        clearing.await()
        val late = async(Dispatchers.IO) { runCatching { sync.run() } }
        // Time enough for a sync that did not wait to reach the server.
        delay(300)
        assertFalse("the sync did not wait", late.isCompleted)

        finishClear.complete(Unit)
        val (askedDuringClear, writtenDuringClear) = clear.await()
        late.await()

        assertTrue("asked during the clear: $askedDuringClear", askedDuringClear.isEmpty())
        assertTrue("wrote during the clear: $writtenDuringClear", writtenDuringClear.isEmpty())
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

    private object Tokens : TokenStore {
        override fun accessToken() = "access"
        override fun refreshToken() = "refresh"
        override fun userId() = "u1"
        override fun accessTokenExpiresAt() = System.currentTimeMillis() + 60 * 60 * 1000
        override fun save(accessToken: String, expiresInSeconds: Long, refreshToken: String, userId: String) = Unit
        override fun isTester() = false
        override fun setTester(value: Boolean) = Unit
        override fun clear() = Unit
    }

    private companion object {
        const val SESSION = "2ff77920-3928-46e5-8a77-5e16c1e901c6"
        const val SESSION_JSON =
            """{"id":"$SESSION","item_type_id":"wooden-stool","created_at":1,"updated_at":2}"""
    }
}
