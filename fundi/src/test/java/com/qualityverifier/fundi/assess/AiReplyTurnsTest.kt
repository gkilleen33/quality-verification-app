package com.qualityverifier.fundi.assess

import com.qualityverifier.domain.AssessmentLanguage
import com.qualityverifier.domain.ChatMessage
import com.qualityverifier.domain.Role
import com.qualityverifier.fundi.ui.assess.FundiAiTurn
import com.qualityverifier.text.DetailKey
import com.qualityverifier.text.DetailKind
import com.qualityverifier.text.ImprovementKey
import com.qualityverifier.text.ImprovementQuestion
import com.qualityverifier.text.detailAnswersOf
import com.qualityverifier.text.pageQuestionsOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where Fundi Bora draws row 103's label and row 102's control (v0.7.4), and which reply each
 * control reports: the assessment's reply on the conversation and its improvement pages, and a
 * detail answer's or page answer's own reply under that answer.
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

    @Test
    fun `row 103 - Fundi Bora shows the AI label on an assessment, an improvement page, and a detail answer`() {
        // The assessment's reply in the conversation (and on its improvement pages, by its id).
        assertTrue(FundiAiTurn.of(diagnosis, canReport = true).label)
        assertFalse("a turn the app wrote for the fundi", FundiAiTurn.of(askedCause, canReport = true).label)
        assertFalse("a question the fundi typed", FundiAiTurn.of(pageQuestion, canReport = true).label)

        // A detail answer and a page answer are replies of their own, each with its own label.
        val details = detailAnswersOf(conversation)
        assertEquals("a2", details.answerIds[DetailKey(DetailKind.CAUSE, title)])
        val pages = pageQuestionsOf(conversation)
        assertEquals("a3", pages.byImprovement[ImprovementKey(1, title)]?.single()?.answerId)
    }

    @Test
    fun `row 102 - Fundi Bora's improvement page and detail answer report the assessment's message`() {
        val details = detailAnswersOf(conversation)
        // An answered detail reports the reply that holds it.
        assertEquals("a2", FundiAiTurn.detailReply(DetailKey(DetailKind.CAUSE, title), details, replyId = "a1"))
        // A detail the reply's finding already held (a reply from before prompt E) reports the reply.
        assertEquals("a1", FundiAiTurn.detailReply(DetailKey(DetailKind.NEXT_TIME, title), details, replyId = "a1"))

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
        // The label stays; the control does not.
        assertEquals(FundiAiTurn(label = true, control = false), FundiAiTurn.of(diagnosis, canReport = false))
        assertEquals(FundiAiTurn(label = true, control = true), FundiAiTurn.of(diagnosis, canReport = true))
    }
}
