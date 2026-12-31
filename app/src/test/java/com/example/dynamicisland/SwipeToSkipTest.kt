package com.example.dynamicisland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SwipeToSkipTest {

    @Test
    fun resistanceCapsVisualOffsetAt16Dp() {
        val density = 2.625f // Pixel 8 density
        val maxExpected = 16f * density
        val farLeft = SwipeToSkipController.applyResistance(-200f * density, density)
        val farRight = SwipeToSkipController.applyResistance(200f * density, density)

        assertTrue("Left pull must be capped at -16dp (got $farLeft)", farLeft >= -maxExpected - 0.01f)
        assertTrue("Right pull must be capped at +16dp (got $farRight)", farRight <= maxExpected + 0.01f)
        assertTrue("Small drag moves smoothly with finger", abs(SwipeToSkipController.applyResistance(10f * density, density)) > 0f)
    }

    @Test
    fun triggersAt24DpRawDistance() {
        val density = 2.625f
        assertEquals(
            SwipeSkipDirection.NEXT,
            SwipeToSkipController.resolveDirection(-24f * density, 0f, density),
        )
        assertEquals(
            SwipeSkipDirection.PREVIOUS,
            SwipeToSkipController.resolveDirection(24f * density, 0f, density),
        )
        assertNull(
            SwipeToSkipController.resolveDirection(-23f * density, 0f, density),
        )
        assertNull(
            SwipeToSkipController.resolveDirection(23f * density, 0f, density),
        )
    }

    @Test
    fun quickShortFlickTriggersSkip() {
        val density = 2.625f
        assertEquals(
            SwipeSkipDirection.NEXT,
            SwipeToSkipController.resolveDirection(-10f * density, -450f * density, density),
        )
        assertEquals(
            SwipeSkipDirection.PREVIOUS,
            SwipeToSkipController.resolveDirection(10f * density, 450f * density, density),
        )
        assertNull(
            SwipeToSkipController.resolveDirection(-10f * density, -150f * density, density),
        )
    }
}
