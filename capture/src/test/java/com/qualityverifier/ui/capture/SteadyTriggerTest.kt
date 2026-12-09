package com.qualityverifier.ui.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class SteadyTriggerTest {
    @Test
    fun `held still for the whole hold it reaches 1, and a shake starts it again`() {
        val t = SteadyTrigger(holdMillis = 1_000, threshold = 0.6f)
        assertEquals(0f, t.onSample(0, 0f, 0f, 9.8f))
        assertEquals(0f, t.onSample(100, 0.1f, 0f, 9.8f), 0.001f)
        assertEquals(0.5f, t.onSample(600, 0.1f, 0f, 9.8f), 0.001f)
        assertEquals(0f, t.onSample(700, 2f, 0f, 9.8f), 0.001f)
        t.onSample(800, 2f, 0f, 9.8f)
        assertEquals(1f, t.onSample(1_900, 2f, 0f, 9.8f), 0.001f)
    }

    @Test
    fun `after a photo it waits for the phone to move before firing again`() {
        val t = SteadyTrigger(holdMillis = 1_000)
        t.onSample(0, 0f, 0f, 9.8f); t.onSample(10, 0f, 0f, 9.8f)
        assertEquals(1f, t.onSample(1_100, 0f, 0f, 9.8f), 0.001f)
        t.fired()
        assertEquals(0f, t.onSample(5_000, 0f, 0f, 9.8f), 0.001f)
        t.onSample(5_100, 3f, 0f, 9.8f)
        t.onSample(5_200, 3f, 0f, 9.8f)
        assertEquals(1f, t.onSample(6_300, 3f, 0f, 9.8f), 0.001f)
    }
}
