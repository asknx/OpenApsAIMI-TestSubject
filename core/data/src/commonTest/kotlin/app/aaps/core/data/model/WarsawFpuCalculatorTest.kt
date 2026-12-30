package app.aaps.core.data.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WarsawFpuCalculatorTest {

    @Test
    fun calculate_basicWarsawFormula() {
        // 20g fat (180 kcal) + 30g protein (120 kcal) = 300 kcal = 3.0 FPU -> 30g eCarbs
        val result = WarsawFpuCalculator.calculate(
            fatGrams = 20.0,
            proteinGrams = 30.0,
            config = WarsawFpuConfig()
        )
        assertFalse(result.belowThreshold)
        assertEquals(300.0, result.kcalFromFatProtein, 0.001)
        assertEquals(3.0, result.fpuUnits, 0.001)
        assertEquals(30, result.eCarbsGrams)
        assertEquals(60, result.delayMinutes)
        assertEquals(300, result.durationMinutes) // 3.0 FPU -> 5h = 300 min
        assertFalse(result.wasClampedToMax)
        assertFalse(result.usedLlmTiming)
    }

    @Test
    fun calculate_belowThresholdReturnsZeroECarbs() {
        // 5g fat (45) + 10g protein (40) = 85 kcal = 0.85 FPU < 1.0 threshold
        val result = WarsawFpuCalculator.calculate(fatGrams = 5.0, proteinGrams = 10.0)
        assertTrue(result.belowThreshold)
        assertEquals(0, result.eCarbsGrams)
        assertEquals(0, result.delayMinutes)
        assertEquals(0, result.durationMinutes)
    }

    @Test
    fun calculate_appliesFactorPercentAndClampsToMax() {
        val cfg = WarsawFpuConfig(factorPercent = 80, maxECarbsGrams = 50)
        // 50g fat (450) + 50g protein (200) = 650 kcal = 6.5 FPU * 10 * 0.8 = 52g -> clamped to 50g
        val result = WarsawFpuCalculator.calculate(fatGrams = 50.0, proteinGrams = 50.0, config = cfg)
        assertTrue(result.wasClampedToMax)
        assertEquals(50, result.eCarbsGrams)
    }

    @Test
    fun calculate_usesLlmTimingClampedAndRoundedTo15Min() {
        val cfg = WarsawFpuConfig(
            minDelayMin = 30,
            maxDelayMin = 120,
            minDurationMin = 60,
            maxDurationMin = 360,
            useLlmTiming = true
        )
        val result = WarsawFpuCalculator.calculate(
            fatGrams = 20.0,
            proteinGrams = 20.0,
            config = cfg,
            llmDelayMin = 200, // clamped to 120
            llmDurationMin = 197 // rounded to 195
        )
        assertTrue(result.usedLlmTiming)
        assertEquals(120, result.delayMinutes)
        assertEquals(195, result.durationMinutes)
    }

    @Test
    fun calculate_ignoresLlmTimingWhenDisabled() {
        val cfg = WarsawFpuConfig(defaultDelayMin = 75, useLlmTiming = false)
        val result = WarsawFpuCalculator.calculate(
            fatGrams = 15.0,
            proteinGrams = 20.0,
            config = cfg,
            llmDelayMin = 150,
            llmDurationMin = 420
        )
        assertFalse(result.usedLlmTiming)
        assertEquals(75, result.delayMinutes)
        assertEquals(240, result.durationMinutes) // 2.15 FPU -> classic Warsaw 240 min
    }

    @Test
    fun effectiveDelayMinutes_clampsToZeroWhenCarbTimeNegative() {
        val res = WarsawFpuCalculator.effectiveDelayMinutes(baseDelayMin = 60, carbTimeOffsetMin = -90)
        assertEquals(0, res.effectiveDelayMin)
        assertTrue(res.wasClampedToZero)

        val ok = WarsawFpuCalculator.effectiveDelayMinutes(baseDelayMin = 90, carbTimeOffsetMin = -30)
        assertEquals(60, ok.effectiveDelayMin)
        assertFalse(ok.wasClampedToZero)
    }

    @Test
    fun hasActiveOrFutureECarbs_detectsTailAfterStart() {
        val now = 1_700_000_000_000L
        val activeTail = CA(
            timestamp = now - 60 * 60_000L, // started 1h ago
            isValid = true,
            duration = 3 * 3_600_000L, // 3h duration -> 2h tail left
            amount = 30.0,
            notes = WarsawFpuCalculator.formatECarbsNote(20.0, 25.0, "Pizza"),
            ids = IDs()
        )
        val finished = CA(
            timestamp = now - 4 * 3_600_000L,
            isValid = true,
            duration = 3 * 3_600_000L,
            amount = 30.0,
            notes = WarsawFpuCalculator.formatECarbsNote(20.0, 25.0, "Old Pizza"),
            ids = IDs()
        )
        val unmarked = CA(
            timestamp = now + 30 * 60_000L,
            isValid = true,
            duration = 3 * 3_600_000L,
            amount = 20.0,
            notes = "Manual carbs",
            ids = IDs()
        )

        assertTrue(WarsawFpuCalculator.hasActiveOrFutureECarbs(listOf(activeTail), now, requireMarker = true))
        assertFalse(WarsawFpuCalculator.hasActiveOrFutureECarbs(listOf(finished), now, requireMarker = true))
        assertFalse(WarsawFpuCalculator.hasActiveOrFutureECarbs(listOf(unmarked), now, requireMarker = true))
        assertTrue(WarsawFpuCalculator.hasActiveOrFutureECarbs(listOf(unmarked), now, requireMarker = false))

        // 2h out of 3h remaining on 30g => 20g remaining
        assertEquals(20.0, WarsawFpuCalculator.remainingFutureTailGrams(listOf(activeTail, finished), now), 0.001)
    }

    @Test
    fun fatProteinMetadata_roundTripsFormattingAndParsing() {
        val note = WarsawFpuCalculator.formatFatProteinMetadata(18.5, 22.0, "AIMI Meal: Burger")
        assertTrue(WarsawFpuCalculator.hasFatProteinMetadata(note))
        assertFalse(WarsawFpuCalculator.hasECarbsMarker(note))
        val parsed = WarsawFpuCalculator.parseFatProteinMetadata(note)
        assertNotNull(parsed)
        assertEquals(18.5, parsed.first, 0.001)
        assertEquals(22.0, parsed.second, 0.001)
        assertNull(WarsawFpuCalculator.parseFatProteinMetadata("Plain carbs note"))
    }
}
