package com.qualityverifier.ui.aireports

import com.qualityverifier.data.aireports.AiReportResult
import com.qualityverifier.domain.AiReportReason
import com.qualityverifier.text.AiReplyLabels
import com.qualityverifier.ui.parts.ButtonState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules the report control and sheet hold (v0.7.4, release scope row 102). */
class AiReplyPartsTest {

    private val en = AiReplyLabels.ENGLISH

    @Test
    fun `row 102 - Send stays disabled until a reason is chosen`() {
        val opened = ReportSheetState()
        assertEquals(ButtonState("Choose a reason"), opened.sendButton(en))
        assertFalse(opened.sendButton(en).enabled)
        // A note alone does not enable it.
        assertFalse(opened.withNote("The glue advice is wrong.").sendButton(en).enabled)

        val chosen = opened.choose(AiReportReason.WRONG)
        assertTrue(chosen.sendButton(en).enabled)
        assertNull(chosen.sendButton(en).reason)

        // Greyed with no line while it sends, so one tap sends one report.
        val sending = chosen.sending()
        assertFalse(sending.sendButton(en).enabled)
        assertEquals("", sending.sendButton(en).reason)
        // The reason cannot change under a report on its way.
        assertEquals(AiReportReason.WRONG, sending.choose(AiReportReason.OTHER).reason)
        // In Kiswahili too.
        assertEquals(ButtonState("Chagua sababu"), ReportSheetState().sendButton(AiReplyLabels.SWAHILI))
    }

    @Test
    fun `row 102 - a reply already reported shows Reported`() {
        val reported = ReportControlState.of(reported = true, en)
        assertEquals("Reported", reported.text)
        assertFalse("a reported reply opens no sheet", reported.enabled)

        val fresh = ReportControlState.of(reported = false, en)
        assertEquals("Report a problem", fresh.text)
        assertEquals("Report a problem with this reply", fresh.talkBack)
        assertTrue(fresh.enabled)

        assertEquals("Imeripotiwa", ReportControlState.of(reported = true, AiReplyLabels.SWAHILI).text)
    }

    @Test
    fun `row 102 - the sheet shows what became of the report, and a failure keeps the form`() {
        val chosen = ReportSheetState(reason = AiReportReason.OFFENSIVE).sending()

        val sent = chosen.after(AiReportResult.SENT)
        assertFalse(sent.showsForm)
        assertEquals("Thank you. DIL will review it.", sent.statusLine(en))

        val saved = chosen.after(AiReportResult.SAVED)
        assertFalse(saved.showsForm)
        assertEquals("Saved. It will be sent when you are back online.", saved.statusLine(en))

        val failed = chosen.after(AiReportResult.REFUSED)
        assertTrue("the failure stays with the form (P19)", failed.showsForm)
        assertEquals("Could not send. Try again.", failed.statusLine(en))
        assertTrue("Send can be pressed again", failed.sendButton(en).enabled)
    }

    @Test
    fun `row 102 - a sheet turned with the phone keeps its reason, note and outcome`() {
        val typed = ReportSheetState(reason = AiReportReason.WRONG, note = "It told me to glue a split rail.")
        assertEquals(typed, ReportSheetState.restored(typed.saved()))
        val thanked = typed.after(AiReportResult.SENT)
        assertEquals(thanked, ReportSheetState.restored(thanked.saved()))
        // A send the rotation cut off reopens ready to send again; the phone already holds the
        // report, so the second Send finds it rather than making another.
        val cutOff = ReportSheetState.restored(typed.sending().saved())
        assertEquals(ReportSheetState.Phase.CHOOSING, cutOff.phase)
        assertTrue(cutOff.sendButton(en).enabled)
        assertEquals("It told me to glue a split rail.", cutOff.note)
    }

    @Test
    fun `row 102 - the note stops at 1000 characters, counted as the server counts them`() {
        val emoji = "😡"
        val state = ReportSheetState().withNote(emoji.repeat(1200))
        assertEquals(1000, state.note.codePointCount(0, state.note.length))
        assertEquals("a".repeat(1000), ReportSheetState().withNote("a".repeat(1001)).note)
    }
}
