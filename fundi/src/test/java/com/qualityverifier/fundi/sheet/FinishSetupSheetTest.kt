package com.qualityverifier.fundi.sheet

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.qualityverifier.fundi.ui.home.FinishSetupCard
import com.qualityverifier.text.FundiScreenLabels
import com.qualityverifier.ui.theme.Palette
import com.qualityverifier.ui.theme.QualityVerifierTheme
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Home's "Finish setting up your workshop" card, light and dark. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h200dp-xxhdpi")
class FinishSetupSheetTest {
    private val words = FundiScreenLabels.ENGLISH

    @androidx.compose.runtime.Composable
    private fun card(dark: Boolean) = QualityVerifierTheme(darkTheme = dark) {
        Box(Modifier.background(Palette.Background).padding(16.dp)) {
            FinishSetupCard(words.finishSetupTitle, words.finishSetupLine, onClick = {})
        }
    }

    @Test fun light() = sheet("fundi", "20-finish-setup-card") { card(false) }
    @Test fun dark() = sheet("fundi", "21-finish-setup-card-dark") { card(true) }
}
