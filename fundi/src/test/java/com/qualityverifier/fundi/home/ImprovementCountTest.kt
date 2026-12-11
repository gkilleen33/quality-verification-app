package com.qualityverifier.fundi.home

import com.qualityverifier.domain.ChatMessage
import com.qualityverifier.domain.ItemType
import com.qualityverifier.domain.Role
import com.qualityverifier.domain.SessionSummary
import com.qualityverifier.fundi.ui.home.ImprovementCount
import com.qualityverifier.fundi.ui.home.PieceAssessmentReader
import com.qualityverifier.fundi.ui.home.PieceLines
import com.qualityverifier.fundi.ui.workers.WorkerPages
import com.qualityverifier.text.DetailKind
import com.qualityverifier.text.ImprovementQuestion
import com.qualityverifier.text.improvementList
import com.qualityverifier.text.improvementRows
import com.qualityverifier.text.parseAssistantContent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Home and the piece's page show the true number of improvements (v0.7.2, release scope row
 * 79): the number of rows the improvement list draws for the assessment.
 *
 * One test per kind of reply the list can draw, each asserting the count against the list's
 * own rows ([listRows]), and then the two ways the old count read "0 improvements" for a
 * piece whose list shows three.
 */
class ImprovementCountTest {

    // ------------------------------------------------------------------ fixtures

    /** A finished piece as prompt E writes it: the diagnosis and the verdict in one reply. */
    private val finished = """
        The chair is close to selling. Two things to put right first.

        ```fb-diagnosis
        {"language":"en","findings":[
          {"title":"Open, fill and reglue the back left joint","area":"structural","severity":"moderate","dimension":"joint_fit",
           "what_i_see":"The back rail does not sit tight against the leg.","what_it_means":"The joint may work loose.",
           "what_to_do":"Take the joint apart, fill the gap and glue it.",
           "fix_line":"Take the back left joint apart and fill the gap. Then reglue it.",
           "customer_line":"A tight joint keeps the chair steady.","row_line":"A gapping joint makes customers offer less."},
          {"title":"Sand and refinish the front of the apron","area":"surface","severity":"cosmetic","dimension":"finishing",
           "what_i_see":"Two short saw marks.","what_it_means":"They show.","what_to_do":"Sand and finish again.",
           "fix_line":"Sand the front of the apron. Then finish it again.",
           "customer_line":"A smooth apron looks well made.","row_line":"Saw marks make customers offer less."}
        ]}
        ```

        ```qv-verdict
        {"verdict":"fair","language":"en","headline":"Fix the back left joint before you sell","summary":"Start with the joint."}
        ```
    """.trimIndent()

    /**
     * A piece still being made, as Nathan's camping stool was on 4 December 2026: three
     * improvements (moderate, minor, cosmetic) and no verdict, since the prompt gives none
     * for work in progress. Short fields only, as prompt E's replies of 20 November were.
     */
    private val inProgress = """
        This is the right time to check it. Everything below is easy to reach now.

        ```fb-diagnosis
        {"language":"en","one_check":"Did you drill the leg holes by eye?","findings":[
          {"title":"Tighten the cross brace under the seat","severity":"moderate","fix_line":"Tighten both bolts on the cross brace.",
           "customer_line":"A firm brace keeps the stool steady.","row_line":"A loose brace makes the stool feel unsafe."},
          {"title":"Sand the leg ends flat","severity":"minor","fix_line":"Sand the four leg ends flat.",
           "customer_line":"Flat ends stop the stool rocking.","row_line":"A rocking stool looks badly made."},
          {"title":"Trim the loose canvas threads","severity":"cosmetic","fix_line":"Cut the loose threads and seal the edge."}
        ]}
        ```
    """.trimIndent()

    /** The one-list shape (after v0.4.0, before prompt E): consequences on the findings, no short lines. */
    private val oneList = """
        Two things to put right.

        ```fb-diagnosis
        {"findings":[
          {"title":"Glue the loose rail","severity":"moderate","what_happened":"The lower rail moves when pushed.",
           "what_i_see":"The rail moves.","what_it_means":"A customer leaning on it feels it give.","what_to_do":"Glue and clamp the rail overnight."},
          {"title":"Sand the edges","severity":"cosmetic","what_i_see":"Rough edges.","what_it_means":"Rough to touch.","what_to_do":"Sand to 180."}
        ]}
        ```

        ```qv-verdict
        {"verdict":"fair","headline":"Glue the rail first","defects":[]}
        ```
    """.trimIndent()

    /**
     * The oldest shape: the verdict repeats each problem as a defect with its consequence, and
     * here names one the diagnosis does not. One finding, two defects.
     */
    private val oldest = """
        One joint to close.

        ```fb-diagnosis
        {"findings":[{"title":"Gap at the back joint","area":"structural","severity":"moderate","dimension":"joint_fit","what_happened":"A gap."}]}
        ```

        ```qv-verdict
        {"verdict":"fair","headline":"One joint","defects":[
          {"title":"Gap at the back joint","area":"structural","severity":"moderate","what_i_see":"A gap.","what_it_means":"It will move.","what_to_do":"Re-glue the joint."},
          {"title":"Knot near the edge","area":"material","severity":"minor","what_i_see":"A knot.","what_to_do":"Seal the knot."}
        ]}
        ```
    """.trimIndent()

