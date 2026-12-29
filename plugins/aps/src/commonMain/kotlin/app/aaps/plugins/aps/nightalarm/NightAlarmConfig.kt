package app.aaps.plugins.aps.nightalarm

import kotlin.math.roundToInt

/**
 * Complete user-configurable settings for Night Alarm Policy & Escalation Engine.
 * All BG values are stored canonically in mg/dL; UI converts to/from mmol/L based on user units.
 * No policy threshold is hardcoded inside the engine.
 */
data class NightAlarmConfig(
    val enabled: Boolean = true,
    val ignoreWindow24x7: Boolean = false,
    val windowStartHour: Int = 23,
    val windowStartMinute: Int = 0,
    val windowEndHour: Int = 11,
    val windowEndMinute: Int = 0,
    val bgRiseThresholdMgdl: Double = 180.0,       // 10.0 mmol/L
    val minRiseDeltaMgdl: Double = 1.8,            // ~0.1 mmol/L per 5 min
    val hardBgCeilingMgdl: Double = 225.0,         // 12.5 mmol/L
    val consecutiveFailuresForFault: Int = 2,
    val pumpTimeoutMinutes: Int = 15,
    val staleCgmFallbackMinutes: Int = 15,         // 0 = disabled
    val reservoirForecastEnabled: Boolean = true,
    val reservoirSafetyMarginHours: Int = 2,
    val reservoirMinFloorUnits: Double = 5.0,
    val forceSpeakerWithBluetooth: Boolean = true,
    val autoBoostAlarmVolume: Boolean = true,
    val targetAlarmVolumePercent: Int = 90,
    val repeatIntervalMinutes: Int = 2,
    val snoozeDurationMinutes: Int = 15,
    val partialDeliveryEpsilonUnits: Double = 0.025
) {
    val startMinuteOfDay: Int
        get() = windowStartHour.coerceIn(0, 23) * 60 + windowStartMinute.coerceIn(0, 59)

    val endMinuteOfDay: Int
        get() = windowEndHour.coerceIn(0, 23) * 60 + windowEndMinute.coerceIn(0, 59)

    /**
     * Returns true when [minuteOfDay] (0..1439, local device timezone) falls inside the active
     * night window, or when [ignoreWindow24x7] is enabled.
     * Supports overnight windows crossing midnight (e.g. 23:00 -> 11:00) and same-day windows.
     * Equal start and end means full 24h coverage.
     */
    fun isWithinWindow(minuteOfDay: Int): Boolean {
        if (ignoreWindow24x7) return true
        val m = minuteOfDay.coerceIn(0, MINUTES_PER_DAY - 1)
        val start = startMinuteOfDay
        val end = endMinuteOfDay
        return when {
            start == end -> true
            start < end -> m in start until end
            else -> m >= start || m < end
        }
    }

    /**
     * Remaining minutes until the end of the current night window.
     * When [ignoreWindow24x7] is true or start == end, returns 8 hours (480 min) as a sensible
     * horizon for the reservoir forecast calculation.
     */
    fun remainingWindowMinutes(minuteOfDay: Int): Int {
        if (!isWithinWindow(minuteOfDay)) return 0
        val start = startMinuteOfDay
        val end = endMinuteOfDay
        if (ignoreWindow24x7 || start == end) return DEFAULT_24X7_FORECAST_MINUTES
        val m = minuteOfDay.coerceIn(0, MINUTES_PER_DAY - 1)
        return if (m < end) {
            end - m
        } else {
            (MINUTES_PER_DAY - m) + end
        }
    }

    fun formatStartTime(): String = formatTime(windowStartHour, windowStartMinute)

    fun formatEndTime(): String = formatTime(windowEndHour, windowEndMinute)

    companion object {
        const val MINUTES_PER_DAY = 24 * 60
        const val DEFAULT_24X7_FORECAST_MINUTES = 8 * 60
        const val MGDL_TO_MMOL = 18.0182

        fun mgdlToMmol(mgdl: Double): Double =
            ((mgdl / MGDL_TO_MMOL) * 10.0).roundToInt() / 10.0

        fun mmolToMgdl(mmol: Double): Double =
            ((mmol * MGDL_TO_MMOL) * 10.0).roundToInt() / 10.0

        fun formatTime(hour: Int, minute: Int): String {
            val h = hour.coerceIn(0, 23).toString().padStart(2, '0')
            val m = minute.coerceIn(0, 59).toString().padStart(2, '0')
            return "$h:$m"
        }
    }
}
