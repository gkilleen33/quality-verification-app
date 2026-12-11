package com.qualityverifier.server

import com.qualityverifier.domain.Audience
import com.qualityverifier.server.terms.TermsApp
import com.qualityverifier.server.terms.TermsLanguage
import com.qualityverifier.server.terms.TermsTexts
import com.qualityverifier.text.TermsDocument
import com.qualityverifier.text.TermsIndexEntry
import com.qualityverifier.text.TrackerConsentText
import com.qualityverifier.text.sha256Hex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The published terms texts in the repository's `terms/` folder.
 *
 * Every agreement records the SHA-256 of the file shown, and `terms/index.txt` pins each
 * file's hash. Editing a published file fails here, before it can reach a phone: a change
 * to the words is a new version.
 */
class TermsTextTest {

    private val folder = File("../terms")

    private val index: List<TermsIndexEntry> by lazy {
        val file = File(folder, "index.txt")
        assertTrue("expected the terms index at ${file.absolutePath}; the module root moved?", file.exists())
        TermsIndexEntry.parseIndex(file.readText())
    }

    @Test
    fun `every listed file exists and matches its pinned hash`() {
        assertTrue("the index lists no texts", index.isNotEmpty())
        index.forEach { entry ->
            val file = File(folder, entry.path)
            assertTrue("terms/${entry.path} is listed but missing", file.exists())
            assertEquals(
                "terms/${entry.path} differs from its pinned hash. A published text never " +
                    "changes; publish a new version instead",
                entry.sha256,
                sha256Hex(file.readBytes()),
            )
        }
    }

