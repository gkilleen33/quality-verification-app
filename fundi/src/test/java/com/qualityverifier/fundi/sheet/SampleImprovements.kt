package com.qualityverifier.fundi.sheet

import com.qualityverifier.domain.Diagnosis
import com.qualityverifier.domain.Finding
import com.qualityverifier.text.improvementRows

/** A made-up daybed assessment with three improvements, for the contact sheet only. */
object SampleImprovements {
    val diagnosis = Diagnosis(
        language = "en",
        findings = listOf(
            Finding(
                title = "Gap at the back-left joint",
                severityId = "serious",
                whatHappened = "The tenon does not fill the mortise; a 3 mm gap shows on two sides.",
                manufacturingCause = "The mortise was cut wider than the tenon.",
                rootHabit = "Marking the mortise from the chisel rather than from the tenon.",
                customerLine = "A buyer will see the gap and worry the bed will wobble.",
                fixLine = "Glue a thin wood shim into the gap, clamp it, and trim it flush.",
                toolLine = "Chisel, wood glue, clamp",
                rowLine = "Gap at the back-left joint",
            ),
            Finding(
                title = "Rough sanding on the headboard",
                severityId = "moderate",
                customerLine = "The headboard feels rough where hands touch it.",
                fixLine = "Sand again with 180 then 240 grit, along the grain.",
                toolLine = "Sandpaper 180 and 240",
                rowLine = "Rough sanding on the headboard",
            ),
            Finding(
                title = "Uneven stain on the left rail",
                severityId = "minor",
                customerLine = "One side looks darker than the other.",
                fixLine = "Wipe a second thin coat on the light patch and blend the edges.",
                toolLine = "Stain, cloth",
                rowLine = "Uneven stain on the left rail",
            ),
        ),
        oneCheck = "Press on each corner: does the bed rock?",
    )
    val rows = improvementRows(diagnosis)
}
