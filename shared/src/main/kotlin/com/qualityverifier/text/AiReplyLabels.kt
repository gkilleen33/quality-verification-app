package com.qualityverifier.text

import com.qualityverifier.domain.AiReportReason

/**
 * The words of row 102's "Report a problem" control and sheet and row 103's label, in Kagua and
 * Fundi Bora (v0.7.4; English as the build prompt gives it, 17 December 2026, for Nathan to
 * approve in the pull request). One class for both apps, so the two say the same thing in the
 * same words, and the admin portal reads the reasons from [ENGLISH].
 *
 * None of these words is ever written into a message or sent to Claude. The phone shows them
 * on screen and never sends them to the server; the server prints only the label, under each
 * report's title (ReportComposer), so the PDFs, the link's download and the Fundi Bora preview
 * carry it too.
 */
data class AiReplyLabels(
    val code: String,
    /** Row 103: the line on every AI reply and every customer report. */
    val aiLabel: String,
    /** The control under a reply. */
    val reportProblem: String,
    /** The control's TalkBack label. */
    val reportProblemTalkBack: String,
    val sheetTitle: String,
    val reasonOffensive: String,
    val reasonWrong: String,
    val reasonOther: String,
    val noteField: String,
    val send: String,
    /** Beside Send while it is disabled (P19). */
    val chooseReason: String,
    /** After the server accepts the report. */
    val thanks: String,
    /** When the phone has no connection: the report is kept and sent later. */
    val savedOffline: String,
    /** The control once a report is sent or saved. */
    val reported: String,
    /** When the server refuses the report. */
    val couldNotSend: String,
) {
    fun reason(reason: AiReportReason): String = when (reason) {
        AiReportReason.OFFENSIVE -> reasonOffensive
        AiReportReason.WRONG -> reasonWrong
        AiReportReason.OTHER -> reasonOther
    }

    companion object {
        val ENGLISH = AiReplyLabels(
            code = "en",
            aiLabel = "Written by AI. It can be wrong.",
            reportProblem = "Report a problem",
            reportProblemTalkBack = "Report a problem with this reply",
            sheetTitle = "Report a problem",
            reasonOffensive = "Offensive or harmful",
            reasonWrong = "Wrong or misleading",
            reasonOther = "Something else",
            noteField = "Add a note (optional)",
            send = "Send",
            chooseReason = "Choose a reason",
            thanks = "Thank you. DIL will review it.",
            savedOffline = "Saved. It will be sent when you are back online.",
            reported = "Reported",
            couldNotSend = "Could not send. Try again.",
        )

        /**
         * Written for v0.7.4; not yet reviewed by a Kiswahili speaker. "Tuma", "Jaribu tena",
         * "Asante" and "mtandaoni" as the apps already say them; "jibu" for a reply.
         */
        val SWAHILI = AiReplyLabels(
            code = "sw",
            aiLabel = "Imeandikwa na AI. Inaweza kukosea.",
            reportProblem = "Ripoti tatizo",
            reportProblemTalkBack = "Ripoti tatizo kuhusu jibu hili",
            sheetTitle = "Ripoti tatizo",
            reasonOffensive = "Ya kuudhi au yenye madhara",
            reasonWrong = "Si sahihi au inapotosha",
            reasonOther = "Kitu kingine",
            noteField = "Ongeza maelezo (si lazima)",
            send = "Tuma",
            chooseReason = "Chagua sababu",
            thanks = "Asante. DIL itaipitia.",
            savedOffline = "Imehifadhiwa. Itatumwa ukiwa mtandaoni tena.",
            reported = "Imeripotiwa",
            couldNotSend = "Haikuweza kutumwa. Jaribu tena.",
        )

        /**
         * The label in [code]'s language, read as [ReportLabels.forLanguage] reads it, so a
         * verdict whose language the model wrote as "Kiswahili" gets the Kiswahili label beside
         * its Kiswahili headings. Anything not Kiswahili is English.
         */
        fun forLanguage(code: String?): AiReplyLabels =
            if (ReportLabels.forLanguage(code).code == ReportLabels.SWAHILI.code) SWAHILI else ENGLISH
    }
}
