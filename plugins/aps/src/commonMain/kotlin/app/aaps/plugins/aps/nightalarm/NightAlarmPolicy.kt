package app.aaps.plugins.aps.nightalarm

enum class AlarmLevel {
    NONE,
    SOFT_PUSH,
    CRITICAL_SIREN
}

/**
 * How an evaluated event should be delivered to the user right now.
 * Separates detection & severity ([AlarmLevel]) from delivery schedule/audio routing.
 */
enum class AlarmDeliveryMode {
    NONE,
    /** Outside siren schedule (and `ignoreWindow24x7 == false`): quiet local notification only. */
    SILENT_BACKUP_PUSH,
    /** Inside siren schedule: fault detected without escalation criteria. */
    SOFT_PUSH,
    /** Inside siren schedule (or `ignoreWindow24x7 == true`): fault with escalation criteria. */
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
    val cgmAgeMinutes: Double?,
    val deliveryMode: AlarmDeliveryMode = when (level) {
        AlarmLevel.NONE -> AlarmDeliveryMode.NONE
        AlarmLevel.SOFT_PUSH -> AlarmDeliveryMode.SOFT_PUSH
        AlarmLevel.CRITICAL_SIREN -> AlarmDeliveryMode.CRITICAL_SIREN
    },
    val sirenWindowActive: Boolean = deliveryMode == AlarmDeliveryMode.SOFT_PUSH ||
        deliveryMode == AlarmDeliveryMode.CRITICAL_SIREN,
    val isMuted: Boolean = false,
    val mutedUntilMs: Long? = null,
    val shouldShowNotification: Boolean = deliveryMode != AlarmDeliveryMode.NONE &&
        !isAcked &&
        snoozedUntilMs == null
) {
    val allReasons: List<NightAlarmReason> get() = faultReasons + escalationReasons
}

/**
 * Pure Kotlin state machine implementing AIMI Backup Alerts (formerly Night Alarm Policy):
 * - When `config.enabled == false` -> NONE / no notification / no audio.
 * - When `config.enabled == true`, fault detection and severity evaluation run 24/7:
 *   - No fault (even BG 10–12 mmol/L while loop delivers cleanly) -> NONE.
 *   - Fault + calm/stable BG -> severity SOFT_PUSH.
 *   - Fault + (BG >= rise threshold & rising OR BG >= hard ceiling OR stale CGM fallback) -> severity CRITICAL_SIREN.
 * - Delivery mode depends on the siren schedule (`isWithinWindow` / `ignoreWindow24x7`):
 *   - Inside schedule (or `ignoreWindow24x7 == true`): SOFT_PUSH or CRITICAL_SIREN.
 *   - Outside schedule (and `ignoreWindow24x7 == false`): SILENT_BACKUP_PUSH (preserves visible
 *     severity and reasons with zero siren/sound/vibration/volume boost/speaker forcing).
 *
 * A silent daytime backup push never calls [markRang], so entering the siren window during an
 * active critical episode evaluates immediately (respecting explicit ACK, Snooze, and Mute).
 *
 * Explicit ACK breaks only via [acknowledge] (never swipe and never global Mute).
 * Global Mute ([mute]) silences audio temporarily without setting [isAcked].
 */
class NightAlarmPolicy {

    private var ackedCurrentEpisode: Boolean = false
    private var snoozedUntilMs: Long? = null
    private var mutedUntilMs: Long? = null
    private var lastRingMs: Long? = null
    private var lastEvaluationMs: Long? = null
    private var activeFaultSignature: Set<NightAlarmReason> = emptySet()
    private var previousLevel: AlarmLevel = AlarmLevel.NONE

