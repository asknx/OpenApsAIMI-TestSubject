package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.data.model.CA
import app.aaps.core.data.model.IDs
import app.aaps.core.data.model.WarsawFpuCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ECarbsAntiStackingTest {

    private val now = 1_700_000_000_000L

    @Test
    fun `applyLateFatSmbFloor adds 0_1 U when lateFatRiseFlag true and no eCarbs active`() {
        val result = applyLateFatSmbFloor(
            currentResult = 0.0f,
            lateFatRiseFlag = true,
            hasActiveOrFutureECarbs = false,
            bg = 155.0,
            delta = 1.5f
        )
        assertEquals(0.1f, result, 0.0001f)
    }

    @Test
    fun `applyLateFatSmbFloor is suppressed when AIMI eCarbs window is active or future`() {
        val result = applyLateFatSmbFloor(
            currentResult = 0.0f,
            lateFatRiseFlag = true,
            hasActiveOrFutureECarbs = true,
            bg = 180.0,
            delta = 2.5f
        )
        assertEquals(0.0f, result, 0.0001f)
    }

    @Test
    fun `hasOptInFatProteinMetadata is strictly false when fallback flag is disabled`() {
        val meal = CA(
            timestamp = now - 2 * 3_600_000L,
            isValid = true,
            duration = 0L,
            amount = 40.0,
            notes = WarsawFpuCalculator.formatFatProteinMetadata(25.0, 30.0, "Steak dinner"),
            ids = IDs()
        )
        assertFalse(
            hasOptInFatProteinMetadata(
                unexpandedCarbs = listOf(meal),
                nowMs = now,
                fallbackEnabled = false,
                hasActiveOrFutureECarbs = false
            )
        )
    }

    @Test
    fun `hasOptInFatProteinMetadata detects F_P metadata when enabled and no eCarbs active`() {
        val meal = CA(
            timestamp = now - 2 * 3_600_000L,
            isValid = true,
            duration = 0L,
            amount = 40.0,
            notes = WarsawFpuCalculator.formatFatProteinMetadata(25.0, 30.0, "Steak dinner"),
            ids = IDs()
        )
        assertTrue(
            hasOptInFatProteinMetadata(
                unexpandedCarbs = listOf(meal),
                nowMs = now,
                fallbackEnabled = true,
                hasActiveOrFutureECarbs = false
            )
        )
    }

    @Test
    fun `hasOptInFatProteinMetadata stays false when AIMI eCarbs tail is active even if enabled`() {
        val fpMeal = CA(
            timestamp = now - 2 * 3_600_000L,
            isValid = true,
            duration = 0L,
            amount = 40.0,
            notes = WarsawFpuCalculator.formatFatProteinMetadata(25.0, 30.0, "Steak"),
            ids = IDs()
        )
        val activeECarbs = CA(
            timestamp = now - 60 * 60_000L, // already started 1 h ago
            isValid = true,
            duration = 3 * 3_600_000L, // 2 h tail still remaining
            amount = 30.0,
            notes = WarsawFpuCalculator.formatECarbsNote(25.0, 30.0, "Steak"),
            ids = IDs()
        )
        assertFalse(
            hasOptInFatProteinMetadata(
                unexpandedCarbs = listOf(fpMeal, activeECarbs),
                nowMs = now,
                fallbackEnabled = true,
                hasActiveOrFutureECarbs = WarsawFpuCalculator.hasActiveOrFutureECarbs(
                    listOf(fpMeal, activeECarbs),
                    now,
                    requireMarker = true
                )
            )
        )
    }
}
