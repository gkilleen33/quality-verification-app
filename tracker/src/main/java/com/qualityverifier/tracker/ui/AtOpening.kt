package com.qualityverifier.tracker.ui

import com.qualityverifier.tracker.data.QuestionAnswers
import com.qualityverifier.tracker.data.TrackerRepository
import kotlinx.coroutines.CancellationException

/**
 * What an opening that starts on Home does (rows 86, 96 and 98), in the order it decides.
 *
 * The terms first, since the terms screen replaces Home. Then, while the server's answers are
 * owed since the terms (row 98), the phone takes them; then the sending question, if it is to be
 * asked again (row 86); then notification access, when answers just taken leave reading on and
 * access off, as the step after the terms would. Otherwise Home stays.
 */
enum class AtOpening {
    TERMS,

    /** The server holds an agreement to an older sending wording (row 86). */
    SEND_QUESTION_AGAIN,
    ACCESS,
    HOME;

    companion object {
        /**
         * The screen to open, taking owed answers on the way. [termsRequired] is the server's
         * answer about ExpenseLog's terms, false when it could not be read.
         *
         * The server's answers are read once. While owed, they are taken, and the same answers
         * decide the sending question. With nothing owed they are never taken: a switch the
         * person left off stays off, and only the sending question reads them, as before row 98.
         * Owed answers that cannot be read stay owed, and nothing changes; the next opening
         * tries again.
         */
        suspend fun next(
            termsRequired: Boolean,
            repository: TrackerRepository,
            accessEnabled: () -> Boolean,
        ): AtOpening {
            if (termsRequired) return TERMS
            val owed = repository.answersOwed
            val taken: QuestionAnswers? = if (owed) readOrNull { repository.adoptServerAnswers() } else null
            val asksAgain = if (owed) {
                repository.asksSendingAgain(taken)
            } else {
                readOrNull { repository.asksSendingAgain() } ?: false
            }
            return when {
                asksAgain -> SEND_QUESTION_AGAIN
                taken != null && repository.switches.value.reading && !accessEnabled() -> ACCESS
                else -> HOME
            }
        }

        /** What [read] answered, or null when it failed. A cancellation still cancels. */
        private suspend fun <T> readOrNull(read: suspend () -> T?): T? = try {
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}
