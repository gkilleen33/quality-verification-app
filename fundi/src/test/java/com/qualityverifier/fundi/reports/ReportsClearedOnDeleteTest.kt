package com.qualityverifier.fundi.reports

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Deleting a Fundi Bora account empties the report folder (v0.7.2, release scope row 76).
 *
 * The clear itself is tested in `:core` (DeletedAccountClearTest), which cannot see
 * [ReportFiles]; the one line that hands it the report folder is in this app's navigation,
 * which is Compose and Android and so beyond a JVM test. What is pinned here, as
 * ReportFilesTest pins the manifest, is that the line is there and in order: a change to
 * FundiNav that drops it would otherwise pass every test and leave a customer's PDF on the
 * phone of an account that no longer exists.
 */
class ReportsClearedOnDeleteTest {

    private val nav = File("src/main/java/com/qualityverifier/fundi/ui/FundiNav.kt").readText()

    /** The effect that runs once the server has deleted the account, up to where it leaves. */
    private val onDeleted = nav.substringAfter("LaunchedEffect(deletedAccount)").substringBefore("deletedAccount = false")

    @Test
    fun `row 76 - Fundi Bora's navigation hands the report folder to the clear`() {
        assertTrue(
            "the report PDFs are not cleared when the account is deleted:\n$onDeleted",
            Regex("""clearAfterAccountDeleted\(\s*alsoClear\s*=\s*\{\s*ReportFiles\.clear\(""").containsMatchIn(onDeleted),
        )
    }

    @Test
    fun `row 76 - the clear comes before the screens leave for sign-in`() {
        val clear = onDeleted.indexOf("clearAfterAccountDeleted(")
        val leave = onDeleted.indexOf("leave(false)")
        assertTrue("no clear before leaving:\n$onDeleted", clear in 0 until leave)
    }
}
