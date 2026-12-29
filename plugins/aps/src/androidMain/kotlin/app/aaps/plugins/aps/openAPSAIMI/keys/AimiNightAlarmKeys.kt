package app.aaps.plugins.aps.openAPSAIMI.keys

import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.DoublePreferenceKey
import app.aaps.core.keys.interfaces.IntPreferenceKey
import app.aaps.core.keys.interfaces.PreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.aps.R
import app.aaps.plugins.aps.nightalarm.NightAlarmConfig

/**
 * Backup-exportable keys (`aimi_*` prefix is matched by [app.aaps.core.keys.ExportableKeys]).
 * BG values are always stored canonically in mg/dL; UI converts to/from mmol/L based on user units.
 */
enum class AimiNightAlarmBooleanKey(
    override val key: String,
    override val defaultValue: Boolean,
    override val title: TextRef,
    override val exportable: Boolean = true
) : BooleanPreferenceKey {
    Enabled(
        key = "aimi_night_alarm_enabled",
        defaultValue = true,
        title = TextRef.AndroidRes(R.string.night_alarm_enable_title)
    ),
    IgnoreWindow24x7(
        key = "aimi_night_alarm_ignore_window_24x7",
        defaultValue = false,
        title = TextRef.AndroidRes(R.string.night_alarm_24x7_title)
    ),
    ReservoirForecastEnabled(
        key = "aimi_night_alarm_reservoir_forecast_enabled",
        defaultValue = true,
        title = TextRef.AndroidRes(R.string.night_alarm_reservoir_forecast_title)
    ),
    ForceSpeakerWithBluetooth(
        key = "aimi_night_alarm_force_speaker_bt",
        defaultValue = true,
        title = TextRef.AndroidRes(R.string.night_alarm_force_speaker_title)
    ),
    AutoBoostAlarmVolume(
        key = "aimi_night_alarm_auto_boost_volume",
        defaultValue = true,
        title = TextRef.AndroidRes(R.string.night_alarm_auto_boost_title)
    )
}

enum class AimiNightAlarmIntKey(
    override val key: String,
    override val defaultValue: Int,
    override val min: Int,
    override val max: Int,
    override val title: TextRef,
    override val exportable: Boolean = true
) : IntPreferenceKey {
    WindowStartHour(
        key = "aimi_night_alarm_window_start_hour",
        defaultValue = 23,
        min = 0,
        max = 23,
        title = TextRef.AndroidRes(R.string.night_alarm_window_start_title)
    ),
    WindowStartMinute(
        key = "aimi_night_alarm_window_start_minute",
        defaultValue = 0,
        min = 0,
        max = 59,
        title = TextRef.AndroidRes(R.string.night_alarm_window_start_title)
    ),
    WindowEndHour(
        key = "aimi_night_alarm_window_end_hour",
        defaultValue = 11,
        min = 0,
        max = 23,
        title = TextRef.AndroidRes(R.string.night_alarm_window_end_title)
    ),
    WindowEndMinute(
        key = "aimi_night_alarm_window_end_minute",
        defaultValue = 0,
        min = 0,
        max = 59,
        title = TextRef.AndroidRes(R.string.night_alarm_window_end_title)
    ),
    ConsecutiveFailuresForFault(
        key = "aimi_night_alarm_consecutive_failures",
        defaultValue = 2,
        min = 1,
        max = 5,
        title = TextRef.AndroidRes(R.string.night_alarm_consecutive_failures_title)
    ),
    PumpTimeoutMinutes(
        key = "aimi_night_alarm_pump_timeout_min",
        defaultValue = 15,
        min = 5,
        max = 60,
        title = TextRef.AndroidRes(R.string.night_alarm_pump_timeout_title)
    ),
    StaleCgmFallbackMinutes(
        key = "aimi_night_alarm_stale_cgm_fallback_min",
        defaultValue = 15,
        min = 0,
        max = 60,
        title = TextRef.AndroidRes(R.string.night_alarm_stale_cgm_title)
    ),
    ReservoirSafetyMarginHours(
        key = "aimi_night_alarm_reservoir_margin_hours",
        defaultValue = 2,
        min = 0,
        max = 6,
        title = TextRef.AndroidRes(R.string.night_alarm_reservoir_margin_title)
    ),
    TargetAlarmVolumePercent(
        key = "aimi_night_alarm_target_volume_pct",
        defaultValue = 90,
        min = 30,
        max = 100,
        title = TextRef.AndroidRes(R.string.night_alarm_target_volume_title)
    ),
    RepeatIntervalMinutes(
        key = "aimi_night_alarm_repeat_interval_min",
        defaultValue = 2,
        min = 1,
        max = 15,
        title = TextRef.AndroidRes(R.string.night_alarm_repeat_interval_title)
    ),
    SnoozeDurationMinutes(
        key = "aimi_night_alarm_snooze_duration_min",
        defaultValue = 15,
        min = 5,
        max = 60,
        title = TextRef.AndroidRes(R.string.night_alarm_snooze_duration_title)
    )
}