    @Test
    fun `every file in the folder is listed`() {
        val listed = index.map { it.path }.toSet()
        val present = folder.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".md") }
            .map { it.relativeTo(folder).invariantSeparatorsPath }
            .toSet()
        assertEquals("a text in terms/ that the index does not list is never served", listed, present)
    }

    @Test
    fun `every listed file parses, and a file in another language carries its own labels`() {
        index.forEach { entry ->
            val doc = TermsDocument.parse(File(folder, entry.path).readText())
            assertTrue("terms/${entry.path} has no body", doc.blocks.isNotEmpty())
            if (entry.language != TermsLanguage.ENGLISH.id) {
                // English labels are the app's own; any other language must bring its own,
                // or its screen would show English boxes under a translated text.
                assertNotNull("terms/${entry.path} has no terms_label", doc.termsLabel)
                assertNotNull("terms/${entry.path} has no transfer_label", doc.transferLabel)
            }
        }
    }

    @Test
    fun `the English text is sections 1 to 15 and nothing after`() {
        val text = File(folder, "fundi/2026-11/en.md").readText()
        assertTrue(text.startsWith("# Fundi Bora: Terms of Use and Privacy Notice\n"))
        assertTrue(text.contains("\nVersion: 2026-11\n"))
        (1..15).forEach { section ->
            assertTrue("section $section is missing", Regex("""(?m)^## $section\. """).containsMatchIn(text))
        }
        assertTrue("the drafting note after the final rule was copied", !text.contains("Checkboxes below the text"))
        assertTrue("the checkbox labels belong to the app, not the text", !text.contains("- [ ]"))
    }

    @Test
    fun `ExpenseLog's English text is sections 1 to 14, at the version the tracker routes require`() {
        val version = TrackerConsentText.TERMS_VERSION
        val text = File(folder, "${TermsApp.TRACKER.id}/$version/en.md").readText()
        // Called PesaLog until 2026-12-11 (row 82).
        assertTrue(text.startsWith("# ExpenseLog: Terms of Use and Privacy Notice\n"))
        assertTrue(text.contains("\nVersion: $version\n"))
        (1..14).forEach { section ->
            assertTrue("section $section is missing", Regex("""(?m)^## $section\. """).containsMatchIn(text))
        }
        assertTrue("PesaLog's text has no section 15", !Regex("""(?m)^## 15\. """).containsMatchIn(text))
        assertTrue(index.any { it.app == TermsApp.TRACKER.id && it.version == version && it.language == "en" })
    }

    /**
     * Row 33: PesaLog's terms carry, in their lists of what is kept and what is sent, the two
     * sentences the questions carry (TrackerConsentText), and the earlier text stays listed for
     * the agreements already made to it.
     */
    @Test
    fun `row 33 - PesaLog's current terms say what the questions say, and never call the codes encrypted`() {
        val text = File(folder, "${TermsApp.TRACKER.id}/${TrackerConsentText.TERMS_VERSION}/en.md").readText()
        val kept = text.substringAfter("**Kept on your phone").substringBefore("**Sent to")
        val sent = text.substringAfter("**Sent to DIL's server").substringBefore("## 6.")
        // The app's name in them is ExpenseLog from 2026-12-11 (row 82).
        assertTrue(
            kept.contains(
                "ExpenseLog keeps the name and number only to show you who each payment was with, so you can " +
                    "follow how your business is doing",
            ),
        )
        assertTrue(
            sent.contains(
                "ExpenseLog sends the other person's name or number to the server so that the server can replace " +
                    "them with secure codes, made from the name, the number, and part of the number. The server " +
                    "never stores the real name or phone number",
            ),
        )
        assertTrue("the codes are called encrypted", !(kept + sent).contains("encrypt", ignoreCase = true))
        assertTrue(index.any { it.app == TermsApp.TRACKER.id && it.version == "2026-11" })
    }

    // ------------------------------------------------------------ rows 84 and 85: 2026-12-11

    private val currentTracker: String
        get() = File(folder, "${TermsApp.TRACKER.id}/${TrackerConsentText.TERMS_VERSION}/en.md").readText()

    /** The six notes to the drafter that 2026-11 and 2026-11-24 carried in their text. */
    private val draftingNotes = listOf(
        "[study title; IRB protocol number]",
        "[Whether declining or stopping affects participation in the study or use of Fundi Bora.]",
        "[Whether records with names removed will be shared with other researchers or a data archive.]",
        "[Any effect on study payments.]",
        "[retention period after the study ends]",
        "[IRB contact for questions about your rights as a research participant.]",
    )

    @Test
    fun `row 84 - ExpenseLog's terms hold no bracket`() {
        val text = currentTracker
        assertTrue("the current terms hold a [", '[' !in text)
        assertTrue("the current terms hold a ]", ']' !in text)
        // Nothing in their place (Nathan, 11 December 2026): each sentence ends where its note began.
        listOf(
            "an academic research study of furniture businesses in Kenya. ExpenseLog exists",
            "Using ExpenseLog is voluntary.\n",
            "DIL shares information with others only when the law requires it.\n",
            "None of these choices costs you anything.\n",
            "DIL keeps your records on the server until you delete them.\n",
            "(www.odpc.go.ke).\n",
        ).forEach { assertTrue("the current terms lack '$it'", text.contains(it)) }
        // The published 2026-11-24 text, which agreements were made to, keeps them.
        val published = File(folder, "${TermsApp.TRACKER.id}/2026-11-24/en.md").readText()
        draftingNotes.forEach { assertTrue("2026-11-24 lost '$it'", published.contains(it)) }
    }

    @Test
    fun `row 85 - ExpenseLog's terms say the records improve the app`() {
        val text = currentTracker
        assertTrue(text.contains("to improve ExpenseLog"))
        assertTrue(text.contains("to improve the app's functionality"))
        assertTrue("the current terms say research only", !text.contains("research only"))
        // Sections 1, 6 and 7, word for word as Nathan approved them on 11 December 2026.
        val section1 = text.substringAfter("## 1. ").substringBefore("## 2. ")
        val section6 = text.substringAfter("## 6. ").substringBefore("## 7. ")
        val section7 = text.substringAfter("## 7. ").substringBefore("## 8. ")
        assertTrue(section1.contains("DIL uses those payment records for the research and to improve ExpenseLog."))
        assertTrue(section6.contains("DIL uses the information to improve the app's functionality and for academic research:"))
        assertTrue(
            section7.contains(
                "**DIL staff** are bound by confidentiality and use your records to improve the app's " +
                    "functionality and for the research in section 6.",
            ),
        )
    }

    @Test
    fun `row 84 - the current terms are published, at the hash computed when they were approved`() {
        val version = TrackerConsentText.TERMS_VERSION
        assertEquals("2026-12-11", version)
        val entry = index.single { it.app == TermsApp.TRACKER.id && it.version == version && it.language == "en" }
        // From the 2026-11-24 bytes by the approved replacements (11 December 2026).
        assertEquals("8caf3e7ef74d3231ad7d7ec98f5cbc4c4685b89a2848f0c1a2daa3169a6f5ae5", entry.sha256)
        assertEquals(entry.sha256, sha256Hex(File(folder, entry.path).readBytes()))
        // The two earlier texts stay listed, at the hashes their agreements recorded.
        assertEquals(
            "e1e03456d0896c41d5c86474d333c69c25d13bb1a045c8d29d1d0b9d15847bb3",
            index.single { it.app == TermsApp.TRACKER.id && it.version == "2026-11" }.sha256,
        )
        assertEquals(
            "bd63f32ccfefc3abdd9dcb65172d32ec95d08142d21af2f3d61519fe7e64ef44",
            index.single { it.app == TermsApp.TRACKER.id && it.version == "2026-11-24" }.sha256,
        )
    }

    @Test
    fun `every app named in the index is one the server knows`() {
        index.forEach { assertNotNull("unknown app ${it.app}", TermsApp.fromId(it.app)) }
    }

    @Test
    fun `the terms version V27 seeds has an English text`() {
        val seeded = Regex("""\('fundi',\s*'terms_version',\s*'([^']+)'\)""")
            .find(File("db/migrations/V27__app_settings.sql").readText())
            ?.groupValues?.get(1)
        assertNotNull("V27 seeds no terms_version for fundi", seeded)
        assertTrue(
            "V27 seeds terms_version $seeded, which has no English text",
            index.any { it.app == Audience.FUNDI.id && it.version == seeded && it.language == "en" },
        )
    }

    @Test
    fun `the server reads the folder as the jar holds it`() {
        val texts = TermsTexts.fromIndex(File(folder, "index.txt").readText()) { path ->
            File(folder, path).takeIf { it.exists() }?.readBytes()
        }
        assertNotNull(texts.file(Audience.FUNDI, "2026-11", TermsLanguage.ENGLISH))
        assertNotNull(texts.file(TermsApp.TRACKER, TrackerConsentText.TERMS_VERSION, TermsLanguage.ENGLISH))
    }

    @Test
    fun `a file that differs from its pinned hash stops the server`() {
        assertThrows(IllegalStateException::class.java) {
            TermsTexts.fromIndex("fundi 2026-11 en ${"0".repeat(64)}") { "changed".toByteArray() }
        }
    }

    @Test
    fun `a listed file that is missing stops the server`() {
        assertThrows(IllegalStateException::class.java) {
            TermsTexts.fromIndex("fundi 2026-11 en ${"0".repeat(64)}") { null }
        }
    }
}
