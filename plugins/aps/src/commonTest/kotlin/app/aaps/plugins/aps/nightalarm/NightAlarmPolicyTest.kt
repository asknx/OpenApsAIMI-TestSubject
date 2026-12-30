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
    fun scenarioD_outsideOvernightWindow_detectsSilentlyUnless24x7Enabled() {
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

        val outside = policy.evaluate(NightAlarmConfig(ignoreWindow24x7 = false), input)
        assertEquals(AlarmLevel.CRITICAL_SIREN, outside.level)
        assertEquals(AlarmDeliveryMode.SILENT_BACKUP_PUSH, outside.deliveryMode)
        assertFalse(outside.sirenWindowActive)
        assertFalse(outside.shouldRingNow)
        assertTrue(outside.shouldShowNotification)
        assertTrue(outside.faultReasons.contains(NightAlarmReason.CONSECUTIVE_DELIVERY_FAILURES))
        assertTrue(outside.escalationReasons.contains(NightAlarmReason.BG_ABOVE_CEILING))

        val inside24x7 = policy.evaluate(NightAlarmConfig(ignoreWindow24x7 = true), input)
        assertEquals(AlarmLevel.CRITICAL_SIREN, inside24x7.level)
        assertEquals(AlarmDeliveryMode.CRITICAL_SIREN, inside24x7.deliveryMode)
        assertTrue(inside24x7.sirenWindowActive)
        assertTrue(inside24x7.shouldRingNow)
    }

    @Test
    fun disabledModule_suppressesDetectionNotificationsAndSiren() {
        val policy = NightAlarmPolicy()
        val decision = policy.evaluate(
            config = NightAlarmConfig(enabled = false, ignoreWindow24x7 = true),
            input = NightAlarmEvaluationInput(
                nowMs = baseTimeMs,
                localMinuteOfDay = 2 * 60,
                health = healthySnapshot(consecutiveFailures = 4, lastAttemptPartial = true, minutesSinceLastResponse = 30.0, reservoirUnits = 1.0),
                bgMgdl = 260.0,
                delta5mMgdl = 10.0,
                bgTimestampMs = baseTimeMs - 25 * minMs,
                expectedHourlyInsulinUnits = 1.0
            )
        )
        assertEquals(AlarmLevel.NONE, decision.level)
        assertEquals(AlarmDeliveryMode.NONE, decision.deliveryMode)
        assertFalse(decision.shouldRingNow)
        assertFalse(decision.shouldShowNotification)
        assertTrue(decision.allReasons.isEmpty())
    }

    @Test
    fun ignoreWindow24x7_onlySoundsSirenWhenCriticalCriteriaMet() {
        val policy = NightAlarmPolicy()
        val cfg = NightAlarmConfig(ignoreWindow24x7 = true)
        val calmFault = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(
                nowMs = baseTimeMs,
                localMinuteOfDay = 14 * 60,
                health = healthySnapshot(consecutiveFailures = 2),
                bgMgdl = 140.0,
                delta5mMgdl = 0.0,
                bgTimestampMs = baseTimeMs - minMs,
                expectedHourlyInsulinUnits = 1.0
            )
        )
        assertEquals(AlarmLevel.SOFT_PUSH, calmFault.level)
        assertEquals(AlarmDeliveryMode.SOFT_PUSH, calmFault.deliveryMode)
        assertFalse(calmFault.shouldRingNow)
        assertTrue(calmFault.shouldShowNotification)
    }

    @Test
    fun windowWrapAndRemainingMinutes_workAcrossMidnightAndEqualStartEnd() {
        val cfg = NightAlarmConfig(windowStartHour = 23, windowStartMinute = 0, windowEndHour = 11, windowEndMinute = 0)
        assertFalse(cfg.isWithinWindow(22 * 60 + 59))
        assertTrue(cfg.isWithinWindow(23 * 60))
        assertTrue(cfg.isWithinWindow(23 * 60 + 59))
        assertTrue(cfg.isWithinWindow(0))
        assertTrue(cfg.isWithinWindow(10 * 60 + 59))
        assertFalse(cfg.isWithinWindow(11 * 60))
        assertEquals(12 * 60, cfg.remainingWindowMinutes(23 * 60))
        assertEquals(6 * 60, cfg.remainingWindowMinutes(5 * 60))
        assertEquals(0, cfg.remainingWindowMinutes(14 * 60))
        assertEquals(NightAlarmConfig.DEFAULT_24X7_FORECAST_MINUTES, cfg.forecastHorizonMinutes(14 * 60))
        assertEquals(6 * 60, cfg.forecastHorizonMinutes(5 * 60))

        val sameDay = NightAlarmConfig(windowStartHour = 1, windowStartMinute = 0, windowEndHour = 7, windowEndMinute = 0)
        assertFalse(sameDay.isWithinWindow(0))
        assertTrue(sameDay.isWithinWindow(2 * 60))
        assertFalse(sameDay.isWithinWindow(7 * 60))

        val equal24h = NightAlarmConfig(windowStartHour = 8, windowStartMinute = 0, windowEndHour = 8, windowEndMinute = 0)
        assertTrue(equal24h.isWithinWindow(0))
        assertTrue(equal24h.isWithinWindow(8 * 60))
        assertTrue(equal24h.isWithinWindow(20 * 60))
        assertEquals(NightAlarmConfig.DEFAULT_24X7_FORECAST_MINUTES, equal24h.remainingWindowMinutes(12 * 60))
        assertEquals(NightAlarmConfig.DEFAULT_24X7_FORECAST_MINUTES, equal24h.forecastHorizonMinutes(12 * 60))
    }

    @Test
    fun daytimeForecast_uses24x7HorizonInsteadOfZero() {
        val policy = NightAlarmPolicy()
        val cfg = NightAlarmConfig(
            ignoreWindow24x7 = false,
            windowStartHour = 23,
            windowEndHour = 11,
            reservoirForecastEnabled = true,
            reservoirSafetyMarginHours = 0,
            reservoirMinFloorUnits = 0.0
        )
        // 14:00 outside window, 0h margin, 1.0 U/h -> horizon must be 8h (8.0 U), NOT 0h
        val shortage = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(
                nowMs = baseTimeMs,
                localMinuteOfDay = 14 * 60,
                health = healthySnapshot(reservoirUnits = 7.5, reservoirInitialized = true, reservoirAgeMinutes = 2.0),
                bgMgdl = 130.0,
                delta5mMgdl = 0.0,
                bgTimestampMs = baseTimeMs - minMs,
                expectedHourlyInsulinUnits = 1.0
            )
        )
        assertEquals(AlarmLevel.SOFT_PUSH, shortage.level)
        assertEquals(AlarmDeliveryMode.SILENT_BACKUP_PUSH, shortage.deliveryMode)
        assertFalse(shortage.shouldRingNow)
        assertEquals(8.0, shortage.requiredReservoirUnits)
        assertTrue(shortage.faultReasons.contains(NightAlarmReason.RESERVOIR_LOW_FORECAST))

        val sufficient = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(
                nowMs = baseTimeMs + minMs,
                localMinuteOfDay = 14 * 60 + 1,
                health = healthySnapshot(reservoirUnits = 8.5, reservoirInitialized = true, reservoirAgeMinutes = 2.0),
                bgMgdl = 130.0,
                delta5mMgdl = 0.0,
                bgTimestampMs = baseTimeMs,
                expectedHourlyInsulinUnits = 1.0
            )
        )
        assertEquals(AlarmLevel.NONE, sufficient.level)
        assertEquals(8.0, sufficient.requiredReservoirUnits)
    }

    @Test
    fun daytimeAllFaultTypes_detectSilentlyWithoutTreatingTimeoutAsOcclusion() {
        val cfg = NightAlarmConfig(ignoreWindow24x7 = false, staleCgmFallbackMinutes = 15, pumpTimeoutMinutes = 15)

        // Timeout alone with calm BG -> SOFT_PUSH severity, SILENT_BACKUP_PUSH delivery, no siren
        val timeoutOnly = NightAlarmPolicy().evaluate(
            cfg,
            NightAlarmEvaluationInput(
                nowMs = baseTimeMs,
                localMinuteOfDay = 15 * 60,
                health = healthySnapshot(consecutiveFailures = 0, minutesSinceLastResponse = 16.0),
                bgMgdl = 120.0,
                delta5mMgdl = 0.0,
                bgTimestampMs = baseTimeMs - 2 * minMs,
                expectedHourlyInsulinUnits = 1.0
            )
        )
        assertEquals(AlarmLevel.SOFT_PUSH, timeoutOnly.level)
        assertEquals(AlarmDeliveryMode.SILENT_BACKUP_PUSH, timeoutOnly.deliveryMode)
        assertFalse(timeoutOnly.shouldRingNow)
        assertEquals(listOf(NightAlarmReason.PUMP_TIMEOUT), timeoutOnly.faultReasons)
        assertTrue(timeoutOnly.escalationReasons.isEmpty())

        // Partial delivery with stale CGM -> CRITICAL_SIREN severity, SILENT_BACKUP_PUSH delivery
        val partialStale = NightAlarmPolicy().evaluate(
            cfg,
            NightAlarmEvaluationInput(
                nowMs = baseTimeMs,
                localMinuteOfDay = 15 * 60,
                health = healthySnapshot(consecutiveFailures = 1, lastAttemptPartial = true),
                bgMgdl = 120.0,
                delta5mMgdl = 0.0,
                bgTimestampMs = baseTimeMs - 20 * minMs,
                expectedHourlyInsulinUnits = 1.0
            )
        )
        assertEquals(AlarmLevel.CRITICAL_SIREN, partialStale.level)
        assertEquals(AlarmDeliveryMode.SILENT_BACKUP_PUSH, partialStale.deliveryMode)
        assertFalse(partialStale.shouldRingNow)
        assertTrue(partialStale.faultReasons.contains(NightAlarmReason.PARTIAL_DELIVERY))
        assertTrue(partialStale.escalationReasons.contains(NightAlarmReason.STALE_CGM_WITH_FAULT))

        // Reservoir below floor with high rising BG -> CRITICAL_SIREN severity, SILENT_BACKUP_PUSH
        val floorRising = NightAlarmPolicy().evaluate(
            cfg,
            NightAlarmEvaluationInput(
                nowMs = baseTimeMs,
                localMinuteOfDay = 15 * 60,
                health = healthySnapshot(reservoirUnits = 3.0, reservoirInitialized = true, reservoirAgeMinutes = 2.0),
                bgMgdl = 195.0,
                delta5mMgdl = 4.0,
                bgTimestampMs = baseTimeMs - minMs,
                expectedHourlyInsulinUnits = 1.0
            )
        )
        assertEquals(AlarmLevel.CRITICAL_SIREN, floorRising.level)
        assertEquals(AlarmDeliveryMode.SILENT_BACKUP_PUSH, floorRising.deliveryMode)
        assertFalse(floorRising.shouldRingNow)
        assertTrue(floorRising.faultReasons.contains(NightAlarmReason.RESERVOIR_BELOW_FLOOR))
        assertTrue(floorRising.escalationReasons.contains(NightAlarmReason.BG_HIGH_RISING))
    }

    @Test
    fun daytimePushDoesNotCountAsRung_andEnteringWindowRingsImmediately() {
        val policy = NightAlarmPolicy()
        val cfg = NightAlarmConfig(windowStartHour = 23, windowEndHour = 11, ignoreWindow24x7 = false)
        val fault = healthySnapshot(consecutiveFailures = 2)

        val dayDecision = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs, 22 * 60 + 55, fault, 200.0, 3.0, baseTimeMs - minMs, 1.0)
        )
        assertEquals(AlarmDeliveryMode.SILENT_BACKUP_PUSH, dayDecision.deliveryMode)
        assertFalse(dayDecision.shouldRingNow)
        assertTrue(dayDecision.shouldShowNotification)

        // Window starts with NO new pump failure -> must ring immediately
        val nightDecision = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs + 5 * minMs, 23 * 60, fault, 200.0, 3.0, baseTimeMs + 4 * minMs, 1.0)
        )
        assertEquals(AlarmDeliveryMode.CRITICAL_SIREN, nightDecision.deliveryMode)
        assertTrue(nightDecision.shouldRingNow)
    }

    @Test
    fun modeTransitions_preserveAckAndSnooze_andGlobalMuteIsNotExplicitAck() {
        val policy = NightAlarmPolicy()
        val cfg = NightAlarmConfig(windowStartHour = 23, windowEndHour = 11, repeatIntervalMinutes = 2, snoozeDurationMinutes = 15)
        val fault = healthySnapshot(consecutiveFailures = 2)

        // 1. Global Mute silences audio WITHOUT setting ACK and keeps notification visible
        val active = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs, 2 * 60, fault, 200.0, 3.0, baseTimeMs - minMs, 1.0)
        )
        assertTrue(active.shouldRingNow)
        policy.mute(baseTimeMs, cfg)

        val muted = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs + 5 * minMs, 2 * 60 + 5, fault, 200.0, 3.0, baseTimeMs + 4 * minMs, 1.0)
        )
        assertFalse(muted.shouldRingNow)
        assertFalse(muted.isAcked)
        assertTrue(muted.isMuted)
        assertTrue(muted.shouldShowNotification)
        assertEquals(baseTimeMs + 15 * minMs, muted.mutedUntilMs)

        // After mute expires -> re-arms automatically
        val afterMute = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs + 16 * minMs, 2 * 60 + 16, fault, 200.0, 3.0, baseTimeMs + 15 * minMs, 1.0)
        )
        assertFalse(afterMute.isMuted)
        assertTrue(afterMute.shouldRingNow)

        // 2. Explicit ACK survives exiting and re-entering the siren window
        policy.acknowledge(baseTimeMs + 16 * minMs)
        val exitedAcked = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs + 17 * minMs, 12 * 60, fault, 200.0, 3.0, baseTimeMs + 16 * minMs, 1.0)
        )
        assertEquals(AlarmDeliveryMode.SILENT_BACKUP_PUSH, exitedAcked.deliveryMode)
        assertTrue(exitedAcked.isAcked)
        assertFalse(exitedAcked.shouldShowNotification)

        val reenteredAcked = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs + 18 * minMs, 23 * 60, fault, 200.0, 3.0, baseTimeMs + 17 * minMs, 1.0)
        )
        assertEquals(AlarmDeliveryMode.CRITICAL_SIREN, reenteredAcked.deliveryMode)
        assertTrue(reenteredAcked.isAcked)
        assertFalse(reenteredAcked.shouldRingNow)

        // 3. New reason (PUMP_TIMEOUT) breaks through prior ACK
        val withTimeout = healthySnapshot(consecutiveFailures = 2, minutesSinceLastResponse = 20.0)
        val newReason = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs + 19 * minMs, 23 * 60 + 1, withTimeout, 200.0, 3.0, baseTimeMs + 18 * minMs, 1.0)
        )
        assertFalse(newReason.isAcked)
        assertTrue(newReason.shouldRingNow)
        assertTrue(newReason.faultReasons.contains(NightAlarmReason.PUMP_TIMEOUT))

        // 4. Snooze survives temporary exit/re-entry until expiry
        policy.snooze(baseTimeMs + 19 * minMs, cfg)
        val exitedSnoozed = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs + 20 * minMs, 12 * 60, withTimeout, 200.0, 3.0, baseTimeMs + 19 * minMs, 1.0)
        )
        assertFalse(exitedSnoozed.shouldRingNow)
        assertFalse(exitedSnoozed.shouldShowNotification)

        val reenteredSnoozed = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs + 21 * minMs, 23 * 60 + 5, withTimeout, 200.0, 3.0, baseTimeMs + 20 * minMs, 1.0)
        )
        assertFalse(reenteredSnoozed.shouldRingNow)

        // 5. Recovery clears ACK/Snooze/Mute completely
        val recovered = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs + 22 * minMs, 23 * 60 + 6, healthySnapshot(), 130.0, 0.0, baseTimeMs + 21 * minMs, 1.0)
        )
        assertEquals(AlarmLevel.NONE, recovered.level)
        assertFalse(policy.isAcked())
        assertEquals(null, policy.snoozedUntil())
        assertEquals(null, policy.mutedUntil())
    }

    @Test
    fun backwardClockJump_doesNotStallRepeatSnoozeOrMute() {
        val policy = NightAlarmPolicy()
        val cfg = NightAlarmConfig(repeatIntervalMinutes = 2, snoozeDurationMinutes = 15)
        val fault = healthySnapshot(consecutiveFailures = 2)

        val first = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs, 2 * 60, fault, 200.0, 3.0, baseTimeMs - minMs, 1.0)
        )
        assertTrue(first.shouldRingNow)
        policy.markRang(baseTimeMs)

        // Clock jumps backward 10 minutes -> must not block ringing forever
        val afterBackwardJump = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(baseTimeMs - 10 * minMs, 1 * 60 + 50, fault, 200.0, 3.0, baseTimeMs - 11 * minMs, 1.0)
        )
        assertTrue(afterBackwardJump.shouldRingNow)

        // Snooze, then clock jumps backward 1 hour -> snoozedUntil clamped to now + 15 min
        policy.snooze(baseTimeMs, cfg)
        val jumpedTime = baseTimeMs - 60 * minMs
        val clamped = policy.evaluate(
            cfg,
            NightAlarmEvaluationInput(jumpedTime, 1 * 60, fault, 200.0, 3.0, jumpedTime - minMs, 1.0)
        )
        assertFalse(clamped.shouldRingNow)
        assertEquals(jumpedTime + 15 * minMs, clamped.snoozedUntilMs)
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
