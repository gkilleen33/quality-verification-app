package com.qualityverifier.ui

import android.content.ActivityNotFoundException
import com.qualityverifier.text.KaguaScreenLabels
import com.qualityverifier.ui.home.HomeChrome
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
 */
class PrivacyPolicyTest {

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
    fun `row 77 - a phone with no browser does not crash, and is shown the address`() {
        // Android throws this when no app can open a web address.
        val opened = PrivacyPolicy.opened { throw ActivityNotFoundException() }

        assertFalse(opened)
        // The Settings menu's row then carries the address as its line, to read or copy.
        val row = PrivacyPolicy.menuItem(KaguaScreenLabels.ENGLISH, addressShown = !opened) {}
        assertEquals(PrivacyPolicy.URL, row.line)
    }

    @Test
    fun `row 77 - a phone with a browser opens the page and shows no address`() {
        var started = 0

        val opened = PrivacyPolicy.opened { started++ }

        assertTrue(opened)
        assertEquals(1, started)
        assertNull(PrivacyPolicy.menuItem(KaguaScreenLabels.ENGLISH, addressShown = !opened) {}.line)
    }

    @Test
    fun `row 77 - the Settings menu's row is labelled in the phone's language and opens the policy`() {
        var taps = 0
        val english = PrivacyPolicy.menuItem(KaguaScreenLabels.ENGLISH, addressShown = false) { taps++ }
        val swahili = PrivacyPolicy.menuItem(KaguaScreenLabels.SWAHILI, addressShown = false) { taps++ }

        assertEquals("Privacy policy", english.label)
        assertEquals("Sera ya faragha", swahili.label)
        // An ordinary row: not red, no switch, no chip.
        assertFalse(english.danger)
        assertNull(english.checked)
        assertNull(english.state)
        english.onClick()
        assertEquals(1, taps)
    }

    @Test
    fun `row 77 - a shop's tablet has no gear, so its customer screens gain no link`() {
        // The row lives in the menu under Home's gear, which a shop's tablet never draws
        // (row 12); the sign-up screen is the owner's, before any customer.
        assertFalse(HomeChrome.of(shopMode = true).gear)
        assertTrue(HomeChrome.of(shopMode = false).gear)
    }
}
