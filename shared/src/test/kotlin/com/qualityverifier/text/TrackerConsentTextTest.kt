package com.qualityverifier.text

import com.qualityverifier.domain.MobileMoneyNetwork
import com.qualityverifier.mpesa.MobileMoneyParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerConsentTextTest {

    @Test
    fun `the published hashes are the current texts' hashes`() {
        assertEquals(
            TrackerConsentText.sha256Of(TrackerConsentText.READ),
            TrackerConsentText.published[Triple("tracker_read", TrackerConsentText.VERSION, "en")],
        )
        assertEquals(
            TrackerConsentText.sha256Of(TrackerConsentText.SEND),
            TrackerConsentText.published[Triple("tracker_send", TrackerConsentText.VERSION, "en")],
        )
        assertNull(TrackerConsentText.textFor("mpesa_read"))
    }

    /**
     * What the build prompt asks the wording to say: what is read, that notification access
     * shows every notification and the rest are ignored, what stays on the phone, that
     * sending is for research, both can be turned off, and the server copy can be deleted.
     * And the limit of reading notifications, on the screen's own text.
     */
    @Test
    fun `the texts say what is read, what is ignored, what is sent, and how to stop or delete`() {
        val read = TrackerConsentText.READ
        listOf(
            "M-Pesa", "Airtel Money", "every notification", "ignores every notification except",
            "does not store or send any other notification", "after you agree",
            "before you installed it", "dismissed while it was off", "never reads your SMS inbox",
            "on this phone", "Settings",
        ).forEach { assertTrue("READ lacks '$it'", read.contains(it)) }
        val send = TrackerConsentText.SEND
        listOf(
            "research team", "United States", "section 10", "secure codes", "never stores", "academic research",
            "could not read", "Settings", "delete every record",
        ).forEach { assertTrue("SEND lacks '$it'", send.contains(it)) }
    }

    // ------------------------------------------------------------ row 33

    /**
     * Nathan's wording of 17 November 2026, question 2 in the three-code form row 32 needs. The
     * app's name in it is ExpenseLog from 2026-12-11 (row 82).
     */
    @Test
    fun `row 33 - each question carries its approved sentences word for word`() {
        assertTrue(
            TrackerConsentText.READ.contains(
                "• For each payment it keeps the amount, the time, the type, the fee, your balance after it, " +
                    "the transaction code, the network, and the name or number of the other person, on this " +
                    "phone. ExpenseLog keeps the name and number only to show you who each payment was with, so " +
                    "you can follow how your business is doing.\n",
            ),
        )
        assertTrue(
            TrackerConsentText.SEND.contains(
                "• Who it was with: ExpenseLog sends the other person's name or number to the server so that " +
                    "the server can replace them with secure codes, made from the name, the number, and part " +
                    "of the number. The server never stores the real name or phone number.\n",
            ),
        )
    }

    @Test
    fun `row 33 - the codes are never called encrypted`() {
        listOf(TrackerConsentText.READ, TrackerConsentText.SEND).forEach {
            assertFalse(it.contains("encrypt", ignoreCase = true))
        }
    }

    /**
     * PesaLog 0.1.0 shows the 2026-11 wording and sends these hashes. They are pinned here, from
     * that wording as 0.1.0 built it, so that a change to the kept text cannot silently refuse
     * every agreement an old phone makes.
     */
    @Test
    fun `row 33 - an agreement to the old consent wording still checks`() {
        assertEquals(
            "e6eaf7f21ebdab09a0ed6d1a114ebed015e8bba6e084253874874415033a55b6",
            TrackerConsentText.published[Triple("tracker_read", "2026-11", "en")],
        )
        assertEquals(
            "2632ea1125b23c33d918f71123d9722fa98f54dcead6dedf9774efdb75e736f7",
            TrackerConsentText.published[Triple("tracker_send", "2026-11", "en")],
        )
        // 2026-11, 2026-11-24 and 2026-12-11, each for reading and for sending.
        assertEquals(6, TrackerConsentText.published.size)
        assertTrue(TrackerConsentText.VERSION != TrackerConsentText.VERSION_2026_11)
    }

    /**
     * PesaLog 0.2.0 shows the 2026-11-24 wording and sends these hashes. Pinned from that
     * wording as 0.2.0 built it (c872caa), computed outside Kotlin on 11 December 2026, so a
     * phone still on 0.2.0 can record what its person saw after the rename (row 82).
     */
    @Test
    fun `row 82 - an agreement to the 2026-11-24 wording still checks`() {
        assertEquals(
            "bda3b663ab64504d98c1244d363c58e547bc288051cee82128e2f9b3a5b19421",
            TrackerConsentText.published[Triple("tracker_read", "2026-11-24", "en")],
        )
        assertEquals(
            "76439187a186dd376d7de3aba965d0284bc307dde090e58b681d0ff770fcfe3e",
            TrackerConsentText.published[Triple("tracker_send", "2026-11-24", "en")],
        )
        assertEquals("2026-11-24", TrackerConsentText.VERSION_2026_11_24)
        // The current wording is a version of its own, so its agreements are told apart.
        assertEquals("2026-12-11", TrackerConsentText.VERSION)
    }

    // ------------------------------------------------------------ rows 82 and 85: 2026-12-11

    /**
     * The 2026-12-11 wording's hashes, computed outside Kotlin from the approved words on
     * 11 December 2026. A change to either question without a new [TrackerConsentText.VERSION]
     * would otherwise record a new text under a label that already means another.
     */
    @Test
    fun `row 82 - the 2026-12-11 wording is pinned`() {
        assertEquals(
            "8ef8bb0ce196fdfa66d8e4564035c575d7c6d04e716fd2ae198609527a5342cf",
            TrackerConsentText.published[Triple("tracker_read", "2026-12-11", "en")],
        )
        assertEquals(
            "61d1189193389e4c80eda4ae86cdcc44c105531a764b9c7f19d0740ba0e53e2b",
            TrackerConsentText.published[Triple("tracker_send", "2026-12-11", "en")],
        )
    }

    @Test
    fun `row 82 - the current questions name ExpenseLog, never PesaLog`() {
        listOf(TrackerConsentText.READ, TrackerConsentText.SEND).forEach {
            assertFalse(it.contains("PesaLog", ignoreCase = true))
            assertTrue(it.contains("ExpenseLog"))
        }
        // Only the name changed in the reading question.
        assertTrue(
            TrackerConsentText.READ.startsWith(
                "ExpenseLog can read the notifications your phone shows when an M-Pesa or Airtel Money message " +
                    "arrives, and keep a log of your payments on this phone.\n\n",
            ),
        )
    }

    @Test
    fun `row 85 - the sending question says the records improve ExpenseLog`() {
        val send = TrackerConsentText.SEND
        // Word for word as Nathan approved it on 11 December 2026; the rest of the bullet as before.
        assertTrue(
            send.contains(
                "• What it is for: improving ExpenseLog, and academic research. DIL does not sell it, use it " +
                    "for advertising or to decide on credit, or send it to an artificial-intelligence model.",
            ),
        )
        assertFalse(send.contains("research only"))
        // The terms the question points to say the same (sections 1, 6 and 7).
        val terms = java.io.File("../terms/tracker/${TrackerConsentText.TERMS_VERSION}/en.md").readText()
        assertTrue(terms.contains("to improve ExpenseLog"))
        assertTrue(terms.contains("to improve the app's functionality"))
        assertFalse(terms.contains("research only"))
    }

    @Test
    fun `the questions name every network PesaLog reads`() {
        MobileMoneyNetwork.entries.forEach {
            assertTrue("READ does not name ${it.displayName}", TrackerConsentText.READ.contains(it.displayName))
        }
    }

    @Test
    fun `each network is the parser's own`() {
        assertEquals(MobileMoneyParser.NETWORK_MPESA, MobileMoneyNetwork.MPESA.id)
        assertEquals(MobileMoneyParser.NETWORK_AIRTEL, MobileMoneyNetwork.AIRTEL.id)
    }
}
