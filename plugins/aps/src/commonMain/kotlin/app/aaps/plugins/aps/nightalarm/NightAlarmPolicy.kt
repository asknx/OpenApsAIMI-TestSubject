package app.aaps.plugins.aps.nightalarm

enum class AlarmLevel {
    NONE,
    SOFT_PUSH,
    CRITICAL_SIREN
}

enum class NightAlarmReason {
    CONSECUTIVE_DELIVERY_FAILURES,
    PARTIAL_DELIVERY,
    PUMP_TIMEOUT,
    RESERVOIR_BELOW_FLOOR,
    RESERVOIR_LOW_FORECAST,
    STALE_CGM_WITH_FAULT,
    BG_HIGH_RISING,
    BG_ABOVE_CEILING
}

data class NightAlarmEvaluationInput(
    val nowMs: Long,
    val localMinuteOfDay: Int,
    val health: DeliveryHealthSnapshot,
    val bgMgdl: Double?,
    val delta5mMgdl: Double?,
    val bgTimestampMs: Long?,
    /** Average hourly basal/consumption rate (U/h) for reservoir duration forecasting. */
    val expectedHourlyInsulinUnits: Double?
)

data class NightAlarmDecision(
    val level: AlarmLevel,
    val faultReasons: List<NightAlarmReason>,
    val escalationReasons: List<NightAlarmReason>,
    val shouldRingNow: Boolean,
    val isAcked: Boolean,
    val snoozedUntilMs: Long?,
    val estimatedReservoirHoursLeft: Double?,
    val requiredReservoirUnits: Double?,
    val cgmAgeMinutes: Double?
) {
    val allReasons: List<NightAlarmReason> get() = faultReasons + escalationReasons
}

/**
 * Pure Kotlin state machine implementing the Night Alarm Policy:
 * - Scenario A: Normal night (even BG 10–12 mmol/L while loop delivers SMB cleanly) -> NONE.
 * - Scenario B: Delivery/connection/reservoir fault + calm/stable BG -> SOFT_PUSH (Level 1).
 * - Scenario C: Fault + (BG >= rise threshold & rising OR BG >= hard ceiling OR stale CGM fallback) -> CRITICAL_SIREN (Level 2).
 * - Scenario D: Outside night window (and 24/7 disabled) -> NONE.
 *
 * Level 2 siren repeats every `repeatIntervalMinutes` until explicit [acknowledge] or [snooze]
 * (or until the underlying fault clears). Swipe must never call [acknowledge].
 */
class NightAlarmPolicy {

    private var ackedCurrentEpisode: Boolean = false
    private var snoozedUntilMs: Long? = null
    private var lastRingMs: Long? = null
    private var activeFaultSignature: Set<NightAlarmReason> = emptySet()

