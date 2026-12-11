package com.qualityverifier.fundi.home

import com.qualityverifier.data.sync.FirstDownload
import com.qualityverifier.data.sync.SyncStatus
import com.qualityverifier.data.sync.SyncStep
import com.qualityverifier.fundi.ui.home.OfflineBox
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Fundi Bora's Home says that pieces are still downloading after a person signs in (v0.7.2,
 * release scope row 81): "Getting your pieces. More may appear."
 *
 * The record behind the line is tested in `:core` (FirstDownloadTest), against the real sync.
 * Here: when Home shows the line, beside its red box; and, by the lines that do it, that Home
 * draws it above "My pieces" from the view model's flag (Compose, so not run here, and
 * checked on the emulator).
 */
class StillGettingPiecesTest {

    private val reached = SyncStatus(lastSucceededAt = 1_000L)
    private val unreachable = SyncStatus(failedAt = 2_000L, failed = listOf(SyncStep.PULL))

    @Test
    fun `row 81 - the line shows from a sign-in until the first download has finished`() {
        // Signed in, the first sync running, or about to.
        assertTrue(FirstDownload.shows(pending = true, status = SyncStatus(), syncing = true))
        assertTrue(FirstDownload.shows(pending = true, status = SyncStatus(), syncing = false))
        // That sync has finished.
        assertFalse(FirstDownload.shows(pending = false, status = reached, syncing = false))
    }

    @Test
    fun `row 81 - an ordinary sync shows no line`() {
        assertFalse(FirstDownload.shows(pending = false, status = reached, syncing = true))
        assertFalse(FirstDownload.shows(pending = false, status = SyncStatus(), syncing = true))
    }

    @Test
    fun `row 81 - a failed sync shows the red box and not the line, and Try again brings the line back`() {
        assertTrue(OfflineBox.shows(unreachable, syncing = false))
        assertFalse(FirstDownload.shows(pending = true, status = unreachable, syncing = false))
        // The retry is running: the box steps aside, as before, and the line says why.
        assertFalse(OfflineBox.shows(unreachable, syncing = true))
        assertTrue(FirstDownload.shows(pending = true, status = unreachable, syncing = true))
    }

    @Test
    fun `row 81 - the line and the red box never show together`() {
        for (pending in listOf(true, false)) for (syncing in listOf(true, false)) for (status in listOf(SyncStatus(), reached, unreachable)) {
            assertFalse(OfflineBox.shows(status, syncing) && FirstDownload.shows(pending, status, syncing))
        }
    }

    // ------------------------------------------------------------------ the wiring, by its lines

    private val home = File("src/main/java/com/qualityverifier/fundi/ui/home/HomeScreen.kt").readText()
    private val model = File("src/main/java/com/qualityverifier/fundi/ui/home/PiecesViewModel.kt").readText()

    @Test
    fun `row 81 - Home draws the line above My pieces, from the view model's flag`() {
        val line = home.indexOf("StillGettingLine(words.gettingPieces)")
        val list = home.indexOf("RowCard(heading = words.myPieces")
        assertTrue("Home draws no line", line >= 0)
        assertTrue("the line is not above the list", line < list)
        assertTrue(home.contains("val gettingPieces by model.gettingPieces.collectAsState()"))
        assertTrue(Regex("""if \(gettingPieces\) \{\s*item \{ StillGettingLine\(""").containsMatchIn(home))
    }

    @Test
    fun `row 81 - the view model's flag is the record, the sync's status and its own running sync`() {
        assertTrue(
            Regex("""combine\(sync\.firstDownloadPending, sync\.status, _syncing\)[^}]*FirstDownload\.shows\(pending, status, running\)""")
                .containsMatchIn(model),
        )
    }
}
