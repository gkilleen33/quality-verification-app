package com.qualityverifier.ui.capture

import kotlin.math.abs

/**
 * Takes the photo when the phone has been held still (UI revamp, December 2026; the document
 * scanners' "hold still" capture). A maker's hands are often dusty or full, and a tap shakes
 * the phone at the moment of the shot.
 *
 * Fed the accelerometer. Steady means each sample differs from the last by less than
 * [threshold] (m/s², summed over the three axes). [onSample] returns how far through the hold
 * the phone is, 0 to 1; at 1 the caller takes the photo and calls [fired], after which the
 * phone must move before it can fire again, so a phone left on the bench does not take every
 * shot of the plan by itself.
 */
class SteadyTrigger(
    private val holdMillis: Long = 1_500,
    private val threshold: Float = 0.6f,
) {
    private var last: FloatArray? = null
    private var steadySince: Long? = null
    private var armed = true

    fun onSample(atMillis: Long, x: Float, y: Float, z: Float): Float {
        val previous = last
        last = floatArrayOf(x, y, z)
        if (previous == null) return 0f
        val change = abs(x - previous[0]) + abs(y - previous[1]) + abs(z - previous[2])
        if (change > threshold) {
            steadySince = null
            armed = true
            return 0f
        }
        if (!armed) return 0f
        val since = steadySince ?: atMillis.also { steadySince = it }
        return ((atMillis - since).toFloat() / holdMillis).coerceIn(0f, 1f)
    }

    /** The photo was taken: wait for the phone to move before firing again. */
    fun fired() {
        armed = false
        steadySince = null
    }
}
