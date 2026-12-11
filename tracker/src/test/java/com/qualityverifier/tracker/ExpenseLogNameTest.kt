package com.qualityverifier.tracker

import com.qualityverifier.text.TrackerConsentText
import com.qualityverifier.text.TrackerLabels
import com.qualityverifier.tracker.ui.terms.PESALOG_TERMS_LABELS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * PesaLog is renamed ExpenseLog (v0.7.2, release scope row 82): the Kenyan business registrar
 * refuses "PESA" in a business name. Everything a person reads says ExpenseLog; everything a
 * program reads (the application id, the module, the database and settings files, the consent
 * kinds, the routes) keeps its name, so an installed copy updates in place.
 */
class ExpenseLogNameTest {

    private val labels = TrackerLabels.english(APP_NAME)

    @Test
    fun `row 82 - no screen text names PesaLog`() {
        val screens = mapOf(
            "the screens' labels" to labels.toString(),
            "the terms screen's labels" to PESALOG_TERMS_LABELS.toString(),
            "the reading question" to TrackerConsentText.READ,
            "the sending question" to TrackerConsentText.SEND,
            "the current terms" to File("../terms/tracker/${TrackerConsentText.TERMS_VERSION}/en.md").readText(),
        )
        screens.forEach { (what, text) -> assertFalse("$what name PesaLog", text.contains("pesalog", ignoreCase = true)) }
        assertTrue(labels.toString().contains("ExpenseLog"))
        assertEquals("ExpenseLog: terms and privacy", PESALOG_TERMS_LABELS.title)
        assertEquals("Please read and agree to these terms to use ExpenseLog.", PESALOG_TERMS_LABELS.headingReturning)
    }

    @Test
    fun `row 82 - the app's name comes from one place`() {
        assertEquals("ExpenseLog", APP_NAME)
        assertEquals(APP_NAME, BuildConfig.DISPLAY_NAME)

        // The build file sets it once, and the launcher label and every screen read it from there.
        val build = File("build.gradle.kts").readText()
        assertTrue(build.contains("val displayName = \"ExpenseLog\""))
        assertTrue(build.contains("resValue(\"string\", \"app_name\", displayName)"))
        assertTrue(build.contains("\"DISPLAY_NAME\", \"\\\"\$displayName\\\"\""))
        val manifest = File("src/main/AndroidManifest.xml").readText()
        // The launcher and Android's notification-access list.
        assertEquals(2, Regex("""android:label="@string/app_name"""").findAll(manifest).count())
        assertFalse("a label spelled out in the manifest", Regex("""android:label="[^@]""").containsMatchIn(manifest))

        // No code spells either name in a string, so no screen can drift from the build file.
        // Except the listener's log tag, which only a program reads.
        val spelled = Regex(""""[^"]*(ExpenseLog|PesaLog)[^"]*"""")
        File("src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            file.readLines()
                .filterNot { it.trimStart().let { line -> line.startsWith("//") || line.startsWith("*") || line.startsWith("/*") } }
                .filterNot { it.contains("const val TAG = \"PesaLogListener\"") }
                .forEach { line -> assertFalse("${file.name} spells the name: $line", spelled.containsMatchIn(line)) }
        }
    }

    @Test
    fun `row 82 - what a program reads keeps its name`() {
        assertEquals("com.qualityverifier.tracker", BuildConfig.APPLICATION_ID)
        assertEquals("tracker_read", TrackerConsentText.READ_KIND)
        assertEquals("tracker_send", TrackerConsentText.SEND_KIND)
        assertEquals("tracker_terms", TrackerConsentText.TERMS_KIND)
        assertEquals("pesalog.db", com.qualityverifier.tracker.data.TrackerDatabase.NAME)
    }
}