    fun evaluate(
        config: NightAlarmConfig,
        input: NightAlarmEvaluationInput
    ): NightAlarmDecision {
        if (!config.enabled || !config.isWithinWindow(input.localMinuteOfDay)) {
            clearEpisodeState()
            return NightAlarmDecision(
                level = AlarmLevel.NONE,
                faultReasons = emptyList(),
                escalationReasons = emptyList(),
                shouldRingNow = false,
                isAcked = false,
                snoozedUntilMs = null,
                estimatedReservoirHoursLeft = null,
                requiredReservoirUnits = null,
                cgmAgeMinutes = cgmAgeMinutes(input.nowMs, input.bgTimestampMs)
            )
        }

        val faultReasons = mutableListOf<NightAlarmReason>()
        val health = input.health

        // 1. Consecutive delivery / partial SMB failures
        if (health.consecutiveFailures >= config.consecutiveFailuresForFault.coerceAtLeast(1)) {
            faultReasons += NightAlarmReason.CONSECUTIVE_DELIVERY_FAILURES
        }
        if (health.lastAttemptPartial && health.consecutiveFailures >= 1) {
            faultReasons += NightAlarmReason.PARTIAL_DELIVERY
        }

        // 2. Wall-clock pump response timeout (catches abrupt lithium battery death)
        val timeoutMin = config.pumpTimeoutMinutes.coerceAtLeast(1).toDouble()
        val respAge = health.minutesSinceLastResponse
        if (respAge != null && respAge >= timeoutMin) {
            faultReasons += NightAlarmReason.PUMP_TIMEOUT
        }

        // 3. Smart reservoir depletion forecast (only on initialized & reasonably fresh reading)
        var estimatedHoursLeft: Double? = null
        var requiredUnits: Double? = null
        val resUnits = health.reservoirUnits
        val resAge = health.reservoirAgeMinutes
        val reservoirFresh = health.reservoirInitialized &&
            resUnits != null &&
            resAge != null &&
            resAge <= (config.pumpTimeoutMinutes.coerceAtLeast(15) * 4.0)

        if (config.reservoirForecastEnabled && reservoirFresh && resUnits != null) {
            val hourlyRate = input.expectedHourlyInsulinUnits?.takeIf { it > 0.0 }
            if (hourlyRate != null) {
                estimatedHoursLeft = resUnits / hourlyRate
                val remainingHours = config.remainingWindowMinutes(input.localMinuteOfDay) / 60.0
                val horizonHours = remainingHours + config.reservoirSafetyMarginHours.coerceAtLeast(0)
                requiredUnits = hourlyRate * horizonHours
                if (resUnits < requiredUnits) {
                    faultReasons += NightAlarmReason.RESERVOIR_LOW_FORECAST
                }
            }
            if (resUnits < config.reservoirMinFloorUnits.coerceAtLeast(0.0)) {
                faultReasons += NightAlarmReason.RESERVOIR_BELOW_FLOOR
            }
        }

        if (faultReasons.isEmpty()) {
            clearEpisodeState()
            return NightAlarmDecision(
                level = AlarmLevel.NONE,
                faultReasons = emptyList(),
                escalationReasons = emptyList(),
                shouldRingNow = false,
                isAcked = false,
                snoozedUntilMs = null,
                estimatedReservoirHoursLeft = estimatedHoursLeft,
                requiredReservoirUnits = requiredUnits,
                cgmAgeMinutes = cgmAgeMinutes(input.nowMs, input.bgTimestampMs)
            )
        }

        // Evaluate escalation criteria (BG rising above threshold, hard ceiling, or stale CGM blind mode)
        val escalationReasons = mutableListOf<NightAlarmReason>()
        val ageMin = cgmAgeMinutes(input.nowMs, input.bgTimestampMs)
        val cgmStaleFallbackEnabled = config.staleCgmFallbackMinutes > 0
        val isCgmStale = ageMin == null || (cgmStaleFallbackEnabled && ageMin >= config.staleCgmFallbackMinutes)

        if (cgmStaleFallbackEnabled && isCgmStale) {
            escalationReasons += NightAlarmReason.STALE_CGM_WITH_FAULT
        }

        val bg = input.bgMgdl
        val delta = input.delta5mMgdl
        val bgIsFreshForRule = bg != null && (ageMin == null || !cgmStaleFallbackEnabled || ageMin < config.staleCgmFallbackMinutes)
        if (bgIsFreshForRule) {
            if (bg >= config.hardBgCeilingMgdl) {
                escalationReasons += NightAlarmReason.BG_ABOVE_CEILING
            }
            if (bg >= config.bgRiseThresholdMgdl && delta != null && delta >= config.minRiseDeltaMgdl) {
                escalationReasons += NightAlarmReason.BG_HIGH_RISING
            }
        }

        val level = if (escalationReasons.isNotEmpty()) {
            AlarmLevel.CRITICAL_SIREN
        } else {
            AlarmLevel.SOFT_PUSH
        }

        // Reset ACK only if this is a strictly escalated or brand-new fault signature
        val signature = (faultReasons + escalationReasons).toSet()
        if (activeFaultSignature.isEmpty()) {
            activeFaultSignature = signature
        } else if (
            level == AlarmLevel.CRITICAL_SIREN &&
            escalationReasons.contains(NightAlarmReason.BG_ABOVE_CEILING) &&
            !activeFaultSignature.contains(NightAlarmReason.BG_ABOVE_CEILING)
        ) {
            // Crossing the hard ceiling breaks through a previous ACK for safety
            ackedCurrentEpisode = false
            snoozedUntilMs = null
            activeFaultSignature = signature
        } else {
            activeFaultSignature = signature
        }

        // Clear expired snooze
        val currentSnooze = snoozedUntilMs
        if (currentSnooze != null && input.nowMs >= currentSnooze) {
            snoozedUntilMs = null
        }

        val repeatMs = config.repeatIntervalMinutes.coerceAtLeast(1) * 60_000L
        val canRing = level == AlarmLevel.CRITICAL_SIREN &&
            !ackedCurrentEpisode &&
            snoozedUntilMs == null
        val shouldRingNow = canRing && (lastRingMs == null || (input.nowMs - lastRingMs!!) >= repeatMs)

        return NightAlarmDecision(
            level = level,
            faultReasons = faultReasons,
            escalationReasons = escalationReasons,
            shouldRingNow = shouldRingNow,
            isAcked = ackedCurrentEpisode,
            snoozedUntilMs = snoozedUntilMs,
            estimatedReservoirHoursLeft = estimatedHoursLeft,
            requiredReservoirUnits = requiredUnits,
            cgmAgeMinutes = ageMin
        )
    }

    fun markRang(nowMs: Long) {
        lastRingMs = nowMs
    }

    /** Explicit user acknowledgement via ACK button only. Never invoke on swipe. */
    fun acknowledge(nowMs: Long) {
        ackedCurrentEpisode = true
        snoozedUntilMs = null
        lastRingMs = nowMs
    }

    /** Temporary mute via explicit Snooze button. Re-arms automatically after snooze duration. */
    fun snooze(nowMs: Long, config: NightAlarmConfig) {
        val durationMs = config.snoozeDurationMinutes.coerceAtLeast(1) * 60_000L
        snoozedUntilMs = nowMs + durationMs
        lastRingMs = null
    }

    fun isAcked(): Boolean = ackedCurrentEpisode

    fun snoozedUntil(): Long? = snoozedUntilMs

    private fun clearEpisodeState() {
        ackedCurrentEpisode = false
        snoozedUntilMs = null
        lastRingMs = null
        activeFaultSignature = emptySet()
    }

    private fun cgmAgeMinutes(nowMs: Long, bgTimestampMs: Long?): Double? {
        if (bgTimestampMs == null || bgTimestampMs <= 0L) return null
        return ((nowMs - bgTimestampMs).coerceAtLeast(0L)) / 60_000.0
    }
}
