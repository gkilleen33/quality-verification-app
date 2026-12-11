package com.qualityverifier.fundi.ui.home

import com.qualityverifier.domain.ChatMessage
import com.qualityverifier.domain.FundiIntake
import com.qualityverifier.domain.Role
import com.qualityverifier.domain.SessionSummary
import com.qualityverifier.fundi.ui.workers.WorkerPages
import com.qualityverifier.text.improvementList
import com.qualityverifier.text.improvementRows
import com.qualityverifier.text.isImprovementList
import com.qualityverifier.text.parseAssistantContent
import java.util.concurrent.ConcurrentHashMap

/**
 * The number in "3 improvements · checked 20 Nov" on Home, "All my pieces" and a piece's page
 * (v0.7.2, release scope row 79): the number of rows the improvement list draws for the
 * assessment, so the line and the list it leads to never disagree.
 *
 * Until v0.7.2 the number was the size of [WorkerPages.problemsIn], which answers a different
 * question (which problems the record holds against the piece) by the server's counting
 * rules. The two differed for:
 *  - a finding with no title: counted, and given no row ([improvementRows]);
 *  - a reply in the oldest shape, whose verdict lists defects: the defects were counted, and
 *    the list's rows are the diagnosis's findings (row 54);
 *  - a list-shaped diagnosis whose findings carry none of what_i_see, what_it_means and
 *    what_to_do, followed by a reply with a verdict and no diagnosis: counted as none, with
 *    the list still on the screen.
 */
object ImprovementCount {

    /**
     * How many improvements the assessment's list shows, from its stored replies. Null when
     * that cannot be known (a diagnosis that would not decode), as [WorkerPages.problemsIn] is.
     *
     * The list is the one the assessment screen treats as current: the newest reply that sent
     * a diagnosis, drawn by [improvementList], which also draws a reply from before prompt E
     * (row 54). Its rows are the count when either
     *  - the diagnosis is in prompt E's own shape, where a later verdict lists no defects and
     *    so changes nothing about the list; or
     *  - no newer reply carries a verdict. In the older shapes a later verdict on its own is a
     *    correction: its defects are the problems, or, with none, the piece is put right.
     *
     * Otherwise the count is the number of problems, as before: an older reply drawn as the
     * old card, a correction, a piece with nothing found (0).
     */
    fun of(messages: List<ChatMessage>): Int? {
        val newestFirst = messages.filter { it.role == Role.ASSISTANT }
            .map { parseAssistantContent(it.text) }
            .asReversed()
        val diagnosisIndex = newestFirst.indexOfFirst { it.sentDiagnosis }
        val verdictIndex = newestFirst.indexOfFirst { it.verdict != null }
        val diagnosisReply = newestFirst.getOrNull(diagnosisIndex)
        val list = diagnosisReply?.improvementList()
        if (list != null) {
            val promptE = diagnosisReply.diagnosis?.isImprovementList == true
            // A smaller index is a newer reply.
            val verdictSince = verdictIndex in 0 until diagnosisIndex
            if (promptE || !verdictSince) return improvementRows(list).size
        }
        return WorkerPages.problemsIn(messages)?.size
    }
}

/**
 * Each assessment's line on the piece lists, read from its stored replies once per version of
 * its conversation (row 79).
 *
 * A version used to be the assessment's id and `updatedAt`. That is not enough on a phone
 * that downloads its assessments, which is every phone after a sign-in: the sync writes an
 * assessment's row first, with its final `updatedAt`, and its messages after. Home read the
 * replies in between, found none, and kept "0 improvements" for that version, which never
 * changed again. So the version now includes the number of messages, and a read is kept only
 * when it found as many messages as the list says the assessment has.
 */
class PieceAssessmentReader(
    private val messagesOf: suspend (String) -> List<ChatMessage>,
    private val intakeCodeOf: suspend (String) -> String?,
) {
    private data class Version(val updatedAt: Long, val messageCount: Int)

    /** The last read kept for each assessment, by id; a newer version replaces it. */
    private val kept = ConcurrentHashMap<String, Pair<Version, PieceAssessment>>()

    suspend fun read(summary: SessionSummary): PieceAssessment {
        val version = Version(summary.updatedAt, summary.messageCount)
        kept[summary.id]?.takeIf { it.first == version }?.let { return it.second }
        val messages = messagesOf(summary.id)
        val assessment = PieceAssessment(
            summary = summary,
            improvements = ImprovementCount.of(messages),
            purpose = intakeCodeOf(summary.id)?.let(FundiIntake::decode)?.second,
        )
        // A read that caught the conversation part-written is shown and not kept: the list
        // emits again when the rest lands, and that read replaces it.
        if (messages.size == summary.messageCount) kept[summary.id] = version to assessment
        return assessment
    }
}
