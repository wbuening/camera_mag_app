package de.wolfgangbuening.magnifier

import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomLogicTest {

    @Test
    fun clampBelowMinReturnsMin() {
        assertEquals(1.0f, ZoomLogic.clamp(0.5f, 1.0f, 10.0f), 0.0f)
    }

    @Test
    fun clampAboveMaxReturnsMax() {
        assertEquals(10.0f, ZoomLogic.clamp(12.0f, 1.0f, 10.0f), 0.0f)
    }

    @Test
    fun clampWithinRangeKeepsValue() {
        assertEquals(3.5f, ZoomLogic.clamp(3.5f, 1.0f, 10.0f), 0.0f)
    }

    @Test
    fun sliderMaxFullRange() {
        assertEquals(90, ZoomLogic.sliderMax(10.0f, 1.0f))
    }

    @Test
    fun sliderMaxReducedByFrozenBase() {
        assertEquals(70, ZoomLogic.sliderMax(10.0f, 3.0f))
    }

    @Test
    fun sliderMaxNeverBelowOneStep() {
        assertEquals(1, ZoomLogic.sliderMax(3.0f, 3.0f))
    }

    @Test
    fun sliderProgressRelativeToBase() {
        assertEquals(20, ZoomLogic.sliderProgress(3.0f, 1.0f))
        assertEquals(0, ZoomLogic.sliderProgress(3.0f, 3.0f))
    }

    @Test
    fun sliderProgressNeverNegative() {
        assertEquals(0, ZoomLogic.sliderProgress(2.0f, 3.0f))
    }

    @Test
    fun frozenFactorAtFreezeMomentIsOne() {
        assertEquals(1.0f, ZoomLogic.frozenFactor(3.0f, 3.0f), 0.0f)
    }

    @Test
    fun frozenFactorAboveFreezeMoment() {
        assertEquals(2.0f, ZoomLogic.frozenFactor(6.0f, 3.0f), 0.0f)
    }

    @Test
    fun frozenFactorWithInvalidBaseFallsBackToOne() {
        assertEquals(1.0f, ZoomLogic.frozenFactor(5.0f, 0f), 0.0f)
    }
}