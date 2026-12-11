package com.qualityverifier.fundi.assess

import com.qualityverifier.fundi.ui.assess.AssessBack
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
 * The name and what a tap does are plain functions and are tested as such. That the bar is
 * drawn on the conversation, and that its Back is the phone's own, are Compose and Android,
 * which a JVM test cannot run: those are pinned as ReportFilesTest pins the manifest, by the
 * lines that do them, and checked on the emulator.
 */
class AssessBackTest {

    private val words = FundiScreenLabels.ENGLISH

    private val nav = File("src/main/java/com/qualityverifier/fundi/ui/FundiNav.kt").readText()

    /** A route's pattern as FundiNav's Routes writes it, read from there so the two cannot drift. */
    private fun route(name: String): String =
        requireNotNull(Regex("""const val $name\s*=\s*"([^"]+)"""").find(nav)) { "no route $name in FundiNav" }.groupValues[1]

    // ------------------------------------------------------------------ the name

    @Test
    fun `row 80 - Back on an assessment names the piece whose page it returns to`() {
        // New piece, and "Re-assess" on a piece's page: the assessment sits on that page.
        assertEquals("Daybed", backLabelFor(route("PIECE"), words, name = "Daybed"))
        // A piece with no assessment yet has an empty page, which itself goes on to Home.
        assertEquals("Home", backLabelFor(route("PIECE"), words, name = null))
    }

    @Test
    fun `row 80 - Back on a final assessment opened from Send report names Send report`() {
        // The assessment a customer report needs (row 27): the phone's Back returns to the
        // Send report screen, so the bar must not say "Home".
        assertEquals("Send report", backLabelFor(route("SEND_REPORT"), words))
    }

    @Test
    fun `row 80 - Back on an assessment opened from Home names Home`() {
        assertEquals("Home", backLabelFor(route("HOME"), words))
        // Nothing under it that the app can name: Home, where the phone's Back ends up.
        assertEquals("Home", backLabelFor(null, words))
    }

    @Test
    fun `the other screens' Back names are as they were`() {
        assertEquals("My workers", backLabelFor(route("WORKERS"), words))
        assertEquals("Studios I work for", backLabelFor(route("STUDIOS"), words))
        assertEquals("All my pieces", backLabelFor(route("ALL_PIECES"), words))
        assertEquals("New piece", backLabelFor(route("NEW_PIECE"), words))
        assertEquals("Kamau", backLabelFor(route("WORKER_PAGE"), words, name = "Kamau"))
        assertEquals("My workers", backLabelFor(route("WORKER_PAGE"), words, name = null))
    }

    // ------------------------------------------------------------------ the tap

    @Test
    fun `row 80 - a tap on the bar is the phone's own Back`() {
        var keyboardClosed = 0
        var phoneBack = 0

        AssessBack.tap(keyboardOpen = false, closeKeyboard = { keyboardClosed++ }, phoneBack = { phoneBack++ })

        assertEquals(1, phoneBack)
        assertEquals(0, keyboardClosed)
    }

    @Test
    fun `row 80 - with the keyboard open, a tap closes the keyboard and keeps the words being typed`() {
        // As the phone's Back does: the first Back closes the keyboard and leaves nothing.
        var keyboardClosed = 0
        var phoneBack = 0

        AssessBack.tap(keyboardOpen = true, closeKeyboard = { keyboardClosed++ }, phoneBack = { phoneBack++ })

        assertEquals(1, keyboardClosed)
        assertEquals("the assessment was left with a reply half typed", 0, phoneBack)
    }

    // ------------------------------------------------------------------ the wiring, by its lines

    private val bar = File("src/main/java/com/qualityverifier/fundi/ui/assess/AssessBack.kt").readText()
    private val screen = File("src/main/java/com/qualityverifier/fundi/ui/assess/AssessScreen.kt").readText()

    /** Code only: comments say "navigation" and "the camera" without doing either. */
    private fun code(source: String): String =
        source.lines().filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("/**") || it.trimStart().startsWith("//") }
            .joinToString("\n")

    @Test
    fun `row 80 - the bar's Back is sent through the phone's back dispatcher, not a navigation of its own`() {
        val code = code(bar)
        assertTrue(Regex("""LocalOnBackPressedDispatcherOwner\.current\?\.onBackPressedDispatcher""").containsMatchIn(code))
        assertTrue(Regex("""\?\.onBackPressed\(\)""").containsMatchIn(code))
        // It holds no navigation controller and pops nothing itself.
        assertFalse(code.contains("navController"))
        assertFalse(code.contains("popBackStack"))
    }

    @Test
    fun `row 80 - the bar is on the conversation, above the language switch, and the route gives it its name`() {
        assertTrue("the screen has no conversation", screen.contains("private fun Conversation("))
        val conversation = code(screen.substringAfter("private fun Conversation("))
        val barAt = conversation.indexOf("AssessBackBar(")
        val switchAt = conversation.indexOf("LanguageSwitch(")
        assertTrue("no Back bar on the conversation", barAt >= 0)
        assertTrue("the Back bar is not above the language switch", switchAt >= 0 && barAt < switchAt)

        assertTrue(
            "the route gives the bar no name",
            Regex("""AssessScreen\([\s\S]*?backLabel\s*=\s*backLabel\(\s*navController,\s*entry""").containsMatchIn(nav),
        )
    }

    @Test
    fun `row 80 - the camera, the tests and the intake draw no Back bar over their own controls`() {
        // Those stages are drawn by AssessScreen itself, before the conversation: they have
        // Close, Back and Cancel of their own, and no bar.
        val stages = code(screen.substringBefore("private fun Conversation("))
        assertFalse(stages.contains("AssessBackBar("))
    }
}
