package app.aaps.plugins.aps.openAPSAIMI.nightalarm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.aaps.plugins.aps.R
import app.aaps.plugins.aps.nightalarm.AlarmDeliveryMode
import app.aaps.plugins.aps.nightalarm.AlarmLevel
import app.aaps.plugins.aps.nightalarm.NightAlarmConfig
import app.aaps.plugins.aps.openAPSAIMI.nightalarm.NightAlarmRuntimeState
import java.util.Locale
import kotlin.math.roundToInt

data class NightAlarmPermissionsStatus(
    val requiredGranted: Int,
    val requiredTotal: Int,
    val missingRequiredCount: Int
)

data class NightAlarmFormState(
    val enabled: Boolean = true,
    val ignoreWindow24x7: Boolean = false,
    val windowStartHour: Int = 23,
    val windowStartMinute: Int = 0,
    val windowEndHour: Int = 11,
    val windowEndMinute: Int = 0,
    val bgRiseThresholdText: String = "10.0",
    val minRiseDeltaText: String = "0.1",
    val hardBgCeilingText: String = "12.5",
    val consecutiveFailuresText: String = "2",
    val pumpTimeoutMinText: String = "15",
    val staleCgmFallbackMinText: String = "15",
    val reservoirForecastEnabled: Boolean = true,
    val reservoirMarginHoursText: String = "2",
    val reservoirFloorUnitsText: String = "5.0",
    val forceSpeakerWithBt: Boolean = true,
    val autoBoostVolume: Boolean = true,
    val targetVolumePercent: Int = 90,
    val repeatIntervalMinText: String = "2",
    val snoozeDurationMinText: String = "15"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AimiNightAlarmSettingsScreen(
    form: NightAlarmFormState,
    unitLabel: String,
    runtimeState: NightAlarmRuntimeState,
    permissions: NightAlarmPermissionsStatus,
    onFormChange: (NightAlarmFormState) -> Unit,
    onPickStartTime: () -> Unit,
    onPickEndTime: () -> Unit,
    onSaveClick: () -> Unit,
    onTestStartClick: () -> Unit,
    onTestStopClick: () -> Unit,
    onAckClick: () -> Unit,
    onSnoozeClick: () -> Unit,
    onOpenPermissionsHub: () -> Unit,
    onBackClick: () -> Unit
) {
    val na = stringResource(R.string.night_alarm_not_available)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.night_alarm_title)) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 0. Backup Disclaimer
            Text(
                text = stringResource(R.string.night_alarm_backup_disclaimer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // 1. Live Engine Status
            SectionCard(title = stringResource(R.string.night_alarm_section_status)) {
                Text(
                    text = stringResource(R.string.night_alarm_status_level, runtimeState.activeLevel.name),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                val modeLabel = when (runtimeState.deliveryMode) {
                    AlarmDeliveryMode.NONE -> stringResource(R.string.night_alarm_mode_none)
                    AlarmDeliveryMode.SILENT_BACKUP_PUSH -> stringResource(R.string.night_alarm_mode_silent)
                    AlarmDeliveryMode.SOFT_PUSH -> stringResource(R.string.night_alarm_mode_soft)
                    AlarmDeliveryMode.CRITICAL_SIREN -> stringResource(R.string.night_alarm_mode_critical)
                }
                Text(
                    text = stringResource(R.string.night_alarm_status_mode, modeLabel),
                    style = MaterialTheme.typography.bodySmall
                )
                if (runtimeState.isAcked) {
                    Text(
                        text = stringResource(R.string.night_alarm_status_acked),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else if (runtimeState.snoozedUntilMs != null) {
                    Text(
                        text = stringResource(R.string.night_alarm_status_snoozed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                } else if (runtimeState.isMuted) {
                    Text(
                        text = stringResource(R.string.night_alarm_status_muted),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
                Text(
                    text = stringResource(R.string.night_alarm_status_failures, runtimeState.consecutiveFailures),
                    style = MaterialTheme.typography.bodySmall
                )
                val lastRespText = runtimeState.minutesSinceLastResponse?.let {
                    String.format(Locale.US, "%.1f min", it)
                } ?: na
                Text(
                    text = stringResource(R.string.night_alarm_status_last_resp, lastRespText),
                    style = MaterialTheme.typography.bodySmall
                )
                val resText = if (runtimeState.reservoirInitialized && runtimeState.reservoirUnits != null) {
                    val age = runtimeState.reservoirAgeMinutes?.let { String.format(Locale.US, " (%.0f min)", it) } ?: ""
                    String.format(Locale.US, "%.1f U%s", runtimeState.reservoirUnits, age)
                } else {
                    na
                }
                Text(
                    text = stringResource(R.string.night_alarm_status_reservoir, resText),
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = stringResource(R.string.night_alarm_status_routed, runtimeState.lastRoutedDevice),
                    style = MaterialTheme.typography.bodySmall
                )
                if (runtimeState.activeLevel == AlarmLevel.CRITICAL_SIREN) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(onClick = onAckClick, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.night_alarm_action_ack))
                        }
                        OutlinedButton(onClick = onSnoozeClick, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.night_alarm_action_snooze))
                        }
                    }
                }
            }

            // 2. General & Schedule
            SectionCard(title = stringResource(R.string.night_alarm_section_general)) {
                SwitchRow(
                    title = stringResource(R.string.night_alarm_enable_title),
                    summary = stringResource(R.string.night_alarm_enable_summary),
                    checked = form.enabled,
                    onCheckedChange = { onFormChange(form.copy(enabled = it)) }
                )
                HorizontalDivider()
                Text(
                    text = stringResource(R.string.night_alarm_schedule_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SwitchRow(
                    title = stringResource(R.string.night_alarm_24x7_title),
                    summary = stringResource(R.string.night_alarm_24x7_summary),
                    checked = form.ignoreWindow24x7,
                    onCheckedChange = { onFormChange(form.copy(ignoreWindow24x7 = it)) }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = onPickStartTime,
                        enabled = !form.ignoreWindow24x7,
                        modifier = Modifier.weight(1f)
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = stringResource(R.string.night_alarm_window_start_title),
                                style = MaterialTheme.typography.labelSmall
                            )
                            Text(
                                text = NightAlarmConfig.formatTime(form.windowStartHour, form.windowStartMinute),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = onPickEndTime,
                        enabled = !form.ignoreWindow24x7,
                        modifier = Modifier.weight(1f)
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = stringResource(R.string.night_alarm_window_end_title),
                                style = MaterialTheme.typography.labelSmall
                            )
                            Text(
                                text = NightAlarmConfig.formatTime(form.windowEndHour, form.windowEndMinute),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                if (
                    !form.ignoreWindow24x7 &&
                    form.windowStartHour == form.windowEndHour &&
                    form.windowStartMinute == form.windowEndMinute
                ) {
                    Text(
                        text = stringResource(R.string.night_alarm_window_equal_24h),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // 3. BG & Delivery Fault Thresholds
            SectionCard(title = stringResource(R.string.night_alarm_section_thresholds)) {
                NumericField(
                    value = form.bgRiseThresholdText,
                    label = stringResource(R.string.night_alarm_bg_rise_title, unitLabel),
                    decimal = true,
                    onValueChange = { onFormChange(form.copy(bgRiseThresholdText = it)) }
                )
                NumericField(
                    value = form.minRiseDeltaText,
                    label = stringResource(R.string.night_alarm_min_delta_title, unitLabel),
                    decimal = true,
                    onValueChange = { onFormChange(form.copy(minRiseDeltaText = it)) }
                )
                NumericField(
                    value = form.hardBgCeilingText,
                    label = stringResource(R.string.night_alarm_hard_ceiling_title, unitLabel),
                    decimal = true,
                    onValueChange = { onFormChange(form.copy(hardBgCeilingText = it)) }
                )
                NumericField(
                    value = form.consecutiveFailuresText,
                    label = stringResource(R.string.night_alarm_consecutive_failures_title),
                    decimal = false,
                    onValueChange = { onFormChange(form.copy(consecutiveFailuresText = it)) }
                )
                NumericField(
                    value = form.pumpTimeoutMinText,
                    label = stringResource(R.string.night_alarm_pump_timeout_title),
                    decimal = false,
                    onValueChange = { onFormChange(form.copy(pumpTimeoutMinText = it)) }
                )
                NumericField(
                    value = form.staleCgmFallbackMinText,
                    label = stringResource(R.string.night_alarm_stale_cgm_title),
                    decimal = false,
                    onValueChange = { onFormChange(form.copy(staleCgmFallbackMinText = it)) }
                )
            }

            // 4. Smart Reservoir Forecast
            SectionCard(title = stringResource(R.string.night_alarm_section_reservoir)) {
                SwitchRow(
                    title = stringResource(R.string.night_alarm_reservoir_forecast_title),
                    summary = stringResource(R.string.night_alarm_reservoir_forecast_summary),
                    checked = form.reservoirForecastEnabled,
                    onCheckedChange = { onFormChange(form.copy(reservoirForecastEnabled = it)) }
                )
                NumericField(
                    value = form.reservoirMarginHoursText,
                    label = stringResource(R.string.night_alarm_reservoir_margin_title),
                    decimal = false,
                    onValueChange = { onFormChange(form.copy(reservoirMarginHoursText = it)) }
                )
                NumericField(
                    value = form.reservoirFloorUnitsText,
                    label = stringResource(R.string.night_alarm_reservoir_floor_title),
                    decimal = true,
                    onValueChange = { onFormChange(form.copy(reservoirFloorUnitsText = it)) }
                )
            }

            // 5. Sound, Headphones, ACK & Snooze
            SectionCard(title = stringResource(R.string.night_alarm_section_sound)) {
                SwitchRow(
                    title = stringResource(R.string.night_alarm_force_speaker_title),
                    summary = stringResource(R.string.night_alarm_force_speaker_summary),
                    checked = form.forceSpeakerWithBt,
                    onCheckedChange = { onFormChange(form.copy(forceSpeakerWithBt = it)) }
                )
                HorizontalDivider()
                SwitchRow(
                    title = stringResource(R.string.night_alarm_auto_boost_title),
                    summary = stringResource(R.string.night_alarm_auto_boost_summary),
                    checked = form.autoBoostVolume,
                    onCheckedChange = { onFormChange(form.copy(autoBoostVolume = it)) }
                )
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.night_alarm_target_volume_title, form.targetVolumePercent),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Slider(
                        value = form.targetVolumePercent.toFloat(),
                        onValueChange = { v ->
                            onFormChange(form.copy(targetVolumePercent = v.roundToInt().coerceIn(30, 100)))
                        },
                        valueRange = 30f..100f,
                        enabled = form.autoBoostVolume
                    )
                }
                NumericField(
                    value = form.repeatIntervalMinText,
                    label = stringResource(R.string.night_alarm_repeat_interval_title),
                    decimal = false,
                    onValueChange = { onFormChange(form.copy(repeatIntervalMinText = it)) }
                )
                NumericField(
                    value = form.snoozeDurationMinText,
                    label = stringResource(R.string.night_alarm_snooze_duration_title),
                    decimal = false,
                    onValueChange = { onFormChange(form.copy(snoozeDurationMinText = it)) }
                )
            }

            // 6. Test Siren
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    onClick = if (runtimeState.testPlaying) onTestStopClick else onTestStartClick,
                    colors = if (runtimeState.testPlaying) {
                        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        text = if (runtimeState.testPlaying) {
                            stringResource(R.string.night_alarm_test_stop)
                        } else {
                            stringResource(R.string.night_alarm_test_start)
                        },
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // 7. Save Button
            Button(
                onClick = onSaveClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text(
                    text = stringResource(R.string.night_alarm_save),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            // 8. Compact System Permissions Hub link (Single Source of Truth)
            SectionCard(title = stringResource(R.string.night_alarm_section_permissions)) {
                val allOk = permissions.missingRequiredCount == 0
                Text(
                    text = if (allOk) {
                        stringResource(R.string.sys_perm_compact_status, permissions.requiredGranted, permissions.requiredTotal)
                    } else {
                        stringResource(R.string.sys_perm_compact_attention, permissions.missingRequiredCount)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (allOk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
                OutlinedButton(
                    onClick = onOpenPermissionsHub,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.sys_perm_open_hub))
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            content()
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    summary: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun NumericField(
    value: String,
    label: String,
    decimal: Boolean,
    onValueChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(
            keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number
        ),
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp)
    )
}
