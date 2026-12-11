package com.qualityverifier.ui

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import com.qualityverifier.text.KaguaScreenLabels
import com.qualityverifier.ui.privacy.PrivacyPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Kagua shows its privacy policy inside the app (v0.7.2, release scope row 77): a link on the
 * sign-up screen and a row in the Settings menu under Home's gear, both opening the published
 * page in the phone's browser.
 *
 * Both screens open the page through [PrivacyPolicy.open], and the menu's row through
 * [PrivacyPolicy.menuTap], so those are what is tested, with a stand-in phone that has a
 * browser, has none, or has one that refuses. What a JVM test cannot read is the intent
 * itself (Android's classes are stubs here): that the page opened is the right one is
 * checked on the emulator.
 */
class PrivacyPolicyTest {

    /** A phone, as far as opening a link goes: what happens when the app starts an activity. */
    private class Phone(private val onStart: () -> Unit = {}) : ContextWrapper(null) {
        var started = 0
        override fun startActivity(intent: Intent?) {
            started++
            onStart()
        }
    }

    private val noBrowser = { Phone { throw ActivityNotFoundException() } }

    @Test
    fun `row 77 - both links open the one published page, over https`() {
        assertEquals("https://haddonnathan.github.io/dil-apps/kagua.html", PrivacyPolicy.URL)
        assertTrue(PrivacyPolicy.URL.startsWith("https://"))
    }

    @Test
    fun `row 77 - the link reads Privacy policy, and Sera ya faragha in Kiswahili`() {
        assertEquals("Privacy policy", KaguaScreenLabels.ENGLISH.privacyPolicy)
        assertEquals("Sera ya faragha", KaguaScreenLabels.SWAHILI.privacyPolicy)
        assertEquals("Sera ya faragha", KaguaScreenLabels.forLanguage("sw-KE").privacyPolicy)
    }

    @Test
    fun `row 77 - a tap starts the browser once`() {
        val phone = Phone()

        assertTrue(PrivacyPolicy.open(phone))

        assertEquals(1, phone.started)
    }

    @Test
    fun `row 77 - a phone with no browser does not crash, and the link reports it`() {
        // Android throws ActivityNotFoundException when no app can open a web address. The
        // sign-up link shows the address whenever this answers false.
        val phone = noBrowser()

        assertFalse(PrivacyPolicy.open(phone))

        assertEquals("it did try", 1, phone.started)
    }

    @Test
    fun `row 77 - a browser that refuses to be started does not crash either`() {
        assertFalse(PrivacyPolicy.open(Phone { throw SecurityException("not exported") }))
    }

    @Test
    fun `row 77 - in the Settings menu, no browser keeps the menu open and shows the address`() {
        var menuOpen = true
        var addressShown = false

        PrivacyPolicy.menuTap(noBrowser(), closeMenu = { menuOpen = false }) { addressShown = it }

        assertTrue("the menu closed with nothing to show for the tap", menuOpen)
        assertTrue(addressShown)
        // The row then carries the address as the line under its label.
        assertEquals(PrivacyPolicy.URL, PrivacyPolicy.menuItem(KaguaScreenLabels.ENGLISH, addressShown) {}.line)
    }

    @Test
    fun `row 77 - in the Settings menu, a browser opens the page, closes the menu and shows no address`() {
        var menuOpen = true
        // Shown by an earlier tap, before the phone had a browser.
        var addressShown = true
        val phone = Phone()

        PrivacyPolicy.menuTap(phone, closeMenu = { menuOpen = false }) { addressShown = it }

        assertEquals(1, phone.started)
        assertFalse(menuOpen)
        assertFalse(addressShown)
        assertNull(PrivacyPolicy.menuItem(KaguaScreenLabels.ENGLISH, addressShown) {}.line)
    }

    @Test
    fun `row 77 - the Settings menu's row is an ordinary row, labelled in the phone's language`() {
        val english = PrivacyPolicy.menuItem(KaguaScreenLabels.ENGLISH, addressShown = false) {}
        val swahili = PrivacyPolicy.menuItem(KaguaScreenLabels.SWAHILI, addressShown = false) {}

        assertEquals("Privacy policy", english.label)
        assertEquals("Sera ya faragha", swahili.label)
        // Not red, no switch, no chip.
        assertFalse(english.danger)
        assertNull(english.checked)
        assertNull(english.state)
    }
}
