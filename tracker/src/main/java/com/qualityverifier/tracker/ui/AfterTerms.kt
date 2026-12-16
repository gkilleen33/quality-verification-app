package com.qualityverifier.tracker.ui

import com.qualityverifier.tracker.data.QuestionAnswers
import com.qualityverifier.tracker.data.TrackerSwitches

/**
 * Where ExpenseLog goes once its terms are accepted (row 96).
 *
 * From the terms of 2026-12-15, accepting them records reading and sending on the server, unless
 * the person turned either off, so no question is asked at first run: the phone takes the
 * server's answers and goes to notification access, or home.
 */
enum class AfterTerms {
    /** Reading is not agreed on the server: the person turned it off. The question turns it back on. */
    READ_QUESTION,

    /** The server holds an agreement to an older sending wording (row 86). */
    SEND_QUESTION_AGAIN,
    ACCESS,
    HOME;

    companion object {
        /**
         * The next screen. [answers] is null when the server's answers could not be read, even
         * after trying again; that alone never shows the reading question, which would ask
         * again for an agreement the terms already recorded. [switches] are the phone's after
         * taking the answers.
         */
        fun next(
            answers: QuestionAnswers?,
            switches: TrackerSwitches,
            asksSendingAgain: Boolean,
            accessEnabled: Boolean,
        ): AfterTerms = when {
            answers != null && !answers.readAgreed && !switches.reading -> READ_QUESTION
            asksSendingAgain -> SEND_QUESTION_AGAIN
            !accessEnabled -> ACCESS
            else -> HOME
        }
    }
}
