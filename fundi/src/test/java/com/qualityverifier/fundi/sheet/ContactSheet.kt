package com.qualityverifier.fundi.sheet

import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.captureRoboImage

/**
 * Renders one screen or state to `build/contact-sheet/<group>/<name>.png`, for the contact
 * sheet (every screen in every state, side by side). Run with `./gradlew :fundi:testDebugUnitTest
 * --tests '*Sheet*'`; the images are for people to look at, not compared against anything.
 */
fun sheet(group: String, name: String, content: @Composable () -> Unit) {
    // Roborazzi saves only in record mode; these images are always recorded, never compared.
    System.setProperty("roborazzi.test.record", "true")
    captureRoboImage(filePath = "build/contact-sheet/$group/$name.png", content = content)
}
