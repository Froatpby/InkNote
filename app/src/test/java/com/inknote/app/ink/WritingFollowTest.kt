package com.inknote.app.ink

import org.junit.Assert.assertEquals
import org.junit.Test

class WritingFollowTest {
    private fun move(from: Float, to: Float, time: Long = 16L, travel: Float = 100f,
                     left: Float = -500f, right: Float = 1500f,
                     mode: WritingFollow = WritingFollow.GENTLE) =
        mode.shift(to - from, to, time, travel, 1000, 1f, left, right)

    @Test fun onlyOutwardWritingMovesThePage() {
        assertEquals(0f, move(500f, 510f), 0f)
        assertEquals(0f, move(985f, 985f, time = 2000), 0f)
        assertEquals(0f, move(990f, 980f), 0f)
        assertEquals(0f, move(10f, 20f), 0f)
        assertEquals(0f, move(990f, 1000f, time = 0), 0f)
        assertEquals(0f, move(990f, 1000f, mode = WritingFollow.OFF), 0f)
        assertEquals(0f, move(998f, 1000f, travel = 2f), 0f)
        assertEquals(-0.32f, move(946f, 956f), 0.001f)
        assertEquals(0.32f, move(54f, 44f), 0.001f)
        assertEquals(-0.32f, move(993f, 1000f, travel = 7f), 0.001f)
    }

    @Test fun speedIsBoundedEvenAfterPauseAndAtPageEnds() {
        assertEquals(-0.384f, move(990f, 1000f, mode = WritingFollow.SLOW), 0.001f)
        assertEquals(-0.64f, move(990f, 1000f), 0.001f)
        assertEquals(0.896f, move(10f, 0f, mode = WritingFollow.MODERATE), 0.001f)
        assertEquals(-1.28f, move(990f, 1000f, time = 2000), 0.001f)
        assertEquals(-0.25f, move(999f, 1000f), 0.001f)
        assertEquals(-0.125f, move(990f, 1000f, right = 1000.125f), 0f)
        assertEquals(0.125f, move(10f, 0f, left = -0.125f), 0f)
        assertEquals(0f, move(990f, 1000f, right = 1000f), 0f)
        assertEquals(0f, move(10f, 0f, left = 0f), 0f)
    }

    @Test fun similarTravelAcrossScreenDensitiesAndSamplingRates() {
        for (density in listOf(1f, 2f, 3f)) for (step in listOf(4, 8, 16)) {
            var total = 0f
            var previous = 912f * density
            for (t in step..320 step step) {
                val x = (912f + 88f * t / 320f) * density
                total += WritingFollow.GENTLE.shift(x - previous, x, step.toLong(), 100f * density,
                    (1000 * density).toInt(), density, -500f * density, 1500f * density)
                previous = x
            }
            assertEquals(-6.4f, total / density, 0.35f)
        }
    }
}