enum class AimiNightAlarmDoubleKey(
    override val key: String,
    override val defaultValue: Double,
    override val min: Double,
    override val max: Double,
    override val title: TextRef,
    override val calculatedBySM: Boolean = false,
    override val exportable: Boolean = true
) : DoublePreferenceKey {
    BgRiseThresholdMgdl(
        key = "aimi_night_alarm_bg_rise_threshold_mgdl",
        defaultValue = 180.0,
        min = 100.0,
        max = 360.0,
        title = TextRef.AndroidRes(R.string.night_alarm_bg_rise_title)
    ),
    MinRiseDeltaMgdl(
        key = "aimi_night_alarm_min_rise_delta_mgdl",
        defaultValue = 1.8,
        min = 0.0,
        max = 20.0,
        title = TextRef.AndroidRes(R.string.night_alarm_min_delta_title)
    ),
    HardBgCeilingMgdl(
        key = "aimi_night_alarm_hard_bg_ceiling_mgdl",
        defaultValue = 225.0,
        min = 120.0,
        max = 450.0,
        title = TextRef.AndroidRes(R.string.night_alarm_hard_ceiling_title)
    ),
    ReservoirMinFloorUnits(
        key = "aimi_night_alarm_reservoir_min_floor_u",
        defaultValue = 5.0,
        min = 0.0,
        max = 30.0,
        title = TextRef.AndroidRes(R.string.night_alarm_reservoir_floor_title)
    )
}

object AimiNightAlarmKeys {
    val allKeys: List<PreferenceKey> =
        AimiNightAlarmBooleanKey.entries +
            AimiNightAlarmIntKey.entries +
            AimiNightAlarmDoubleKey.entries

    fun loadConfig(preferences: Preferences): NightAlarmConfig = NightAlarmConfig(
        enabled = preferences.get(AimiNightAlarmBooleanKey.Enabled),
        ignoreWindow24x7 = preferences.get(AimiNightAlarmBooleanKey.IgnoreWindow24x7),
        windowStartHour = preferences.get(AimiNightAlarmIntKey.WindowStartHour).coerceIn(0, 23),
        windowStartMinute = preferences.get(AimiNightAlarmIntKey.WindowStartMinute).coerceIn(0, 59),
        windowEndHour = preferences.get(AimiNightAlarmIntKey.WindowEndHour).coerceIn(0, 23),
        windowEndMinute = preferences.get(AimiNightAlarmIntKey.WindowEndMinute).coerceIn(0, 59),
        bgRiseThresholdMgdl = preferences.get(AimiNightAlarmDoubleKey.BgRiseThresholdMgdl).coerceIn(100.0, 360.0),
        minRiseDeltaMgdl = preferences.get(AimiNightAlarmDoubleKey.MinRiseDeltaMgdl).coerceIn(0.0, 20.0),
        hardBgCeilingMgdl = preferences.get(AimiNightAlarmDoubleKey.HardBgCeilingMgdl).coerceIn(120.0, 450.0),
        consecutiveFailuresForFault = preferences.get(AimiNightAlarmIntKey.ConsecutiveFailuresForFault).coerceIn(1, 5),
        pumpTimeoutMinutes = preferences.get(AimiNightAlarmIntKey.PumpTimeoutMinutes).coerceIn(5, 60),
        staleCgmFallbackMinutes = preferences.get(AimiNightAlarmIntKey.StaleCgmFallbackMinutes)
            .let { if (it <= 0) 0 else it.coerceIn(10, 60) },
        reservoirForecastEnabled = preferences.get(AimiNightAlarmBooleanKey.ReservoirForecastEnabled),
        reservoirSafetyMarginHours = preferences.get(AimiNightAlarmIntKey.ReservoirSafetyMarginHours).coerceIn(0, 6),
        reservoirMinFloorUnits = preferences.get(AimiNightAlarmDoubleKey.ReservoirMinFloorUnits).coerceIn(0.0, 30.0),
        forceSpeakerWithBluetooth = preferences.get(AimiNightAlarmBooleanKey.ForceSpeakerWithBluetooth),
        autoBoostAlarmVolume = preferences.get(AimiNightAlarmBooleanKey.AutoBoostAlarmVolume),
        targetAlarmVolumePercent = preferences.get(AimiNightAlarmIntKey.TargetAlarmVolumePercent).coerceIn(30, 100),
        repeatIntervalMinutes = preferences.get(AimiNightAlarmIntKey.RepeatIntervalMinutes).coerceIn(1, 15),
        snoozeDurationMinutes = preferences.get(AimiNightAlarmIntKey.SnoozeDurationMinutes).coerceIn(5, 60)
    )

