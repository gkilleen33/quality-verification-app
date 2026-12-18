package com.qualityverifier.fundi.ui.assess

import com.qualityverifier.domain.AssessmentLanguage
import com.qualityverifier.domain.ChatMessage
import com.qualityverifier.domain.Finding
import com.qualityverifier.domain.Role
import com.qualityverifier.text.AssistantContent
import com.qualityverifier.text.DetailAnswers
import com.qualityverifier.text.DetailKey
import com.qualityverifier.text.DetailKind

/**
 * Which of row 103's label and row 102's control a turn of Fundi Bora's conversation shows
 * (v0.7.4), apart from the screen so a test can hold it, as Kagua's AiReplyTurn is.
 *
 * Every reply Claude wrote that the conversation draws gets the label above it and, on the
 * account's own assessment, the control under it. The reply whose plan is being worked through
 * keeps its label and leaves its control to the plan card drawn just under it, so one reply has
 * one control. A turn the fundi typed, or the app wrote for them, gets neither; nor does a reply
 * with nothing drawn, so a label never stands alone. The improvement pages carry their reply's
 * label and control, and each detail answer and page answer its own reply's.
 */
internal data class FundiAiTurn(val label: Boolean, val control: Boolean) {
    companion object {
        val NONE = FundiAiTurn(label = false, control = false)

        fun of(message: ChatMessage, content: AssistantContent?, canReport: Boolean, planShown: Boolean = false): FundiAiTurn {
            if (message.role != Role.ASSISTANT) return NONE
            // A reply that is only a plan is drawn as the plan card, so it keeps its label.
            val drawn = content == null || content.verdict != null || content.diagnosis != null ||
                content.fixPlan != null || content.plan != null || planShown ||
                content.displayProse.isNotBlank() || content.prose.isNotBlank()
            if (!drawn) return NONE
            return FundiAiTurn(label = true, control = canReport && !planShown)
        }

        /**
         * The language a reply is shown in (row 29): the switch's for a reply shown translated,
         * else the assessment's own. A reply whose translation failed is shown as written, and
         * reported as written.
         */
        fun shownLanguage(
            messageId: String,
            translations: Map<String, String>,
            shown: AssessmentLanguage,
            original: AssessmentLanguage,
        ): AssessmentLanguage = if (messageId in translations) shown else original

        /**
         * The reply a detail's own label and control report: the answer's reply when the detail
         * was asked for and answered (row 38 stores each opened answer as a reply), or null when
         * the finding itself holds the detail (a reply from before prompt E), which the page's
         * own label and control, for the page's reply, cover.
         */
        fun detailReply(kind: DetailKind, finding: Finding, details: DetailAnswers): String? =
            if (kind.storedIn(finding).isNotBlank()) null
            else details.answerIds[DetailKey(kind, finding.title.trim())]
    }
}
