package com.qualityverifier.ui.chat

import com.qualityverifier.domain.AssessmentPlan
import com.qualityverifier.domain.ChatMessage
import com.qualityverifier.domain.Role
import com.qualityverifier.domain.Verdict
import com.qualityverifier.text.AssistantContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which turns of Kagua's conversation carry row 103's label and row 102's control (v0.7.4). The
 * screen draws [AiReplyTurn.of] for every turn; the report's problem pages carry the report's.
 */
class AiReplyTurnsTest {

    private val report = ChatMessage("reply-report", Role.ASSISTANT, "```qv-verdict …```")
    private val reportContent = AssistantContent(
        prose = "",
        verdict = Verdict(levelId = "fair", language = "sw", headline = "Fremu imara, mguu mmoja umelegea"),
    )
    private val answer = ChatMessage("reply-answer", Role.ASSISTANT, "The back left leg wobbles because its joint is dry.")
    private val answerContent = AssistantContent(prose = "The back left leg wobbles because its joint is dry.")
    private val question = ChatMessage("typed", Role.USER, "Why does the leg wobble?")
    private val composed = ChatMessage("intake", Role.USER, "I am buying this table.", composed = true)

    @Test
    fun `row 103 - Kagua shows the AI label on a report and on each reply in the chat`() {
        assertTrue("the report", AiReplyTurn.of(report, reportContent, planCardShown = false, canReport = true).label)
        assertTrue("a reply in words", AiReplyTurn.of(answer, answerContent, planCardShown = false, canReport = true).label)
        // A reply whose only drawing is the plan card it issued still gets one.
        val planOnly = ChatMessage("reply-plan", Role.ASSISTANT, "```qv-plan …```")
        assertTrue(AiReplyTurn.of(planOnly, AssistantContent(prose = "", plan = AssessmentPlan()), planCardShown = true, canReport = true).label)
        // Someone else's assessment would keep the label without the control.
        assertEquals(AiReplyTurn(label = true, control = false), AiReplyTurn.of(answer, answerContent, false, canReport = false))
        // In the language the report is shown in.
        assertEquals("sw", AiReplyTurn.languageOf(reportContent, conversationLanguage = "en"))
        assertEquals("en", AiReplyTurn.languageOf(answerContent, conversationLanguage = "en"))
        assertNull(AiReplyTurn.languageOf(answerContent, conversationLanguage = null))
    }

    @Test
    fun `row 102 - Kagua shows the report control under each reply Claude wrote and not under the user's`() {
        assertTrue(AiReplyTurn.of(report, reportContent, false, canReport = true).control)
        assertTrue(AiReplyTurn.of(answer, answerContent, false, canReport = true).control)
        assertEquals(AiReplyTurn.NONE, AiReplyTurn.of(question, null, false, canReport = true))
        assertEquals("a turn the app wrote for the customer", AiReplyTurn.NONE, AiReplyTurn.of(composed, null, false, canReport = true))
        // A reply with nothing drawn gets no lone label or control.
        val empty = ChatMessage("reply-empty", Role.ASSISTANT, "")
        assertFalse(AiReplyTurn.of(empty, AssistantContent(prose = ""), false, canReport = true).control)
    }
}
