package com.qualityverifier.auth

import android.content.ContextWrapper
import com.qualityverifier.data.auth.DeletedAccountClear
import com.qualityverifier.data.auth.LocalAccountGuard
import com.qualityverifier.data.auth.LocalAccountOwner
import com.qualityverifier.data.db.ImageFileStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.Executors

/**
 * Deleting an account clears the phone (v0.7.2, release scope row 76).
 *
 * Against the real image store in a temporary folder, as ShopTabletWipeTest is, so "every
 * photo" is a fact about the disk; the tables are a set, cleared by the same lambda that
 * deletes the photos, as AppContainer's is. The sync's side of it, that a running sync stops
 * without writing, is AssessmentSyncStopTest; the record that survives a killed process is
 * LocalAccountGuardTest.
 */
class DeletedAccountClearTest {

    @get:Rule
    val folder = TemporaryFolder()

    /** The container's background scope: its own thread, never the caller's. */
    private val clearThread: ExecutorCoroutineDispatcher =
        Executors.newSingleThreadExecutor { Thread(it, CLEAR_THREAD) }.asCoroutineDispatcher()
    private val background = CoroutineScope(SupervisorJob() + clearThread)

    @After
    fun stop() {
        clearThread.close()
    }

    /** A phone signed in to [ACCOUNT], holding two assessments, as the app builds it. */
    private inner class Phone(
        private val serverDeletes: Boolean = true,
        private val clearFails: Boolean = false,
    ) {
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf<String>())
        val rows: MutableSet<String> = Collections.synchronizedSet(mutableSetOf(A, B))
        val images = ImageFileStore(ContextWrapper(null), filesDir = { folder.root })
        val owner = MemoryOwner(recorded = ACCOUNT)

        @Volatile var signedIn = true
        @Volatile var clearedOn: String? = null
        @Volatile var signedInWhenCleared: Boolean? = null
        @Volatile var owedWhenTokensWent: Boolean? = null

        val guard = LocalAccountGuard(owner) {
            clearedOn = Thread.currentThread().name
            signedInWhenCleared = signedIn
            if (clearFails) error("disk full")
            rows.clear()
            images.deleteAll()
            events += "cleared"
        }

        val deleted = DeletedAccountClear(
            guard = guard,
            deleteAccount = { serverDeletes },
            whileSyncStopped = { block ->
                events += "sync stopped"
                block()
                events += "sync may run"
            },
            removeTokens = {
                owedWhenTokensWent = owner.clearOwed()
                signedIn = false
                events += "tokens removed"
            },
            scope = background,
        )

        /** Photos for each assessment, written where the camera writes them, with their metadata. */
        fun photograph(): List<File> = rows.toList().flatMap { id ->
            (1..3).map { n ->
                images.newImageFile(id).apply {
                    writeBytes(ByteArray(32) { n.toByte() })
                    File(parentFile, "$nameWithoutExtension.meta.json").writeText("{}")
                }
            }
        }

