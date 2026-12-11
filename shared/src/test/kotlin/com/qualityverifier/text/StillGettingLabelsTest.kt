package com.qualityverifier.text

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The words of the line Home shows while a sign-in's first download runs (v0.7.2, release
 * scope row 81; wording confirmed by Nathan, 11 December 2026).
 */
class StillGettingLabelsTest {

    @Test
    fun `row 81 - Fundi Bora says Getting your pieces, More may appear`() {
        assertEquals("Getting your pieces. More may appear.", FundiScreenLabels.ENGLISH.gettingPieces)
    }

    @Test
    fun `row 81 - Kagua says Getting your reports, More may appear, and has it in Kiswahili`() {
        assertEquals("Getting your reports. More may appear.", KaguaScreenLabels.ENGLISH.gettingReports)
        // Written for v0.7.2 and not yet reviewed by a Kiswahili speaker.
        assertEquals("Tunapata ripoti zako. Nyingine zinaweza kuonekana.", KaguaScreenLabels.SWAHILI.gettingReports)
    }
}
