package app.aaps.plugins.aps.openAPSAIMI.nightalarm

import android.app.TimePickerDialog
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.MetroAppCompatActivity
import app.aaps.plugins.aps.R
import app.aaps.plugins.aps.nightalarm.NightAlarmConfig
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiNightAlarmKeys
import app.aaps.plugins.aps.openAPSAIMI.nightalarm.ui.AimiNightAlarmSettingsScreen
import app.aaps.plugins.aps.openAPSAIMI.nightalarm.ui.NightAlarmFormState
import app.aaps.plugins.aps.openAPSAIMI.nightalarm.ui.NightAlarmPermissionsStatus
import app.aaps.plugins.aps.openAPSAIMI.permissions.SystemPermissionsActivity
import app.aaps.plugins.aps.openAPSAIMI.permissions.SystemPermissionsHelper
import dev.zacsweers.metro.Inject
import java.util.Locale

class AimiNightAlarmSettingsActivity : MetroAppCompatActivity() {

    @Inject lateinit var preferences: Preferences
    @Inject lateinit var profileFunction: ProfileFunction
    @Inject lateinit var nightAlarmEngine: NightAlarmEngine

    private val formState = mutableStateOf(NightAlarmFormState())
    private val permissionsState = mutableStateOf(
        NightAlarmPermissionsStatus(
            requiredGranted = 0,
            requiredTotal = 0,
            missingRequiredCount = 0
        )
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val units = profileFunction.getUnits()
        val unitLabel = if (units == GlucoseUnit.MMOL) "mmol/L" else "mg/dL"
        formState.value = configToForm(AimiNightAlarmKeys.loadConfig(preferences), units)
        refreshPermissions()

        setContent {
            AapsTheme {
                val runtime by nightAlarmEngine.state.collectAsState()
                AimiNightAlarmSettingsScreen(
                    form = formState.value,
                    unitLabel = unitLabel,
                    runtimeState = runtime,
                    permissions = permissionsState.value,
                    onFormChange = { formState.value = it },
                    onPickStartTime = { pickStartTime() },
                    onPickEndTime = { pickEndTime() },
                    onSaveClick = { saveForm(units) },
                    onTestStartClick = {
                        saveForm(units, showToast = false)
                        nightAlarmEngine.testAlarm()
                    },
                    onTestStopClick = { nightAlarmEngine.stopTestAlarm() },
                    onAckClick = { nightAlarmEngine.acknowledgeNow() },
                    onSnoozeClick = { nightAlarmEngine.snoozeNow() },
                    onOpenPermissionsHub = {
                        startActivity(Intent(this@AimiNightAlarmSettingsActivity, SystemPermissionsActivity::class.java))
                    },
                    onBackClick = { finish() }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
        nightAlarmEngine.evaluateNow()
    }

    private fun pickStartTime() {
        val current = formState.value
        TimePickerDialog(
            this,
            { _, hourOfDay, minute ->
                formState.value = formState.value.copy(
                    windowStartHour = hourOfDay,
                    windowStartMinute = minute
                )
            },
            current.windowStartHour,
            current.windowStartMinute,
            true
        ).show()
    }

    private fun pickEndTime() {
        val current = formState.value
        TimePickerDialog(
            this,
            { _, hourOfDay, minute ->
                formState.value = formState.value.copy(
                    windowEndHour = hourOfDay,
                    windowEndMinute = minute
                )
            },
            current.windowEndHour,
            current.windowEndMinute,
            true
        ).show()
    }

    private fun saveForm(units: GlucoseUnit, showToast: Boolean = true) {
        val f = formState.value
        val current = AimiNightAlarmKeys.loadConfig(preferences)

        val riseRaw = parseDouble(f.bgRiseThresholdText)
        val deltaRaw = parseDouble(f.minRiseDeltaText)
        val ceilingRaw = parseDouble(f.hardBgCeilingText)

        val riseMgdl = if (riseRaw != null) toMgdl(riseRaw, units) else current.bgRiseThresholdMgdl
        val deltaMgdl = if (deltaRaw != null) toMgdl(deltaRaw, units) else current.minRiseDeltaMgdl
        val ceilingMgdl = if (ceilingRaw != null) toMgdl(ceilingRaw, units) else current.hardBgCeilingMgdl

        val updated = current.copy(
            enabled = f.enabled,
            ignoreWindow24x7 = f.ignoreWindow24x7,
            windowStartHour = f.windowStartHour.coerceIn(0, 23),
            windowStartMinute = f.windowStartMinute.coerceIn(0, 59),
            windowEndHour = f.windowEndHour.coerceIn(0, 23),
            windowEndMinute = f.windowEndMinute.coerceIn(0, 59),
            bgRiseThresholdMgdl = riseMgdl.coerceIn(100.0, 360.0),
            minRiseDeltaMgdl = deltaMgdl.coerceIn(0.0, 20.0),
            hardBgCeilingMgdl = ceilingMgdl.coerceIn(120.0, 450.0),
            consecutiveFailuresForFault = f.consecutiveFailuresText.toIntOrNull()?.coerceIn(1, 5)
                ?: current.consecutiveFailuresForFault,
            pumpTimeoutMinutes = f.pumpTimeoutMinText.toIntOrNull()?.coerceIn(5, 60)
                ?: current.pumpTimeoutMinutes,
            staleCgmFallbackMinutes = f.staleCgmFallbackMinText.toIntOrNull()?.let {
                if (it <= 0) 0 else it.coerceIn(10, 60)
            } ?: current.staleCgmFallbackMinutes,
            reservoirForecastEnabled = f.reservoirForecastEnabled,
            reservoirSafetyMarginHours = f.reservoirMarginHoursText.toIntOrNull()?.coerceIn(0, 6)
                ?: current.reservoirSafetyMarginHours,
            reservoirMinFloorUnits = parseDouble(f.reservoirFloorUnitsText)?.coerceIn(0.0, 30.0)
                ?: current.reservoirMinFloorUnits,
            forceSpeakerWithBluetooth = f.forceSpeakerWithBt,
            autoBoostAlarmVolume = f.autoBoostVolume,
            targetAlarmVolumePercent = f.targetVolumePercent.coerceIn(30, 100),
            repeatIntervalMinutes = f.repeatIntervalMinText.toIntOrNull()?.coerceIn(1, 15)
                ?: current.repeatIntervalMinutes,
            snoozeDurationMinutes = f.snoozeDurationMinText.toIntOrNull()?.coerceIn(5, 60)
                ?: current.snoozeDurationMinutes
        )

        AimiNightAlarmKeys.saveConfig(preferences, updated)
        formState.value = configToForm(updated, units)
        nightAlarmEngine.evaluateNow()

        if (showToast) {
            Toast.makeText(this, getString(R.string.night_alarm_saved), Toast.LENGTH_SHORT).show()
        }
    }

    private fun configToForm(config: NightAlarmConfig, units: GlucoseUnit): NightAlarmFormState {
        return NightAlarmFormState(
            enabled = config.enabled,
            ignoreWindow24x7 = config.ignoreWindow24x7,
            windowStartHour = config.windowStartHour,
            windowStartMinute = config.windowStartMinute,
            windowEndHour = config.windowEndHour,
            windowEndMinute = config.windowEndMinute,
            bgRiseThresholdText = formatBg(config.bgRiseThresholdMgdl, units),
            minRiseDeltaText = formatBg(config.minRiseDeltaMgdl, units),
            hardBgCeilingText = formatBg(config.hardBgCeilingMgdl, units),
            consecutiveFailuresText = config.consecutiveFailuresForFault.toString(),
            pumpTimeoutMinText = config.pumpTimeoutMinutes.toString(),
            staleCgmFallbackMinText = config.staleCgmFallbackMinutes.toString(),
            reservoirForecastEnabled = config.reservoirForecastEnabled,
            reservoirMarginHoursText = config.reservoirSafetyMarginHours.toString(),
            reservoirFloorUnitsText = String.format(Locale.US, "%.1f", config.reservoirMinFloorUnits),
            forceSpeakerWithBt = config.forceSpeakerWithBluetooth,
            autoBoostVolume = config.autoBoostAlarmVolume,
            targetVolumePercent = config.targetAlarmVolumePercent,
            repeatIntervalMinText = config.repeatIntervalMinutes.toString(),
            snoozeDurationMinText = config.snoozeDurationMinutes.toString()
        )
    }

    private fun formatBg(mgdl: Double, units: GlucoseUnit): String {
        return if (units == GlucoseUnit.MMOL) {
            String.format(Locale.US, "%.1f", NightAlarmConfig.mgdlToMmol(mgdl))
        } else {
            String.format(Locale.US, "%.0f", mgdl)
        }
    }

    private fun toMgdl(value: Double, units: GlucoseUnit): Double {
        return if (units == GlucoseUnit.MMOL) {
            NightAlarmConfig.mmolToMgdl(value)
        } else {
            value
        }
    }

    private fun parseDouble(raw: String): Double? = raw.trim().replace(',', '.').toDoubleOrNull()

    private fun refreshPermissions() {
        val summary = SystemPermissionsHelper.evaluate(context = this, activity = this, ensureChannels = true)
        permissionsState.value = NightAlarmPermissionsStatus(
            requiredGranted = summary.requiredGranted,
            requiredTotal = summary.requiredTotal,
            missingRequiredCount = summary.missingRequiredCount
        )
    }
}
