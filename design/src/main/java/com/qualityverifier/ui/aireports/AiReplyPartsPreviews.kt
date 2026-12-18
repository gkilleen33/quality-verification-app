package com.qualityverifier.ui.aireports

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.qualityverifier.domain.AiReportReason
import com.qualityverifier.text.AiReplyLabels
import com.qualityverifier.ui.parts.Parts

// Every state of row 102's control and sheet and row 103's label, at a small phone's width, in
// both languages (W2, P24). A reply's text sits between the label and the control, as on the
// screens.

@Composable
private fun LabelAndControl(labels: AiReplyLabels, reply: String) {
    Column(Modifier.background(Parts.Page).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AiLabel(labels)
        Text(reply, color = Parts.Ink)
        ReportProblemControl(labels, reported = false, onClick = {})
        HorizontalDivider()
        AiLabel(labels)
        Text(reply, color = Parts.Ink)
        ReportProblemControl(labels, reported = true, onClick = {})
        HorizontalDivider()
        // Someone else's assessment: the label, no control.
        AiLabel(labels)
        Text(reply, color = Parts.Ink)
    }
}

@Preview(widthDp = 360, name = "Row 103 label and row 102 control, English")
@Composable
private fun LabelAndControlEnglish() =
    LabelAndControl(AiReplyLabels.ENGLISH, "The back left joint is loose. Open it, clean out the old glue, and reglue it.")

@Preview(widthDp = 360, name = "Row 103 label and row 102 control, Kiswahili")
@Composable
private fun LabelAndControlSwahili() =
    LabelAndControl(AiReplyLabels.SWAHILI, "Kiungo cha nyuma kushoto kimelegea. Kifungue, toa gundi ya zamani, kisha ukigundishe upya.")

@Composable
private fun SheetStates(labels: AiReplyLabels) {
    val states = listOf(
        ReportSheetState(),
        ReportSheetState(reason = AiReportReason.WRONG, note = "It told me to glue a joint that needs a new tenon."),
        ReportSheetState(reason = AiReportReason.OFFENSIVE).sending(),
        ReportSheetState(reason = AiReportReason.OTHER, phase = ReportSheetState.Phase.FAILED),
        ReportSheetState(reason = AiReportReason.WRONG, phase = ReportSheetState.Phase.SENT),
        ReportSheetState(reason = AiReportReason.WRONG, phase = ReportSheetState.Phase.SAVED),
    )
    Column(Modifier.background(Color.White)) {
        states.forEach { state ->
            ReportProblemSheetContent(labels, state, onReason = {}, onNote = {}, onSend = {})
            HorizontalDivider()
        }
    }
}

@Preview(widthDp = 360, heightDp = 2400, name = "Row 102 sheet, every state, English")
@Composable
private fun SheetEnglish() = SheetStates(AiReplyLabels.ENGLISH)

@Preview(widthDp = 360, heightDp = 2400, name = "Row 102 sheet, every state, Kiswahili")
@Composable
private fun SheetSwahili() = SheetStates(AiReplyLabels.SWAHILI)
