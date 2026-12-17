package com.qualityverifier.text

import com.qualityverifier.domain.ChatMessage
import com.qualityverifier.domain.Finding
import com.qualityverifier.domain.Role

/**
 * The four buttons on a Fundi Bora improvement, and the message each one sends.
 *
 * Release scope row 37 (Nathan, 17 November 2026): the first reply no longer writes what
 * happened, the cause and the habit for every finding, so it arrives sooner. The maker asks
 * for each one with a button, and Claude answers that one only. The request is an ordinary
 * turn the app writes (composed), so the server, the history and the cache treat it as any
 * other turn; nothing new goes on the wire. Row 49 (Nathan, 23 November 2026) adds the fourth,
 * a tool to buy or rent, in place of the fix plan's `tool_to_buy` card that prompt E dropped.
 *
 * The prefixes are the protocol between the app and `prompts/fundi-master.txt` ("Detail on
 * request"), which names them word for word. They stay in English in a Kiswahili
 * assessment; the prompt says to answer in the assessment's language. Change one side and
 * the other in the same PR.
 */
enum class DetailKind(
    val requestPrefix: String,
    /**
     * How the server's `fundi_detail_answers.detail_kind` names it (V37). A closed vocabulary
     * mirrored by the table's CHECK, which already allows "tool" for the button row 49 adds.
     */
    val id: String,
) {
    /** what_happened: what the photographs and checks show. */
    WHAT_WE_FOUND("More on what we found: ", "what_we_found"),

    /** manufacturing_cause: the step in the making where it went wrong. */
    CAUSE("More on what's causing this: ", "cause"),

    /** root_habit: the habit to build. */
    NEXT_TIME("How to upgrade next time: ", "next_time"),

    /** A tool the maker does not have, to buy or rent, whose lack caused or worsened this (row 49). */
    TOOL("A tool to buy or rent: ", "tool"),
    ;

    /** The turn the app sends for the finding titled [title]. */
    fun request(title: String): String = requestPrefix + title.trim()

    /**
     * The same detail when the reply already carries it: older replies write the first three.
     * No reply field ever held the tool answer (a finding's tool_line names a tool the maker
     * already has), so it is always asked for.
     */
    fun storedIn(finding: Finding): String = when (this) {
        WHAT_WE_FOUND -> finding.whatHappened
        CAUSE -> finding.manufacturingCause
        NEXT_TIME -> finding.rootHabit
        TOOL -> ""
    }

    companion object {
        /** Every id the server's CHECK allows (V37); since row 49, one per button. */
        val SERVER_IDS = setOf("what_we_found", "cause", "next_time", "tool")

        /** The kind and finding title a turn asks about, or null for any other turn. */
        fun parse(text: String): Pair<DetailKind, String>? =
            entries.firstNotNullOfOrNull { kind ->
                if (text.startsWith(kind.requestPrefix)) kind to text.removePrefix(kind.requestPrefix).trim() else null
            }
    }
}

/** One finding's detail of one kind: the finding is named by its title, as the request names it. */
data class DetailKey(val kind: DetailKind, val title: String)

/**
 * What the conversation holds of the detail buttons.
 *
 * @property answers each answered request's reply, as plain text, to show under its finding.
 * @property pending requests sent and not yet answered.
 * @property hidden message ids the conversation list leaves out, because the finding shows
 *   them instead: each request, and each answer that is only the detail.
 * @property answerIds each answer in [answers], by the message id of the reply that holds it:
 *   the reply a "Report a problem" under that answer reports (v0.7.4, row 102).
 */
data class DetailAnswers(
    val answers: Map<DetailKey, String> = emptyMap(),
    val pending: Set<DetailKey> = emptySet(),
    val hidden: Set<String> = emptySet(),
    val answerIds: Map<DetailKey, String> = emptyMap(),
) {
    companion object {
        val NONE = DetailAnswers()
    }
}

/**
 * Pairs each detail request in [messages] with the reply after it.
 *
 * A reply that carries a block (a corrected diagnosis, a fix plan) stays in the
 * conversation, because writing the detail out showed something was wrong and the maker has
 * to see the correction where corrections appear. Its request is still hidden: the maker
 * did not type it. A request that only a maker could have typed, without the composed flag,
 * is an ordinary turn and is left alone.
 */
fun detailAnswersOf(messages: List<ChatMessage>): DetailAnswers {
    val answers = mutableMapOf<DetailKey, String>()
    val pending = mutableSetOf<DetailKey>()
    val hidden = mutableSetOf<String>()
    val answerIds = mutableMapOf<DetailKey, String>()
    messages.forEachIndexed { index, message ->
        if (message.role != Role.USER || !message.composed) return@forEachIndexed
        val (kind, title) = DetailKind.parse(message.text) ?: return@forEachIndexed
        val key = DetailKey(kind, title)
        hidden += message.id
        val reply = messages.getOrNull(index + 1)?.takeIf { it.role == Role.ASSISTANT }
        if (reply == null) {
            pending += key
            return@forEachIndexed
        }
        val content = parseAssistantContent(reply.text)
        val onlyProse = !content.sentDiagnosis && content.verdict == null && content.fixPlan == null && content.plan == null
        if (onlyProse) {
            hidden += reply.id
            answers[key] = markdownToPlainText(content.displayProse).trim()
            answerIds[key] = reply.id
        }
    }
    return DetailAnswers(answers, pending, hidden, answerIds)
}
