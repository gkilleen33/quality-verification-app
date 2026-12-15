package com.qualityverifier.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A shop's owner can open Kagua's privacy policy after sign-in (v0.7.2, release scope row 83):
 * the link row 77 put on the sign-up screen, now also on the owner's Account settings, above
 * "Delete my account". A shop's tablet has no gear menu, so this is the owner's one way to it.
 *
 * Account settings is shared with Fundi Bora and lives in `:design`, which cannot see Kagua's
 * [com.qualityverifier.ui.privacy.PrivacyPolicy]; Kagua fills a slot in it. These modules'
 * unit tests run without Compose, so the screen is pinned by the lines that draw it, as
 * StillGettingReportsTest does, and the link itself (that a tap opens the page, or shows the
 * address on a phone with no browser) is PrivacyPolicyTest's. Checked on the emulator.
 */
class OwnerPrivacyPolicyTest {

    private val settings = File("../design/src/main/java/com/qualityverifier/ui/settings/SettingsScreen.kt").readText()
    private val nav = File("src/main/java/com/qualityverifier/ui/nav/AppNav.kt").readText()
    private val link = File("src/main/java/com/qualityverifier/ui/privacy/PrivacyPolicy.kt").readText()
    private val fundiNav = File("../fundi/src/main/java/com/qualityverifier/fundi/ui/FundiNav.kt").readText()

    /** Kagua's Account settings route, from its `composable(...)` to the next one. */
    private val settingsRoute = nav.substringAfter("composable(Routes.SETTINGS) {").substringBefore("composable(")

    @Test
    fun `row 83 - the owner's Account settings screen shows the privacy policy link`() {
        assertTrue("Kagua's Account settings route is not where it was", nav.contains("composable(Routes.SETTINGS) {"))
        assertTrue(settingsRoute.contains("SettingsScreen("))
        // The same link as the sign-up screen, with the existing label: no new string.
        assertTrue(
            Regex("""privacyPolicy\s*=\s*\{\s*enabled\s*->\s*PrivacyPolicyLink\(rememberKaguaLabels\(\)\.privacyPolicy,\s*enabled\s*=\s*enabled\)""")
                .containsMatchIn(settingsRoute),
        )
        // The owner reaches this screen from the shop's Profile, after the password.
        val profile = nav.substringAfter("composable(Routes.PROFILE) {").substringBefore("composable(")
        assertTrue(profile.contains("onOpenSettings = { navController.navigate(Routes.SETTINGS)"))
    }

    /**
     * The block that draws the slot, at the indentation of the screen's own column: inside
     * another `if` (the sign-out button's, which Kagua never passes) it would be indented
     * further and never drawn on Kagua, though its lines would still come in the same order.
     */
    private val slotBlock =
        "\n            if (privacyPolicy != null) {\n" +
            "                Spacer(Modifier.height(28.dp))\n" +
            "                privacyPolicy(!busy)\n" +
            "            }\n"

    @Test
    fun `row 83 - the slot is drawn above Delete my account, below the location switch`() {
        val location = settings.indexOf("LocationOptIn(labels, container.locationPreference)")
        val signOut = settings.indexOf("if (onSignOut != null) {")
        val signOutEnd = settings.indexOf(") { Text(labels.signOut) }\n            }\n")
        val slot = settings.indexOf(slotBlock)
        val delete = settings.indexOf("Text(labels.deleteAccount, style = MaterialTheme.typography.titleMedium)")
        assertTrue("no location switch", location >= 0)
        assertTrue("no sign-out block", signOut >= 0 && signOutEnd > signOut)
        assertTrue("the slot is not drawn in the screen's own column", slot >= 0)
        assertTrue("no deletion section", delete >= 0)
        assertTrue(location < slot && slot < delete)
        // After the sign-out block has closed, not inside it.
        assertTrue("the slot sits inside the sign-out block", slot > signOutEnd)
    }

    @Test
    fun `row 83 - the slot is empty by default, so Fundi Bora's Account settings gains nothing`() {
        assertTrue(
            Regex("""privacyPolicy:\s*\(@Composable \(enabled: Boolean\) -> Unit\)\?\s*=\s*null""").containsMatchIn(settings),
        )
        assertTrue(settings.contains("if (privacyPolicy != null) {"))
        assertFalse(fundiNav.contains("privacyPolicy ="))
        assertFalse(fundiNav.contains("PrivacyPolicyLink"))
    }

    @Test
    fun `row 83 - the link cannot be pressed while the account is being deleted`() {
        // `busy` is the screen's flag for a request in flight or a deletion being cleared
        // (row 76); the link is told it, and passes it to its button.
        assertTrue(settings.contains("val busy = requestBusy || deleted"))
        assertTrue(settings.contains("privacyPolicy(!busy)"))
        assertTrue(Regex("""fun PrivacyPolicyLink\([^)]*enabled: Boolean = true\)""").containsMatchIn(link))
        val button = link.substringAfter("TextButton(").substringBefore(") {")
        assertTrue(button.contains("enabled = enabled"))
    }
}