    private fun conversation(vararg replies: String): List<ChatMessage> =
        listOf(ChatMessage("u0", Role.USER, "Here is the piece.")) +
            replies.mapIndexed { i, text -> ChatMessage("a$i", Role.ASSISTANT, text) }

    /** The rows the assessment screen draws: the newest reply that sent a diagnosis, as a list. */
    private fun listRows(messages: List<ChatMessage>): Int? =
        messages.filter { it.role == Role.ASSISTANT }
            .map { parseAssistantContent(it.text) }
            .lastOrNull { it.sentDiagnosis }
            ?.improvementList()
            ?.let { improvementRows(it).size }

    // ------------------------------------------------------------------ each kind of reply

    @Test
    fun `row 79 - a finished piece counts the rows of its list`() {
        val messages = conversation(finished)
        assertEquals(2, listRows(messages))
        assertEquals(listRows(messages), ImprovementCount.of(messages))
    }

    @Test
    fun `row 79 - a piece in progress, with no verdict, counts the rows of its list`() {
        val messages = conversation(inProgress)
        assertEquals(3, listRows(messages))
        assertEquals(listRows(messages), ImprovementCount.of(messages))
        assertEquals("3 improvements · checked 20 Nov", PieceLines.line(ImprovementCount.of(messages), NOV_20))
    }

    @Test
    fun `row 79 - a reply from before prompt E, drawn as a list (row 54), counts the rows of its list`() {
        val messages = conversation(oneList)
        assertEquals(2, listRows(messages))
        assertEquals(listRows(messages), ImprovementCount.of(messages))
    }

    @Test
    fun `row 79 - the oldest replies count the list's rows, not the verdict's defects`() {
        // The list's rows are the diagnosis's findings (row 54): one. The old count was the
        // verdict's defects: two, one more than the list the line leads to.
        val messages = conversation(oldest)
        assertEquals(1, listRows(messages))
        assertEquals(2, WorkerPages.problemsIn(messages)!!.size)
        assertEquals(listRows(messages), ImprovementCount.of(messages))
    }

    @Test
    fun `row 79 - a finding with no title has no row and is not counted`() {
        val messages = conversation(
            """
            ```fb-diagnosis
            {"findings":[{"title":"","fix_line":"x","what_to_do":"x"},{"title":"Oil the top","fix_line":"Oil it.","what_to_do":"Oil it."}]}
            ```
            """.trimIndent(),
        )
        assertEquals(1, listRows(messages))
        assertEquals(2, WorkerPages.problemsIn(messages)!!.size)
        assertEquals(listRows(messages), ImprovementCount.of(messages))
    }

    // ------------------------------------------------------------------ where it read 0

    @Test
    fun `row 79 - a later reply with a verdict and no diagnosis leaves the list's three, not 0`() {
        // The maker answers the one question, and the model answers with a verdict alone. The
        // list of three is still what the assessment screen shows.
        val messages = conversation(
            inProgress,
            "```qv-verdict\n{\"verdict\":\"fair\",\"headline\":\"Tighten the brace first\"}\n```",
        )
        assertEquals(3, listRows(messages))
        assertEquals("the count before v0.7.2", 0, WorkerPages.problemsIn(messages)!!.size)
        assertEquals(listRows(messages), ImprovementCount.of(messages))
    }

    @Test
    fun `row 79 - the detail buttons and a page question do not change the count`() {
        val messages = conversation(finished) + listOf(
            ChatMessage("u1", Role.USER, DetailKind.CAUSE.request("Open, fill and reglue the back left joint"), composed = true),
            ChatMessage("a1b", Role.ASSISTANT, "The shoulder was cut by eye, so it is not square."),
            ChatMessage("u2", Role.USER, ImprovementQuestion.of(2, "Sand and refinish the front of the apron", "Which grit?").text),
            ChatMessage("a2b", Role.ASSISTANT, "Start at 120, finish at 180."),
        )
        assertEquals(2, listRows(messages))
        assertEquals(listRows(messages), ImprovementCount.of(messages))
    }

    @Test
    fun `row 79 - a corrected diagnosis counts the rows of the newest list`() {
        val corrected = """
            I was wrong about the leg ends: they are flat.

            ```fb-diagnosis
            {"findings":[
              {"title":"Tighten the cross brace under the seat","severity":"moderate","fix_line":"Tighten both bolts."},
              {"title":"Trim the loose canvas threads","severity":"cosmetic","fix_line":"Cut the loose threads."}
            ]}
            ```
        """.trimIndent()
        val messages = conversation(inProgress, corrected)
        assertEquals(2, listRows(messages))
        assertEquals(listRows(messages), ImprovementCount.of(messages))
    }

    // ------------------------------------------------------------------ what stays as it was

