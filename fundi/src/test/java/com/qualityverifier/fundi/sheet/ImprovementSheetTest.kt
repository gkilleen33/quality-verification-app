package com.qualityverifier.fundi.sheet

import com.qualityverifier.fundi.ui.coach.DiagnosisCard
import com.qualityverifier.fundi.ui.coach.ImprovementList
import com.qualityverifier.fundi.ui.coach.ImprovementPage
import com.qualityverifier.fundi.ui.coach.ImprovementsDone
import com.qualityverifier.text.DetailAnswers
import com.qualityverifier.text.FundiLabels
import com.qualityverifier.text.ReportLabels
import com.qualityverifier.ui.theme.QualityVerifierTheme
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Fundi Bora's improvement screens, one image per screen and state. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h1150dp-xxhdpi")
class ImprovementSheetTest {
    private val labels = FundiLabels.ENGLISH
    private val report = ReportLabels.ENGLISH

    @Test fun list() = sheet("fundi", "10-improvement-list") {
        QualityVerifierTheme(darkTheme = false) {
            ImprovementList(SampleImprovements.diagnosis, SampleImprovements.rows, labels, report, onOpen = {})
        }
    }

    @Test fun page() = sheet("fundi", "11-improvement-page") {
        QualityVerifierTheme(darkTheme = false) {
            ImprovementPage(
                rows = SampleImprovements.rows, position = 0, labels = labels, reportLabels = report,
                photoOf = { null }, onOpenMark = { _, _ -> }, details = DetailAnswers.NONE,
                onRequestDetail = { _, _ -> }, exchanges = emptyList(), onAsk = {}, sending = false,
                onGoTo = {}, onFinish = {}, onClose = {}, statusRows = {},
            )
        }
    }

    @Test fun card() = sheet("fundi", "12-diagnosis-card") {
        QualityVerifierTheme(darkTheme = false) {
            DiagnosisCard(SampleImprovements.diagnosis, labels, report)
        }
    }

    @Test fun done() = sheet("fundi", "13-improvements-done") {
        QualityVerifierTheme(darkTheme = false) {
            ImprovementsDone(3, "Daybed", labels, onBackToList = {}, onBackToPiece = {}, onSendReport = {})
        }
    }
}
