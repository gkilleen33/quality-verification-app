package com.qualityverifier.ui.privacy

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.qualityverifier.text.KaguaScreenLabels
import com.qualityverifier.ui.parts.SettingsMenuItem

/**
 * Kagua's privacy policy, shown inside the app (v0.7.2, release scope row 77).
 *
 * Google Play requires an app to show its privacy policy in the app as well as on its store
 * page, and Kagua showed none. It is one published web page, opened in the phone's browser
 * from two places: a link on the sign-up screen, so it can be read before an account
 * exists, and a row in the Settings menu under Home's gear, for afterwards. A shop's tablet
 * has no gear menu, so its owner has the link on Account settings instead (row 83).
 *
 * A link and nothing more: no tick box, no terms page and no record that anyone read it.
 * Fundi Bora is not touched; its terms page already carries its privacy text.
 */
object PrivacyPolicy {

    /** The published page. Held here only, so the two links cannot come to differ. */
    const val URL = "https://haddonnathan.github.io/dil-apps/kagua.html"

    /**
     * Opens the page in the phone's browser. False on a phone with no app that will open a
     * web address, where the caller shows [URL] as text instead.
     */
    fun open(context: Context): Boolean = opened {
        // A new task, as the update prompt's link is: [context] is not always an activity.
        context.startActivity(Intent(Intent.ACTION_VIEW, URL.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** [open] without Android, so a test can be the phone with no browser. */
    internal fun opened(start: () -> Unit): Boolean = try {
        start()
        true
    } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "No app can open $URL", e)
        false
    } catch (e: SecurityException) {
        // An app claims web addresses and will not be started by another. The same to the
        // person as no browser: the address, in words.
        Log.w(TAG, "The app that opens $URL refused", e)
        false
    }

    /**
     * A tap on the Settings menu's row: the page opens and the menu closes, as it does for
     * any row that opens a screen; or, with no browser, the menu stays and the row shows the
     * address. [showAddress] is told either way, so an address shown once goes again on a
     * later tap that does open the page.
     */
    fun menuTap(context: Context, closeMenu: () -> Unit, showAddress: (Boolean) -> Unit) {
        val opened = open(context)
        showAddress(!opened)
        if (opened) closeMenu()
    }

    /**
     * The Settings menu's row. [addressShown] once a tap has found no browser: the address
     * is then the line under the label, to be read and typed into a browser elsewhere.
     */
    fun menuItem(words: KaguaScreenLabels, addressShown: Boolean, onClick: () -> Unit) = SettingsMenuItem(
        label = words.privacyPolicy,
        line = URL.takeIf { addressShown },
        onClick = onClick,
    )

    private const val TAG = "PrivacyPolicy"
}

/**
 * "Privacy policy" as a link, for the sign-up screen and the shop owner's Account settings
 * (row 83). On a phone with no browser a tap shows the address under it, which can be
 * selected and copied. [enabled] is false while Account settings is deleting the account.
 */
@Composable
fun PrivacyPolicyLink(label: String, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val context = LocalContext.current
    var addressShown by rememberSaveable { mutableStateOf(false) }
    // The link is the last thing on a scrolling screen, so the address would appear below
    // what is visible. It is scrolled into view, and TalkBack reads it, when it appears.
    val address = remember { BringIntoViewRequester() }
    LaunchedEffect(addressShown) { if (addressShown) address.bringIntoView() }
    Column(modifier) {
        TextButton(
            onClick = { addressShown = !PrivacyPolicy.open(context) },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text(label) }
        if (addressShown) {
            SelectionContainer {
                Text(
                    PrivacyPolicy.URL,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .bringIntoViewRequester(address)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}