    fun evaluate(
        config: NightAlarmConfig,
        input: NightAlarmEvaluationInput
    ): NightAlarmDecision {
        val cgmAge = cgmAgeMinutes(input.nowMs, input.bgTimestampMs)

        if (!config.enabled) {
            clearEpisodeState()
            lastEvaluationMs = input.nowMs
            return NightAlarmDecision(
                level = AlarmLevel.NONE,
                faultReasons = emptyList(),
                escalationReasons = emptyList(),
                shouldRingNow = false,
                isAcked = false,
                snoozedUntilMs = null,
                estimatedReservoirHoursLeft = null,
                requiredReservoirUnits = null,
                cgmAgeMinutes = cgmAge,
                deliveryMode = AlarmDeliveryMode.NONE,
                sirenWindowActive = false,
                isMuted = false,
                mutedUntilMs = null,
                shouldShowNotification = false
            )
        }

        val sirenWindowActive = config.isWithinWindow(input.localMinuteOfDay)
        val faultReasons = mutableListOf<NightAlarmReason>()
        val health = input.health

        // 1. Consecutive delivery / partial SMB failures
        if (health.consecutiveFailures >= config.consecutiveFailuresForFault.coerceAtLeast(1)) {
            faultReasons += NightAlarmReason.CONSECUTIVE_DELIVERY_FAILURES
        }
        if (health.lastAttemptPartial && health.consecutiveFailures >= 1) {
            faultReasons += NightAlarmReason.PARTIAL_DELIVERY
        }

        // 2. Wall-clock pump response timeout (does NOT assert occlusion or zero delivery)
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
                val remainingHours = config.forecastHorizonMinutes(input.localMinuteOfDay) / 60.0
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
            lastEvaluationMs = input.nowMs
            return NightAlarmDecision(
                level = AlarmLevel.NONE,
                faultReasons = emptyList(),
                escalationReasons = emptyList(),
                shouldRingNow = false,
                isAcked = false,
                snoozedUntilMs = null,
                estimatedReservoirHoursLeft = estimatedHoursLeft,
                requiredReservoirUnits = requiredUnits,
                cgmAgeMinutes = cgmAge,
                deliveryMode = AlarmDeliveryMode.NONE,
                sirenWindowActive = sirenWindowActive,
                isMuted = false,
                mutedUntilMs = null,
                shouldShowNotification = false
            )
        }

        // Evaluate escalation criteria (BG rising above threshold, hard ceiling, or stale CGM blind mode)
        val escalationReasons = mutableListOf<NightAlarmReason>()
        val cgmStaleFallbackEnabled = config.staleCgmFallbackMinutes > 0
        val isCgmStale = cgmAge == null || (cgmStaleFallbackEnabled && cgmAge >= config.staleCgmFallbackMinutes)

        if (cgmStaleFallbackEnabled && isCgmStale) {
            escalationReasons += NightAlarmReason.STALE_CGM_WITH_FAULT
        }

        val bg = input.bgMgdl
        val delta = input.delta5mMgdl
        val bgIsFreshForRule = bg != null && (cgmAge == null || !cgmStaleFallbackEnabled || cgmAge < config.staleCgmFallbackMinutes)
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

        val deliveryMode = when {
            !sirenWindowActive -> AlarmDeliveryMode.SILENT_BACKUP_PUSH
            level == AlarmLevel.CRITICAL_SIREN -> AlarmDeliveryMode.CRITICAL_SIREN
            else -> AlarmDeliveryMode.SOFT_PUSH
        }

        // Handle backward clock jumps so timers cannot stall indefinitely
        val snoozeDurationMs = config.snoozeDurationMinutes.coerceAtLeast(1) * 60_000L
        val prevEvalMs = lastEvaluationMs
        if (prevEvalMs != null && input.nowMs < prevEvalMs) {
            lastRingMs = null
            snoozedUntilMs?.let { until ->
                if (until - input.nowMs > snoozeDurationMs) snoozedUntilMs = input.nowMs + snoozeDurationMs
            }
            mutedUntilMs?.let { until ->
                if (until - input.nowMs > snoozeDurationMs) mutedUntilMs = input.nowMs + snoozeDurationMs
            }
        }
        lastEvaluationMs = input.nowMs

        // Re-arm on a brand-new reason, escalation from SOFT_PUSH to CRITICAL_SIREN, or hard ceiling breakthrough
        val signature = (faultReasons + escalationReasons).toSet()
        if (activeFaultSignature.isEmpty()) {
            activeFaultSignature = signature
        } else {
            val isNewCeiling = escalationReasons.contains(NightAlarmReason.BG_ABOVE_CEILING) &&
                !activeFaultSignature.contains(NightAlarmReason.BG_ABOVE_CEILING)
            val escalatedToCritical = previousLevel == AlarmLevel.SOFT_PUSH &&
                level == AlarmLevel.CRITICAL_SIREN
            val hasNewReason = !activeFaultSignature.containsAll(signature)

            if (isNewCeiling || escalatedToCritical || hasNewReason) {
                ackedCurrentEpisode = false
                snoozedUntilMs = null
                mutedUntilMs = null
                lastRingMs = null
            }
            activeFaultSignature = signature
        }
        previousLevel = level

