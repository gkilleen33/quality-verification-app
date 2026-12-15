package com.qualityverifier.ui.parts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * The line above a list that is still arriving: "Getting your pieces. More may appear."
 * (v0.7.2, release scope row 81).
 *
 * After a sign-in on a phone that does not hold the account's assessments, they download
 * one at a time, over minutes. The list showed one, then two, then five, with nothing to say
 * it was not finished. This says so, in words, with a small turning ring beside them so the
 * words are not the only sign that work is going on (P5), and the ring is never the only
 * sign either (P21). Quiet: muted text, no box, no button, since there is nothing to do but
 * wait, and it goes by itself when the download ends. TalkBack reads it when it appears.
 */
@Composable
fun StillGettingLine(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CircularProgressIndicator(Modifier.size(18.dp), color = Parts.Muted, strokeWidth = 2.dp)
        Text(text, style = lineStyle, color = Parts.Muted)
    }
}
