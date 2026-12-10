package com.qualityverifier.ui.sheet

import com.qualityverifier.ui.parts.ButtonsPreview
import com.qualityverifier.ui.parts.RadioPreview
import com.qualityverifier.ui.parts.RowCardPreview
import com.qualityverifier.ui.parts.StatusPreview
import com.qualityverifier.ui.parts.WelcomePreview
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The shared screen parts, one image each. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h760dp-xxhdpi")
class PartsSheetTest {
    @Test fun cards() = sheet("parts", "01-card-of-rows") { RowCardPreview() }
    @Test fun radios() = sheet("parts", "02-radio-and-greyed-button") { RadioPreview() }
    @Test fun status() = sheet("parts", "03-status-boxes") { StatusPreview() }
    @Test fun buttons() = sheet("parts", "04-buttons-back-title-callout") { ButtonsPreview() }
    @Test fun welcome() = sheet("parts", "05-welcome") { WelcomePreview() }
}
