package com.qualityverifier.fundi.ui.assess

import com.qualityverifier.domain.AssessmentLanguage
import com.qualityverifier.domain.ChatMessage
import com.qualityverifier.domain.Role
import com.qualityverifier.text.DetailAnswers
import com.qualityverifier.text.DetailKey

/**
 * Which of row 103's label and row 102's control a turn of Fundi Bora's conversation shows
 * (v0.7.4), apart from the screen so a test can hold it, as Kagua's AiReplyTurn is.
 *
 * Every reply Claude wrote that the conversation draws gets the label above it and, on the
 * account's own assessment, the control under it. A turn the fundi typed, or the app wrote for
 * them, gets neither. The improvement pages carry their reply's label and control, and each
 * detail answer and page answer its own reply's.
 */
internal data class FundiAiTurn(val label: Boolean, val control: Boolean) {
    companion object {
        val NONE = FundiAiTurn(label = false, control = false)

        fun of(message: ChatMessage, canReport: Boolean): FundiAiTurn =
            if (message.role == Role.ASSISTANT) FundiAiTurn(label = true, control = canReport) else NONE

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
         * The reply a detail's control reports: the answer's own reply when the detail was asked
         * for and answered (row 38 stores each opened answer as a reply), else [replyId], the
         * reply whose finding already holds the detail (a reply from before prompt E).
         */
        fun detailReply(key: DetailKey, details: DetailAnswers, replyId: String): String =
            details.answerIds[key] ?: replyId
    }
}
