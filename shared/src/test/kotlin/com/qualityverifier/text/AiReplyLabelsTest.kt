package com.qualityverifier.text

import com.qualityverifier.domain.AiReportReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The words of the report control, its sheet, and the AI label (v0.7.4, release scope rows 102
 * and 103), as the build prompt's table gives them for Nathan to approve. Kiswahili written for
 * v0.7.4 and not yet reviewed by a Kiswahili speaker.
 */
class AiReplyLabelsTest {

    @Test
    fun `row 103 - the label says Written by AI, It can be wrong, in both languages`() {
        assertEquals("Written by AI. It can be wrong.", AiReplyLabels.ENGLISH.aiLabel)
        assertEquals("Imeandikwa na AI. Inaweza kukosea.", AiReplyLabels.SWAHILI.aiLabel)
    }

    @Test
    fun `row 102 - the control and its sheet use the words decided`() {
        val en = AiReplyLabels.ENGLISH
        assertEquals("Report a problem", en.reportProblem)
        assertEquals("Report a problem with this reply", en.reportProblemTalkBack)
        assertEquals("Report a problem", en.sheetTitle)
        assertEquals(
            listOf("Offensive or harmful", "Wrong or misleading", "Something else"),
            AiReportReason.entries.map(en::reason),
        )
        assertEquals("Add a note (optional)", en.noteField)
        assertEquals("Send", en.send)
        assertEquals("Choose a reason", en.chooseReason)
        assertEquals("Thank you. DIL will review it.", en.thanks)
        assertEquals("Saved. It will be sent when you are back online.", en.savedOffline)
        assertEquals("Reported", en.reported)
        assertEquals("Could not send. Try again.", en.couldNotSend)
    }

    @Test
    fun `row 102 - every string has a Kiswahili wording of its own`() {
        val en = AiReplyLabels.ENGLISH
        val sw = AiReplyLabels.SWAHILI
        val pairs = listOf(
            en.aiLabel to sw.aiLabel, en.reportProblem to sw.reportProblem,
            en.reportProblemTalkBack to sw.reportProblemTalkBack, en.sheetTitle to sw.sheetTitle,
            en.reasonOffensive to sw.reasonOffensive, en.reasonWrong to sw.reasonWrong, en.reasonOther to sw.reasonOther,
            en.noteField to sw.noteField, en.send to sw.send, en.chooseReason to sw.chooseReason,
            en.thanks to sw.thanks, en.savedOffline to sw.savedOffline, en.reported to sw.reported,
            en.couldNotSend to sw.couldNotSend,
        )
        pairs.forEach { (english, kiswahili) ->
            assertTrue(english, kiswahili.isNotBlank())
            assertNotEquals(english, kiswahili)
        }
        // "Send" and "Try again" in the words the apps already use.
        assertEquals(KaguaScreenLabels.SWAHILI.send, sw.send)
        assertTrue(sw.couldNotSend.endsWith(KaguaScreenLabels.SWAHILI.tryAgain + "."))
        assertEquals(sw, AiReplyLabels.forLanguage("sw"))
        assertEquals(en, AiReplyLabels.forLanguage("en"))
        assertEquals(en, AiReplyLabels.forLanguage(null))
    }

    @Test
    fun `row 103 - the label reads a verdict's language as the report's headings do`() {
        // The model fills in a verdict's language and may write the language's name; the
        // label must follow the headings beside it (ReportLabels.forLanguage).
        listOf("sw", "sw-KE", "swa", "Swahili", "Kiswahili", " kiswahili ").forEach { code ->
            assertEquals(code, AiReplyLabels.SWAHILI, AiReplyLabels.forLanguage(code))
            assertEquals(code, "sw", ReportLabels.forLanguage(code).code)
        }
        listOf("en", "en-KE", "English", "", "French", null).forEach { code ->
            assertEquals(code.toString(), AiReplyLabels.ENGLISH, AiReplyLabels.forLanguage(code))
        }
    }
}
