package app.aaps.plugins.aps.nightalarm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NightAlarmPolicyTest {

    private val baseTimeMs = 1_700_000_000_000L
    private val minMs = 60_000L

    private fun healthySnapshot(
        consecutiveFailures: Int = 0,
        lastAttemptPartial: Boolean = false,
        minutesSinceLastResponse: Double = 2.0,
        reservoirUnits: Double? = 80.0,
        reservoirInitialized: Boolean = true,
        reservoirAgeMinutes: Double? = 2.0
    ) = DeliveryHealthSnapshot(
        consecutiveFailures = consecutiveFailures,
        lastAttemptPartial = lastAttemptPartial,
        lastFailureKind = if (consecutiveFailures > 0) DeliveryAttemptKind.SMB else null,
        lastFailureReason = if (consecutiveFailures > 0) "error" else "",
        lastSuccessfulDeliveryMs = baseTimeMs - 2 * minMs,
        lastPumpResponseMs = baseTimeMs - (minutesSinceLastResponse * minMs).toLong(),
        lastDisconnectedMs = null,
        isCurrentlyDisconnected = false,
        minutesSinceLastResponse = minutesSinceLastResponse,
        minutesSinceLastDelivery = 2.0,
        reservoirUnits = reservoirUnits,
        reservoirUpdatedMs = baseTimeMs - ((reservoirAgeMinutes ?: 0.0) * minMs).toLong(),
        reservoirInitialized = reservoirInitialized,
        reservoirAgeMinutes = reservoirAgeMinutes
    )

    @Test
    fun scenarioA_normalNightEvenAt11To12Mmol_isNone() {
        val policy = NightAlarmPolicy()
        val config = NightAlarmConfig()
        val decision = policy.evaluate(
            config = config,
            input = NightAlarmEvaluationInput(
                nowMs = baseTimeMs,
                localMinuteOfDay = 2 * 60, // 02:00
                health = healthySnapshot(consecutiveFailures = 0),
                bgMgdl = NightAlarmConfig.mmolToMgdl(11.5),
                delta5mMgdl = 3.0,
                bgTimestampMs = baseTimeMs - 2 * minMs,
                expectedHourlyInsulinUnits = 1.0
            )
        )
        assertEquals(AlarmLevel.NONE, decision.level)
        assertFalse(decision.shouldRingNow)
    }

    @Test
    fun scenarioB_faultWithCalmBg_isSoftPushOnly() {
        val policy = NightAlarmPolicy()
        val config = NightAlarmConfig()
        val decision = policy.evaluate(
            config = config,
            input = NightAlarmEvaluationInput(
                nowMs = baseTimeMs,
                localMinuteOfDay = 3 * 60,
                health = healthySnapshot(consecutiveFailures = 2),
                bgMgdl = NightAlarmConfig.mmolToMgdl(8.5),
                delta5mMgdl = 0.0,
                bgTimestampMs = baseTimeMs - 2 * minMs,
                expectedHourlyInsulinUnits = 1.0
            )
        )
        assertEquals(AlarmLevel.SOFT_PUSH, decision.level)
        assertFalse(decision.shouldRingNow)
        assertTrue(decision.faultReasons.contains(NightAlarmReason.CONSECUTIVE_DELIVERY_FAILURES))
    }

    @Test
    fun scenarioC1_faultWithHighRisingBg_escalatesToCriticalSiren() {
        val policy = NightAlarmPolicy()
        val config = NightAlarmConfig(
            bgRiseThresholdMgdl = NightAlarmConfig.mmolToMgdl(10.0),
            minRiseDeltaMgdl = NightAlarmConfig.mmolToMgdl(0.1)
        )
        val decision = policy.evaluate(
            config = config,
            input = NightAlarmEvaluationInput(
                nowMs = baseTimeMs,
                localMinuteOfDay = 1 * 60,
                health = healthySnapshot(consecutiveFailures = 2),
                bgMgdl = NightAlarmConfig.mmolToMgdl(10.2),
                delta5mMgdl = NightAlarmConfig.mmolToMgdl(0.2),
                bgTimestampMs = baseTimeMs - 3 * minMs,
                expectedHourlyInsulinUnits = 1.0
            )
        )
        assertEquals(AlarmLevel.CRITICAL_SIREN, decision.level)
        assertTrue(decision.shouldRingNow)
        assertTrue(decision.escalationReasons.contains(NightAlarmReason.BG_HIGH_RISING))
    }

    @Test
    fun scenarioC2_faultWithBgAboveHardCeilingEvenFalling_escalatesToCriticalSiren() {
        val policy = NightAlarmPolicy()
        val config = NightAlarmConfig(hardBgCeilingMgdl = 225.0)
        val decision = policy.evaluate(
            config = config,
            input = NightAlarmEvaluationInput(
                nowMs = baseTimeMs,
                localMinuteOfDay = 4 * 60,
                health = healthySnapshot(consecutiveFailures = 2),
                bgMgdl = 230.0,
                delta5mMgdl = -2.0,
                bgTimestampMs = baseTimeMs - 2 * minMs,
                expectedHourlyInsulinUnits = 1.0
            )
        )
        assertEquals(AlarmLevel.CRITICAL_SIREN, decision.level)
        assertTrue(decision.escalationReasons.contains(NightAlarmReason.BG_ABOVE_CEILING))
    }

    @Test
    fun scenarioC3_staleCgmBlindModeFallback_respectsConfig() {
        val policy = NightAlarmPolicy()
        val input = NightAlarmEvaluationInput(
            nowMs = baseTimeMs,
            localMinuteOfDay = 3 * 60,
            health = healthySnapshot(consecutiveFailures = 2),
            bgMgdl = 130.0,
            delta5mMgdl = 0.0,
            bgTimestampMs = baseTimeMs - 20 * minMs,
            expectedHourlyInsulinUnits = 1.0
        )

        val enabledDecision = policy.evaluate(NightAlarmConfig(staleCgmFallbackMinutes = 15), input)
        assertEquals(AlarmLevel.CRITICAL_SIREN, enabledDecision.level)
        assertTrue(enabledDecision.escalationReasons.contains(NightAlarmReason.STALE_CGM_WITH_FAULT))

        val disabledDecision = policy.evaluate(NightAlarmConfig(staleCgmFallbackMinutes = 0), input)
        assertEquals(AlarmLevel.SOFT_PUSH, disabledDecision.level)
    }

    @Test
    fun scenarioD_outsideOvernightWindow_isNoneUnless24x7Enabled() {
        val policy = NightAlarmPolicy()
        val input = NightAlarmEvaluationInput(
            nowMs = baseTimeMs,
            localMinuteOfDay = 14 * 60, // 14:00, outside 23:00..11:00
            health = healthySnapshot(consecutiveFailures = 3),
            bgMgdl = 240.0,
            delta5mMgdl = 5.0,
            bgTimestampMs = baseTimeMs - minMs,
            expectedHourlyInsulinUnits = 1.0
        )

        assertEquals(AlarmLevel.NONE, policy.evaluate(NightAlarmConfig(ignoreWindow24x7 = false), input).level)
        assertEquals(AlarmLevel.CRITICAL_SIREN, policy.evaluate(NightAlarmConfig(ignoreWindow24x7 = true), input).level)
    }

    @Test
    fun windowWrapAndRemainingMinutes_workAcrossMidnight() {
        val cfg = NightAlarmConfig(windowStartHour = 23, windowStartMinute = 0, windowEndHour = 11, windowEndMinute = 0)
        assertFalse(cfg.isWithinWindow(22 * 60 + 59))
        assertTrue(cfg.isWithinWindow(23 * 60))
        assertTrue(cfg.isWithinWindow(0))
        assertTrue(cfg.isWithinWindow(10 * 60 + 59))
        assertFalse(cfg.isWithinWindow(11 * 60))
        assertEquals(12 * 60, cfg.remainingWindowMinutes(23 * 60))
        assertEquals(6 * 60, cfg.remainingWindowMinutes(5 * 60))

        val sameDay = NightAlarmConfig(windowStartHour = 1, windowStartMinute = 0, windowEndHour = 7, windowEndMinute = 0)
        assertFalse(sameDay.isWithinWindow(0))
        assertTrue(sameDay.isWithinWindow(2 * 60))
        assertFalse(sameDay.isWithinWindow(7 * 60))
    }

    @Test
    fun reservoirForecast_triggersOnShortageAndIgnoresUninitializedOrStale() {
        val policy = NightAlarmPolicy()
        val cfg = NightAlarmConfig(
            windowStartHour = 23, windowEndHour = 11,
            reservoirForecastEnabled = true,
            reservoirSafetyMarginHours = 2,
            reservoirMinFloorUnits = 5.0
        )

        // At 05:00 -> 6h remaining + 2h margin = 8h horizon * 1.0 U/h = 8.0 U needed
        val lowForecast = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(
                nowMs = baseTimeMs,
                localMinuteOfDay = 5 * 60,
                health = healthySnapshot(reservoirUnits = 7.0, reservoirInitialized = true, reservoirAgeMinutes = 2.0),
                bgMgdl = 130.0, delta5mMgdl = 0.0, bgTimestampMs = baseTimeMs - minMs,
                expectedHourlyInsulinUnits = 1.0
            )
        )
        assertEquals(AlarmLevel.SOFT_PUSH, lowForecast.level)
        assertTrue(lowForecast.faultReasons.contains(NightAlarmReason.RESERVOIR_LOW_FORECAST))

        // Uninitialized 0.0 before first StatusV1 -> MUST NOT alarm
        val uninit = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(
                nowMs = baseTimeMs,
                localMinuteOfDay = 5 * 60,
                health = healthySnapshot(reservoirUnits = 0.0, reservoirInitialized = false, reservoirAgeMinutes = null),
                bgMgdl = 130.0, delta5mMgdl = 0.0, bgTimestampMs = baseTimeMs - minMs,
                expectedHourlyInsulinUnits = 1.0
            )
        )
        assertEquals(AlarmLevel.NONE, uninit.level)

        // Stale reservoir reading -> MUST NOT raise false forecast alarm
        val stale = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(
                nowMs = baseTimeMs,
                localMinuteOfDay = 5 * 60,
                health = healthySnapshot(reservoirUnits = 2.0, reservoirInitialized = true, reservoirAgeMinutes = 120.0),
                bgMgdl = 130.0, delta5mMgdl = 0.0, bgTimestampMs = baseTimeMs - minMs,
                expectedHourlyInsulinUnits = 1.0
            )
        )
        assertEquals(AlarmLevel.NONE, stale.level)
    }

    @Test
    fun ackSnoozeRepeatAndCeilingBreakthrough_behaveCorrectly() {
        val policy = NightAlarmPolicy()
        val cfg = NightAlarmConfig(repeatIntervalMinutes = 2, snoozeDurationMinutes = 15, hardBgCeilingMgdl = 225.0)
        val fault = healthySnapshot(consecutiveFailures = 2)

        val d1 = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs, 2 * 60, fault, 190.0, 3.0, baseTimeMs - minMs, 1.0)
        )
        assertTrue(d1.shouldRingNow)
        policy.markRang(baseTimeMs)

        // Before repeat interval -> should not re-ring
        val d2 = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs + minMs, 2 * 60 + 1, fault, 192.0, 3.0, baseTimeMs, 1.0)
        )
        assertFalse(d2.shouldRingNow)

        // At repeat interval -> rings again
        val d3 = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs + 2 * minMs, 2 * 60 + 2, fault, 195.0, 3.0, baseTimeMs + minMs, 1.0)
        )
        assertTrue(d3.shouldRingNow)

        // Explicit ACK silences current rising episode
        policy.acknowledge(baseTimeMs + 2 * minMs)
        val dAck = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs + 10 * minMs, 2 * 60 + 10, fault, 200.0, 3.0, baseTimeMs + 9 * minMs, 1.0)
        )
        assertFalse(dAck.shouldRingNow)
        assertTrue(dAck.isAcked)

        // Crossing hard ceiling breaks through prior ACK for safety
        val dCeiling = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs + 12 * minMs, 2 * 60 + 12, fault, 230.0, 3.0, baseTimeMs + 11 * minMs, 1.0)
        )
        assertTrue(dCeiling.shouldRingNow)
        assertFalse(dCeiling.isAcked)

        // Snooze silences until duration expires
        policy.snooze(baseTimeMs + 12 * minMs, cfg)
        val dSnoozed = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs + 20 * minMs, 2 * 60 + 20, fault, 235.0, 3.0, baseTimeMs + 19 * minMs, 1.0)
        )
        assertFalse(dSnoozed.shouldRingNow)

        val dSnoozeExpired = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs + 28 * minMs, 2 * 60 + 28, fault, 235.0, 3.0, baseTimeMs + 27 * minMs, 1.0)
        )
        assertTrue(dSnoozeExpired.shouldRingNow)
    }

    @Test
    fun unitConversionHelpers_roundTripCleanly() {
        assertEquals(10.0, NightAlarmConfig.mgdlToMmol(180.0))
        assertEquals(12.5, NightAlarmConfig.mgdlToMmol(225.0))
        assertEquals(180.2, NightAlarmConfig.mmolToMgdl(10.0))
        assertEquals(225.2, NightAlarmConfig.mmolToMgdl(12.5))
    }
}
