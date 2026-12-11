package com.qualityverifier.ui

import com.qualityverifier.data.sync.FirstDownload
import com.qualityverifier.data.sync.SyncStatus
import com.qualityverifier.data.sync.SyncStep
import com.qualityverifier.ui.home.HomeOffline
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Kagua says that reports are still downloading after a person signs in (v0.7.2, release
 * scope row 81): "Getting your reports. More may appear."
 *
 * Kagua's Home has no list of reports; they are on My reports. So the line is in both places:
 * on Home, where the red "can't reach the server" box shows, and above the list on My
 * reports, where the reports arrive. The record behind it is tested in `:core`
 * (FirstDownloadTest). Here: when the line shows beside the red box, and, by the lines that
 * do it, that the two screens draw it (Compose, so not run here, and checked on the emulator).
 */
class StillGettingReportsTest {

    private val unreachable = SyncStatus(failedAt = 2_000L, failed = listOf(SyncStep.PULL))

    @Test
    fun `row 81 - the line shows from a sign-in until the first download has finished, and on no other sync`() {
        assertTrue(FirstDownload.shows(pending = true, status = SyncStatus(), syncing = true))
        assertFalse(FirstDownload.shows(pending = false, status = SyncStatus(lastSucceededAt = 1_000L), syncing = false))
        assertFalse(FirstDownload.shows(pending = false, status = SyncStatus(), syncing = true))
    }

    @Test
    fun `row 81 - a failed sync shows Kagua's red box and not the line`() {
        assertTrue(HomeOffline.shows(unreachable, syncing = false))
        assertFalse(FirstDownload.shows(pending = true, status = unreachable, syncing = false))
        assertTrue(FirstDownload.shows(pending = true, status = unreachable, syncing = true))
    }

    // ------------------------------------------------------------------ the wiring, by its lines

    private val home = File("src/main/java/com/qualityverifier/ui/home/HomeScreen.kt").readText()
    private val homeModel = File("src/main/java/com/qualityverifier/ui/home/HomeViewModel.kt").readText()
    private val reports = File("src/main/java/com/qualityverifier/ui/reports/ReportsScreen.kt").readText()
    private val reportsModel = File("src/main/java/com/qualityverifier/ui/reports/ReportsViewModel.kt").readText()

    @Test
    fun `row 81 - Home draws the line under its red box, above the question`() {
        val box = home.indexOf("StatusBox(StatusKind.FAILURE")
        val line = home.indexOf("StillGettingLine(words.gettingReports)")
        val question = home.indexOf("Text(words.homeQuestion")
        assertTrue("Home draws no line", line >= 0)
        assertTrue(box < line && line < question)
    }

    @Test
    fun `row 81 - My reports draws the line above the list, and above the empty card`() {
        val empty = reports.substringAfter("if (sessions.isEmpty()) {").substringBefore("} else {")
        val listed = reports.substringAfter("} else {")
        assertTrue(empty.indexOf("StillGettingLine(words.gettingReports)") in 0 until empty.indexOf("RowCard(hint = words.reportsEmpty)"))
        assertTrue(listed.indexOf("StillGettingLine(words.gettingReports)") in 0 until listed.indexOf("RowCard {"))
    }

    @Test
    fun `row 81 - a shop's tablet never shows the line, and both screens read the record`() {
        // The tablet downloads no reports (row 12), so nothing would ever end its line.
        assertTrue(homeModel.contains("!shopMode && FirstDownload.shows(pending, status, running)"))
        assertTrue(homeModel.contains("combine(sync.firstDownloadPending, sync.status, syncing)"))
        assertTrue(reportsModel.contains("combine(sync.firstDownloadPending, sync.status, _syncing)"))
    }
}