    fun saveConfig(preferences: Preferences, config: NightAlarmConfig) {
        preferences.put(AimiNightAlarmBooleanKey.Enabled, config.enabled)
        preferences.put(AimiNightAlarmBooleanKey.IgnoreWindow24x7, config.ignoreWindow24x7)
        preferences.put(AimiNightAlarmIntKey.WindowStartHour, config.windowStartHour.coerceIn(0, 23))
        preferences.put(AimiNightAlarmIntKey.WindowStartMinute, config.windowStartMinute.coerceIn(0, 59))
        preferences.put(AimiNightAlarmIntKey.WindowEndHour, config.windowEndHour.coerceIn(0, 23))
        preferences.put(AimiNightAlarmIntKey.WindowEndMinute, config.windowEndMinute.coerceIn(0, 59))
        preferences.put(AimiNightAlarmDoubleKey.BgRiseThresholdMgdl, config.bgRiseThresholdMgdl.coerceIn(100.0, 360.0))
        preferences.put(AimiNightAlarmDoubleKey.MinRiseDeltaMgdl, config.minRiseDeltaMgdl.coerceIn(0.0, 20.0))
        preferences.put(AimiNightAlarmDoubleKey.HardBgCeilingMgdl, config.hardBgCeilingMgdl.coerceIn(120.0, 450.0))
        preferences.put(AimiNightAlarmIntKey.ConsecutiveFailuresForFault, config.consecutiveFailuresForFault.coerceIn(1, 5))
        preferences.put(AimiNightAlarmIntKey.PumpTimeoutMinutes, config.pumpTimeoutMinutes.coerceIn(5, 60))
        preferences.put(
            AimiNightAlarmIntKey.StaleCgmFallbackMinutes,
            if (config.staleCgmFallbackMinutes <= 0) 0 else config.staleCgmFallbackMinutes.coerceIn(10, 60)
        )
        preferences.put(AimiNightAlarmBooleanKey.ReservoirForecastEnabled, config.reservoirForecastEnabled)
        preferences.put(AimiNightAlarmIntKey.ReservoirSafetyMarginHours, config.reservoirSafetyMarginHours.coerceIn(0, 6))
        preferences.put(AimiNightAlarmDoubleKey.ReservoirMinFloorUnits, config.reservoirMinFloorUnits.coerceIn(0.0, 30.0))
        preferences.put(AimiNightAlarmBooleanKey.ForceSpeakerWithBluetooth, config.forceSpeakerWithBluetooth)
        preferences.put(AimiNightAlarmBooleanKey.AutoBoostAlarmVolume, config.autoBoostAlarmVolume)
        preferences.put(AimiNightAlarmIntKey.TargetAlarmVolumePercent, config.targetAlarmVolumePercent.coerceIn(30, 100))
        preferences.put(AimiNightAlarmIntKey.RepeatIntervalMinutes, config.repeatIntervalMinutes.coerceIn(1, 15))
        preferences.put(AimiNightAlarmIntKey.SnoozeDurationMinutes, config.snoozeDurationMinutes.coerceIn(5, 60))
    }
}
