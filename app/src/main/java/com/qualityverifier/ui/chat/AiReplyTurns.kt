package com.qualityverifier.ui.chat

import com.qualityverifier.domain.ChatMessage
import com.qualityverifier.domain.Role
import com.qualityverifier.text.AssistantContent

/**
 * Which of row 103's label and row 102's control a turn of Kagua's conversation shows (v0.7.4),
 * apart from the screen so a test can hold it, as [ChatControls] is.
 *
 * Every reply Claude wrote that the conversation draws gets the label above it and, on the
 * account's own assessment, the control under it (under its plan card too, when the reply's plan
 * is the one being worked through). A turn the customer typed, or the app wrote for them, gets
 * neither. A reply with nothing to draw (no report, no words, no plan card) gets neither either,
 * so a label never stands alone.
 */
internal data class AiReplyTurn(val label: Boolean, val control: Boolean) {
    companion object {
        val NONE = AiReplyTurn(label = false, control = false)

        fun of(message: ChatMessage, content: AssistantContent?, planCardShown: Boolean, canReport: Boolean): AiReplyTurn {
            if (message.role != Role.ASSISTANT) return NONE
            val drawn = content?.verdict != null ||
                (content?.displayProse ?: message.text).isNotBlank() ||
                planCardShown
            return if (drawn) AiReplyTurn(label = true, control = canReport) else NONE
        }

        /**
         * The language a reply is shown in, for its label, its sheet and the report: its report's
         * or its plan's, else the conversation's; null leaves it to the phone's language.
         */
        fun languageOf(content: AssistantContent?, conversationLanguage: String?): String? =
            content?.verdict?.language?.takeIf { it.isNotBlank() }
                ?: content?.plan?.language?.takeIf { it.isNotBlank() }
                ?: conversationLanguage?.takeIf { it.isNotBlank() }
    }
}
