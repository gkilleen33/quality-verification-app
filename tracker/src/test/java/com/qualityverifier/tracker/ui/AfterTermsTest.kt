package com.qualityverifier.tracker.ui

import com.qualityverifier.tracker.data.QuestionAnswers
import com.qualityverifier.tracker.data.TrackerSwitches
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** The screen after ExpenseLog's terms (row 96), from the server's answers and the switches. */
class AfterTermsTest {

    private val agreedBoth = QuestionAnswers(readAgreed = true, sendAgreed = true)
    private val bothOn = TrackerSwitches(readingSince = 1_765_800_000_000, sending = true)
    private val bothOff = TrackerSwitches(readingSince = null, sending = false)

    @Test
    fun `row 96 - after the terms the next screen is access, not a question`() {
        // What the terms recorded, taken by the phone: no question, then notification access.
        assertEquals(
            AfterTerms.ACCESS,
            AfterTerms.next(agreedBoth, bothOn, asksSendingAgain = false, accessEnabled = false),
        )
        // Access already on: straight home.
        assertEquals(
            AfterTerms.HOME,
            AfterTerms.next(agreedBoth, bothOn, asksSendingAgain = false, accessEnabled = true),
        )
        // An agreement to an older sending wording (row 86) is still asked again, before access.
        assertEquals(
            AfterTerms.SEND_QUESTION_AGAIN,
            AfterTerms.next(agreedBoth, bothOn, asksSendingAgain = true, accessEnabled = false),
        )
        // Sending turned off earlier stays off, and still no question.
        assertEquals(
            AfterTerms.ACCESS,
            AfterTerms.next(
                QuestionAnswers(readAgreed = true, sendAgreed = false),
                bothOn.copy(sending = false),
                asksSendingAgain = false,
                accessEnabled = false,
            ),
        )
    }

    @Test
    fun `row 96 - when the server's answers cannot be read after the terms, the next screen is not the reading question`() {
        listOf(false, true).forEach { access ->
            assertNotEquals(
                AfterTerms.READ_QUESTION,
                AfterTerms.next(answers = null, bothOff, asksSendingAgain = false, accessEnabled = access),
            )
        }
        assertEquals(AfterTerms.ACCESS, AfterTerms.next(null, bothOff, asksSendingAgain = false, accessEnabled = false))
        // The one case that asks it: the server says reading is not agreed, because the person
        // turned it off.
        assertEquals(
            AfterTerms.READ_QUESTION,
            AfterTerms.next(
                QuestionAnswers(readAgreed = false, sendAgreed = false),
                bothOff,
                asksSendingAgain = false,
                accessEnabled = true,
            ),
        )
    }
}