        // Clear expired snooze and temporary global mute
        val currentSnooze = snoozedUntilMs
        if (currentSnooze != null && input.nowMs >= currentSnooze) {
            snoozedUntilMs = null
        }
        val currentMute = mutedUntilMs
        if (currentMute != null && input.nowMs >= currentMute) {
            mutedUntilMs = null
        }

        val isMuted = mutedUntilMs != null
        val repeatMs = config.repeatIntervalMinutes.coerceAtLeast(1) * 60_000L
        val canRing = deliveryMode == AlarmDeliveryMode.CRITICAL_SIREN &&
            !ackedCurrentEpisode &&
            snoozedUntilMs == null &&
            !isMuted
        val shouldRingNow = canRing && (
            lastRingMs == null ||
                input.nowMs < lastRingMs!! ||
                (input.nowMs - lastRingMs!!) >= repeatMs
            )
        val shouldShowNotification = deliveryMode != AlarmDeliveryMode.NONE &&
            !ackedCurrentEpisode &&
            snoozedUntilMs == null

        return NightAlarmDecision(
            level = level,
            faultReasons = faultReasons,
            escalationReasons = escalationReasons,
            shouldRingNow = shouldRingNow,
            isAcked = ackedCurrentEpisode,
            snoozedUntilMs = snoozedUntilMs,
            estimatedReservoirHoursLeft = estimatedHoursLeft,
            requiredReservoirUnits = requiredUnits,
            cgmAgeMinutes = cgmAge,
            deliveryMode = deliveryMode,
            sirenWindowActive = sirenWindowActive,
            isMuted = isMuted,
            mutedUntilMs = mutedUntilMs,
            shouldShowNotification = shouldShowNotification
        )
    }

    fun markRang(nowMs: Long) {
        lastRingMs = nowMs
    }

    /** Explicit user acknowledgement via ACK button only. Never invoke on swipe or global Mute. */
    fun acknowledge(nowMs: Long) {
        ackedCurrentEpisode = true
        snoozedUntilMs = null
        mutedUntilMs = null
        lastRingMs = nowMs
    }

    /** Temporary mute via explicit Snooze button. Re-arms automatically after snooze duration. */
    fun snooze(nowMs: Long, config: NightAlarmConfig) {
        val durationMs = config.snoozeDurationMinutes.coerceAtLeast(1) * 60_000L
        snoozedUntilMs = nowMs + durationMs
        mutedUntilMs = null
        lastRingMs = null
    }

    /**
     * Temporary audio silence triggered by global Mute (`EventMuteAllAlarms`).
     * Does NOT mark the episode as explicitly ACKed and preserves notification visibility.
     * Re-arms automatically after `snoozeDurationMinutes` if the fault is still active.
     */
    fun mute(nowMs: Long, config: NightAlarmConfig) {
        val durationMs = config.snoozeDurationMinutes.coerceAtLeast(1) * 60_000L
        mutedUntilMs = nowMs + durationMs
        lastRingMs = null
    }

    fun isAcked(): Boolean = ackedCurrentEpisode

    fun snoozedUntil(): Long? = snoozedUntilMs

    fun mutedUntil(): Long? = mutedUntilMs

    private fun clearEpisodeState() {
        ackedCurrentEpisode = false
        snoozedUntilMs = null
        mutedUntilMs = null
        lastRingMs = null
        activeFaultSignature = emptySet()
        previousLevel = AlarmLevel.NONE
    }

    private fun cgmAgeMinutes(nowMs: Long, bgTimestampMs: Long?): Double? {
        if (bgTimestampMs == null || bgTimestampMs <= 0L) return null
        return ((nowMs - bgTimestampMs).coerceAtLeast(0L)) / 60_000.0
    }
}