    @Test
    fun `row 79 - an older reply the list does not draw keeps the count of its problems`() {
        // No what_to_do anywhere, so row 54 leaves it as the old card, which lists the
        // verdict's defects: two.
        val card = oldest.replace(Regex(""","what_to_do":"[^"]*""""), "")
        val messages = conversation(card)
        assertNull(listRows(messages))
        assertEquals(2, ImprovementCount.of(messages))
    }

    @Test
    fun `row 79 - in the older shapes a later verdict on its own still decides`() {
        // "Sound, all fixed" with no defects clears the diagnosis before it, as the stored
        // defect count has it; a corrected verdict's defects are the problems.
        val fixed = "```qv-verdict\n{\"verdict\":\"sound\",\"headline\":\"All fixed\",\"defects\":[]}\n```"
        assertEquals(0, ImprovementCount.of(conversation(oldest, fixed)))
        val corrected = "```qv-verdict\n{\"verdict\":\"fair\",\"headline\":\"One left\",\"defects\":[" +
            "{\"title\":\"Knot near the edge\",\"severity\":\"minor\",\"what_to_do\":\"Seal the knot.\"}]}\n```"
        assertEquals(1, ImprovementCount.of(conversation(oldest, corrected)))
    }

    @Test
    fun `row 79 - a piece with nothing to put right reads 0, and an unreadable diagnosis no number`() {
        val sound = "Nothing to put right.\n\n```fb-diagnosis\n{\"findings\":[]}\n```\n\n" +
            "```qv-verdict\n{\"verdict\":\"sound\",\"headline\":\"Ready to sell\"}\n```"
        assertEquals(0, ImprovementCount.of(conversation(finished, sound)))
        assertEquals("0 improvements · checked 20 Nov", PieceLines.line(0, NOV_20))

        val unreadable = "```fb-diagnosis\n{\"findings\":[{\"title\":\"Gap\n```"
        assertNull(ImprovementCount.of(conversation(unreadable)))
        assertEquals("Checked 20 Nov", PieceLines.line(null, NOV_20))

        // No reply with a diagnosis or a verdict yet.
        assertEquals(0, ImprovementCount.of(conversation("Send one more photo.")))
    }

    // ------------------------------------------------------------------ a downloaded assessment

    private fun summary(messageCount: Int, updatedAt: Long = NOV_20) = SessionSummary(
        id = "stool",
        itemType = ItemType.WOODEN_STOOL,
        createdAt = NOV_20,
        updatedAt = updatedAt,
        preview = "",
        messageCount = messageCount,
        verdictLevel = null,
        pieceId = "stool",
        pieceLabel = "Camping stool",
    )

    @Test
    fun `row 79 - an assessment read while its download is part-written is read again when the rest lands`() = runTest {
        // The sync writes the assessment's row, with its final updatedAt, and its messages
        // after. Home read the replies in between and kept "0 improvements" for good.
        val whole = conversation(inProgress)
        var onPhone = emptyList<ChatMessage>()
        val reader = PieceAssessmentReader(messagesOf = { onPhone }, intakeCodeOf = { null })

        // The row is there and no message is: nothing to count yet.
        val early = reader.read(summary(messageCount = 0))
        assertEquals(0, early.improvements)

        // The messages land. Same id, same updatedAt.
        onPhone = whole
        val late = reader.read(summary(messageCount = whole.size))
        assertEquals(3, late.improvements)
        assertEquals("3 improvements · checked 20 Nov", PieceLines.line(late))
    }

    @Test
    fun `row 79 - a read that found fewer messages than the list reports is not kept`() = runTest {
        // The list already counts the messages; the read, a moment earlier, found none.
        val whole = conversation(inProgress)
        var onPhone = emptyList<ChatMessage>()
        val reader = PieceAssessmentReader(messagesOf = { onPhone }, intakeCodeOf = { null })

        assertEquals(0, reader.read(summary(messageCount = whole.size)).improvements)
        onPhone = whole
        assertEquals(3, reader.read(summary(messageCount = whole.size)).improvements)
    }

    @Test
    fun `row 79 - an assessment that has not changed is read once`() = runTest {
        // A sync or a rename re-emits every summary; parsing every reply again is the slow
        // part of Home.
        var onPhone = conversation(finished)
        var reads = 0
        val reader = PieceAssessmentReader(messagesOf = { reads++; onPhone }, intakeCodeOf = { null })

        repeat(3) { assertEquals(2, reader.read(summary(messageCount = onPhone.size)).improvements) }
        assertEquals(1, reads)

        // A new turn is a new version, read once more.
        onPhone = onPhone + ChatMessage("u9", Role.USER, "Thanks.")
        repeat(2) {
            assertEquals(2, reader.read(summary(messageCount = onPhone.size, updatedAt = NOV_20 + 1)).improvements)
        }
        assertEquals(2, reads)
    }

    private companion object {
        /** 20 November 2026, midday in Nairobi. */
        const val NOV_20 = 1_795_165_200_000L
    }
}
