package com.qualityverifier.fundi.assess

import com.qualityverifier.fundi.ui.backLabelFor
import com.qualityverifier.text.FundiScreenLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Fundi Bora's assessment screen has a Back button that names where it goes (v0.7.2, release
 * scope row 80).
 *
 * The name is a plain function and is tested as one. That the bar is drawn on the
 * conversation, and that its tap is the phone's own Back, are Compose and Android, which a
 * JVM test cannot run: those are pinned as ReportFilesTest pins the manifest, by the lines
 * that do them, and checked on the emulator.
 */
class AssessBackTest {

    private val words = FundiScreenLabels.ENGLISH

    // The patterns of the screens an assessment is opened from, as FundiNav's routes write them.
    private val piecePage = "piece/{pieceId}?worker={worker}"
    private val sendReport = "pieces/{pieceId}/report?itemType={itemType}&theirs={theirs}&label={label}"

    @Test
    fun `row 80 - Back on an assessment names the piece whose page it returns to`() {
        // New piece, and "Assess again" on a piece's page: the assessment sits on that page.
        assertEquals("Daybed", backLabelFor(piecePage, words, name = "Daybed"))
        // Before the piece's name has been read, the label is the app's first screen.
        assertEquals("Home", backLabelFor(piecePage, words, name = null))
    }

    @Test
    fun `row 80 - Back on a final assessment opened from Send report names Send report`() {
        // The assessment a customer report needs (row 27): the phone's Back returns to the
        // Send report screen, so the bar must not say "Home".
        assertEquals("Send report", backLabelFor(sendReport, words))
    }

    @Test
    fun `row 80 - Back on an assessment opened from Home names Home`() {
        assertEquals("Home", backLabelFor("home", words))
        // Nothing under it that the app can name: Home, where the phone's Back ends up.
        assertEquals("Home", backLabelFor(null, words))
    }

    @Test
    fun `the other screens' Back names are as they were`() {
        assertEquals("My workers", backLabelFor("workers", words))
        assertEquals("Studios I work for", backLabelFor("studios", words))
        assertEquals("All my pieces", backLabelFor("pieces/all", words))
        assertEquals("New piece", backLabelFor("pieces/new", words))
        assertEquals("Kamau", backLabelFor("workers/{workerId}", words, name = "Kamau"))
        assertEquals("My workers", backLabelFor("workers/{workerId}", words, name = null))
    }

    // ------------------------------------------------------------------ the wiring, by its lines

    private val bar = File("src/main/java/com/qualityverifier/fundi/ui/assess/AssessBack.kt").readText()
    private val screen = File("src/main/java/com/qualityverifier/fundi/ui/assess/AssessScreen.kt").readText()
    private val nav = File("src/main/java/com/qualityverifier/fundi/ui/FundiNav.kt").readText()

    @Test
    fun `row 80 - the bar's tap is the phone's own Back, not a navigation of its own`() {
        assertTrue(bar.contains("LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher"))
        assertTrue(bar.contains("onBack = { phoneBack?.onBackPressed() }"))
        // It holds no navigation controller and pops nothing itself.
        val code = bar.lines().filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("/**") }.joinToString("\n")
        assertFalse(code.contains("navController"))
        assertFalse(code.contains("popBackStack"))
    }

    @Test
    fun `row 80 - the bar is the first thing on the conversation, and the route gives it its name`() {
        val conversation = screen.substringAfter("private fun Conversation(")
        val column = conversation.substringAfter("Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {")
        val barAt = column.indexOf("AssessBackBar(")
        val switchAt = column.indexOf("LanguageSwitch(")
        assertTrue("no Back bar on the conversation", barAt >= 0)
        assertTrue("the Back bar is not above the language switch", barAt < switchAt)

        val route = nav.substringAfter("AssessScreen(").substringBefore("onSendReport = {")
        assertTrue("the route gives the bar no name", route.contains("backLabel = backLabel(navController, entry)"))
    }

    @Test
    fun `row 80 - the camera, the tests and the intake draw no Back bar over their own controls`() {
        // One bar, in the conversation: those stages have Close, Back and Cancel of their own.
        assertEquals(1, Regex("""AssessBackBar\(""").findAll(screen).count())
    }
}
