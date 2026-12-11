package com.qualityverifier.fundi.ui.assess

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import com.qualityverifier.ui.parts.BackBar

/**
 * Back at the top of the assessment's conversation, naming the screen it goes to: "‹ Daybed",
 * "‹ Home" (v0.7.2, release scope row 80; row 56's "Back buttons that name where they go").
 *
 * Until now the assessment was the one screen below Home with no Back of its own: only the
 * phone's Back left it, and on a phone with gesture navigation nothing on the screen said so.
 *
 * Its tap is the phone's own Back, sent through the same dispatcher, not a navigation of its
 * own. So it does exactly what the phone's Back does on this screen, now and whatever a later
 * change makes the phone's Back do here, and it keeps whatever the phone's Back keeps: an
 * assessment left this way is the assessment left by the phone's Back.
 *
 * On the conversation only. The camera has its own Close at the top, where this bar would
 * sit over its controls; the tests have a Back to the test before; the intake has Cancel.
 */
@Composable
internal fun AssessBackBar(backLabel: String) {
    val phoneBack = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    BackBar(backLabel, onBack = { phoneBack?.onBackPressed() })
}
