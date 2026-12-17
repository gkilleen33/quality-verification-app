package com.qualityverifier.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.qualityverifier.domain.Defect
import com.qualityverifier.domain.Severity
import com.qualityverifier.domain.Verdict
import com.qualityverifier.text.AiReplyLabels
import com.qualityverifier.text.KaguaScreenLabels
import com.qualityverifier.text.ReportLabels
import com.qualityverifier.ui.aireports.AiLabel
import com.qualityverifier.ui.aireports.ReportProblemControl
import com.qualityverifier.ui.parts.Parts

// Kagua's report as the conversation draws it with row 103's label above and row 102's control
// under it (v0.7.4), at a small phone's width, in both languages (W2, P24).

@Composable
private fun ReportWithMarks(verdict: Verdict, code: String, reported: Boolean) {
    val ai = AiReplyLabels.forLanguage(code)
    Column(Modifier.background(Parts.Page).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AiLabel(ai)
        ReportView(
            verdict = verdict,
            labels = ReportLabels.forLanguage(code),
            words = KaguaScreenLabels.forLanguage(code),
            onOpenProblem = {},
            onAskQuestion = {},
        )
        ReportProblemControl(ai, reported = reported, onClick = {})
    }
}

@Preview(widthDp = 360, heightDp = 900, name = "Kagua report with AI label and report control, English")
@Composable
private fun KaguaReportEnglish() = ReportWithMarks(
    Verdict(
        levelId = "fair", language = "en", headline = "Solid frame, one loose leg",
        summary = "Ask the seller to reglue the back left leg before you pay.",
        defects = listOf(Defect(title = "Back left leg is loose", severityId = Severity.MODERATE.id, whatItMeans = "It will wobble more each month.")),
    ),
    code = "en",
    reported = false,
)

@Preview(widthDp = 360, heightDp = 900, name = "Kagua report with AI label and Reported, Kiswahili")
@Composable
private fun KaguaReportSwahili() = ReportWithMarks(
    Verdict(
        levelId = "fair", language = "sw", headline = "Fremu imara, mguu mmoja umelegea",
        summary = "Mwombe muuzaji agundishe upya mguu wa nyuma kushoto kabla hujalipa.",
        defects = listOf(Defect(title = "Mguu wa nyuma kushoto umelegea", severityId = Severity.MODERATE.id, whatItMeans = "Utayumba zaidi kila mwezi.")),
    ),
    code = "sw",
    reported = true,
)
