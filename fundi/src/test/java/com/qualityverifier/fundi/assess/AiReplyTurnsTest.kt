package com.qualityverifier.fundi.assess

import com.qualityverifier.domain.AssessmentLanguage
import com.qualityverifier.domain.ChatMessage
import com.qualityverifier.domain.Role
import com.qualityverifier.fundi.ui.assess.FundiAiTurn
import com.qualityverifier.text.AssistantContent
import com.qualityverifier.text.DetailKind
import com.qualityverifier.text.ImprovementKey
import com.qualityverifier.text.ImprovementQuestion
import com.qualityverifier.text.detailAnswersOf
import com.qualityverifier.text.pageQuestionsOf
import com.qualityverifier.text.parseAssistantContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where Fundi Bora draws row 103's label and row 102's control (v0.7.4), and which reply each
 * control reports. The conversation and the improvement page call these rules.
 */
class AiReplyTurnsTest {

    private val title = "Fix the arm firmly and mend the crack"
    private val diagnosis = ChatMessage(
        "a1",
        Role.ASSISTANT,
        """
            One improvement.

            ```fb-diagnosis
            {"language":"en","findings":[{"title":"$title","severity":"moderate","fix_line":"Glue and screw the arm."}]}
            ```
        """.trimIndent(),
    )
    private val askedCause = ChatMessage("u1", Role.USER, DetailKind.CAUSE.request(title), composed = true)
    private val causeAnswer = ChatMessage("a2", Role.ASSISTANT, "The arm is likely nailed, not screwed, to the seat frame.")
    private val pageQuestion = ChatMessage("u3", Role.USER, ImprovementQuestion.of(1, title, "Which screws?").text)
    private val pageAnswer = ChatMessage("a3", Role.ASSISTANT, "Use 50 mm wood screws.")
    private val conversation = listOf(diagnosis, askedCause, causeAnswer, pageQuestion, pageAnswer)
    private val finding = parseAssistantContent(diagnosis.text).diagnosis!!.findings.single()

    @Test
    fun `row 103 - Fundi Bora shows the AI label on an assessment, an improvement page, and a detail answer`() {
        // The assessment's reply in the conversation (and on its improvement pages, by its id).
        assertTrue(FundiAiTurn.of(diagnosis, parseAssistantContent(diagnosis.text), canReport = true).label)
        assertFalse("a turn the app wrote for the fundi", FundiAiTurn.of(askedCause, null, canReport = true).label)
        assertFalse("a question the fundi typed", FundiAiTurn.of(pageQuestion, null, canReport = true).label)
        // A reply with nothing drawn gets no lone label.
        assertEquals(FundiAiTurn.NONE, FundiAiTurn.of(ChatMessage("a9", Role.ASSISTANT, ""), AssistantContent(prose = ""), canReport = true))

        // A detail answer asked for is a reply of its own, which its label and control name.
        val details = detailAnswersOf(conversation)
        assertEquals("a2", FundiAiTurn.detailReply(DetailKind.CAUSE, finding, details))
        // So is a page answer.
        assertEquals("a3", pageQuestionsOf(conversation).byImprovement[ImprovementKey(1, title)]?.single()?.answerId)
    }

    @Test
    fun `row 102 - Fundi Bora's improvement page reports its reply, and a detail answer the reply that holds it`() {
        // Named in the build prompt "…report the assessment's message": an opened detail answer is
        // stored as a reply of its own (row 38), so its control reports that reply; a detail the
        // reply's finding already holds has no label or control of its own, and is under the
        // page's, which report the page's reply.
        val details = detailAnswersOf(conversation)
        assertEquals("a2", FundiAiTurn.detailReply(DetailKind.CAUSE, finding, details))
        val olderReply = finding.copy(manufacturingCause = "The arm was nailed, not screwed.")
        assertNull("held by the reply itself: the page's pair covers it", FundiAiTurn.detailReply(DetailKind.CAUSE, olderReply, details))
        assertNull("not yet asked for", FundiAiTurn.detailReply(DetailKind.NEXT_TIME, finding, details))

        // The reply whose plan is being worked through keeps its label and leaves its control to
        // the plan card under it.
        val content = parseAssistantContent(diagnosis.text)
        assertEquals(FundiAiTurn(label = true, control = false), FundiAiTurn.of(diagnosis, content, canReport = true, planShown = true))
        // A reply that is only a plan, with no words above it, still has its label over the card.
        val planOnly = ChatMessage("a8", Role.ASSISTANT, "```qv-plan {}```")
        assertEquals(
            FundiAiTurn(label = true, control = false),
            FundiAiTurn.of(planOnly, AssistantContent(prose = "", plan = com.qualityverifier.domain.AssessmentPlan()), canReport = true, planShown = true),
        )

        // A reply shown translated is reported in the language shown; one that failed to
        // translate, as written.
        val translations = mapOf("a1" to "Uboreshaji mmoja.")
        assertEquals(
            AssessmentLanguage.SWAHILI,
            FundiAiTurn.shownLanguage("a1", translations, shown = AssessmentLanguage.SWAHILI, original = AssessmentLanguage.ENGLISH),
        )
        assertEquals(
            AssessmentLanguage.ENGLISH,
            FundiAiTurn.shownLanguage("a2", translations, shown = AssessmentLanguage.SWAHILI, original = AssessmentLanguage.ENGLISH),
        )
    }

    @Test
    fun `row 102 - Fundi Bora hides the report control on another account's assessment`() {
        val content = parseAssistantContent(diagnosis.text)
        // The label stays; the control does not.
        assertEquals(FundiAiTurn(label = true, control = false), FundiAiTurn.of(diagnosis, content, canReport = false))
        assertEquals(FundiAiTurn(label = true, control = true), FundiAiTurn.of(diagnosis, content, canReport = true))
    }
}