        fun filesLeft(): List<File> = File(folder.root, "images").walkTopDown().filter { it.isFile }.toList()
    }

    @Test
    fun `row 76 - deleting an account empties the phone's database and photo folder`() = runBlocking {
        val phone = Phone()
        val photos = phone.photograph()
        assertTrue(photos.all { it.exists() })

        assertTrue(phone.deleted.deleteOnServer())
        phone.deleted.clearPhone()

        assertTrue("an assessment row is left", phone.rows.isEmpty())
        assertTrue("a photo is left", photos.none { it.exists() })
        assertTrue("files left: ${phone.filesLeft()}", phone.filesLeft().isEmpty())
        assertFalse("still signed in", phone.signedIn)
        // Nobody's phone now, with nothing owed: the next account to sign in starts clean
        // and clears nothing.
        assertNull(phone.owner.userId())
        assertFalse(phone.owner.clearOwed())
    }

    @Test
    fun `row 76 - the clear runs off the caller's thread and ends before the tokens go`() = runBlocking {
        // The screens call this on the main thread, where Room refuses clearAllTables.
        val phone = Phone()
        phone.photograph()
        val caller = Thread.currentThread()
        assertFalse(caller.name.startsWith(CLEAR_THREAD))

        phone.deleted.clearPhone()

        // startsWith: the coroutine library adds the coroutine's name to the thread's in tests.
        assertTrue("cleared on ${phone.clearedOn}", phone.clearedOn.orEmpty().startsWith(CLEAR_THREAD))
        assertNotEquals(caller.name, phone.clearedOn)
        assertEquals("the tokens were still there during the clear", true, phone.signedInWhenCleared)
        // The tokens go inside the stop, so a sync let run afterwards has none to ask with.
        assertEquals(listOf("sync stopped", "cleared", "tokens removed", "sync may run"), phone.events)
    }

    @Test
    fun `row 76 - the clear is still owed while the tokens go, and settled only after`() = runBlocking {
        // A process killed after the clear and before the tokens have gone must find the
        // clear owed at its next start, which signs it out; otherwise it would open on Home,
        // signed in to an account that no longer exists.
        val phone = Phone()

        phone.deleted.clearPhone()

        assertEquals(true, phone.owedWhenTokensWent)
        assertFalse(phone.owner.clearOwed())
        assertNull(phone.owner.userId())
    }

    @Test
    fun `row 76 - the app's own files go after the container's clear and before the tokens`() = runBlocking {
        // Fundi Bora's report PDFs, which the container cannot see. Inside the stop, so a
        // download that was under way has been cancelled and cannot write one behind it.
        val phone = Phone()
        val reports = folder.newFolder("reports")
        val pdf = File(reports, "fundi-bora-report-2ff77920.pdf").apply { writeText("%PDF") }
        var ranOn: String? = null

        phone.deleted.clearPhone(
            alsoClear = {
                ranOn = Thread.currentThread().name
                reports.listFiles()?.forEach { it.delete() }
                phone.events += "reports cleared"
            },
        )

        assertFalse("the report PDF is left", pdf.exists())
        assertTrue("ran on $ranOn", ranOn.orEmpty().startsWith(CLEAR_THREAD))
        assertEquals(
            listOf("sync stopped", "cleared", "reports cleared", "tokens removed", "sync may run"),
            phone.events,
        )
    }

    @Test
    fun `row 76 - the app's own files still go when the container's clear fails`() = runBlocking {
        val phone = Phone(clearFails = true)
        var reportsCleared = false

        phone.deleted.clearPhone(alsoClear = { reportsCleared = true })

        assertTrue(reportsCleared)
        assertFalse(phone.signedIn)
        assertTrue(phone.owner.clearOwed())
    }

    @Test
    fun `row 76 - a server that does not confirm deletes nothing on the phone`() = runBlocking {
        // No connection, or an error: the settings screen shows today's message and the app
        // never reaches clearPhone. Nothing is noted as owed either.
        val phone = Phone(serverDeletes = false)
        val photos = phone.photograph()

        assertFalse(phone.deleted.deleteOnServer())

        assertEquals(setOf(A, B), phone.rows.toSet())
        assertTrue(photos.all { it.exists() })
        assertTrue(phone.signedIn)
        assertFalse(phone.owner.clearOwed())
        assertEquals(ACCOUNT, phone.owner.userId())
        // And the next start finds nothing to finish.
        assertFalse(phone.deleted.finishOwed())
        assertTrue(phone.signedIn)
    }

    @Test
    fun `row 76 - the clear is owed from the moment the server confirms`() = runBlocking {
        val phone = Phone()

        assertTrue(phone.deleted.deleteOnServer())

        // Before the clear has started: a process killed here still clears at its next start.
        assertTrue(phone.owner.clearOwed())
        assertEquals(setOf(A, B), phone.rows.toSet())
    }

    @Test
    fun `row 76 - a clear that fails stays owed, and the tokens still go`() = runBlocking {
        val phone = Phone(clearFails = true)
        phone.photograph()
        phone.deleted.deleteOnServer()

        phone.deleted.clearPhone()

        // Signed out of an account that no longer exists, with the clear left for the next
        // start and the next sign-in.
        assertFalse(phone.signedIn)
        assertTrue(phone.owner.clearOwed())
        assertEquals(ACCOUNT, phone.owner.userId())
    }

    @Test
    fun `row 76 - at the next start an owed clear signs the app out at once, then clears`() = runBlocking {
        // The last run was killed after the server confirmed: the tokens, the rows and the
        // photos are all still on the phone.
        val phone = Phone()
        val photos = phone.photograph()
        phone.owner.oweClear()

        assertTrue(phone.deleted.finishOwed())
        // On the caller's thread, before any screen is built, so the app opens signed out.
        assertFalse(phone.signedIn)
        // And the navigation is told, once, not to show the screens Android saved for the
        // deleted account.
        assertTrue(phone.deleted.takeLeftAtStart())
        assertFalse(phone.deleted.takeLeftAtStart())

        background.coroutineContext.job.children.toList().joinAll()
        assertTrue(phone.rows.isEmpty())
        assertTrue(photos.none { it.exists() })
        assertTrue("cleared on ${phone.clearedOn}", phone.clearedOn.orEmpty().startsWith(CLEAR_THREAD))
        assertFalse(phone.owner.clearOwed())
        assertNull(phone.owner.userId())
    }

    @Test
    fun `row 76 - a start with nothing owed keeps the sign-in and every assessment`() = runBlocking {
        // Every ordinary start, and every start after a sign-out.
        val phone = Phone()
        val photos = phone.photograph()

        assertFalse(phone.deleted.finishOwed())
        assertFalse("restored screens are the signed-in account's own", phone.deleted.takeLeftAtStart())

        background.coroutineContext.job.children.toList().joinAll()
        assertTrue(phone.signedIn)
        assertEquals(setOf(A, B), phone.rows.toSet())
        assertTrue(photos.all { it.exists() })
        assertTrue(phone.events.isEmpty())
    }

    // ---------------------------------------------------------------- harness

    /** The record as PrefsLocalAccountOwner keeps it, in memory. */
    private class MemoryOwner(@Volatile private var recorded: String?) : LocalAccountOwner {
        @Volatile private var owed = false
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
        const val CLEAR_THREAD = "container-background"
        const val ACCOUNT = "11111111-2222-3333-4444-555555555555"
        const val A = "2ff77920-3928-46e5-8a77-5e16c1e901c6"
        const val B = "3aa88931-4a39-47f6-9b88-6f27d2f012d7"
    }
}
