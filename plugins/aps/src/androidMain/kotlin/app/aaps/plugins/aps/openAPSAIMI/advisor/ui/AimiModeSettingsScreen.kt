package app.aaps.plugins.aps.openAPSAIMI.advisor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.aaps.plugins.aps.R
import app.aaps.plugins.aps.openAPSAIMI.advisor.AimiModeHistoryAnalyzer
import app.aaps.plugins.aps.openAPSAIMI.advisor.AimiModeHistoryAnalyzer.AnalysisResult
import app.aaps.plugins.aps.openAPSAIMI.advisor.AimiModeSettingsActivity.ModeType

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AimiModeSettingsScreen(
    selectedMode: ModeType,
    onSelectMode: (ModeType) -> Unit,
    prebolus1Text: String,
    onPrebolus1Change: (String) -> Unit,
    prebolus2Text: String,
    onPrebolus2Change: (String) -> Unit,
    reactivityText: String,
    onReactivityChange: (String) -> Unit,
    durationText: String,
    onDurationChange: (String) -> Unit,
    intervalText: String,
    onIntervalChange: (String) -> Unit,
    selectedWindowDays: Int,
    onSelectWindowDays: (Int) -> Unit,
    isAnalyzing: Boolean,
    analysisResult: AnalysisResult?,
    onAnalyzeClick: () -> Unit,
    onApplySuggestion: (AnalysisResult.Suggestion) -> Unit,
    onCancelSuggestion: () -> Unit,
    onSaveClick: () -> Unit,
    onActivateClick: () -> Unit,
    onBackClick: () -> Unit,
    showActivateDialog: Boolean,
    activateDialogTitle: String,
    activateDialogMessage: String,
    onConfirmActivate: () -> Unit,
    onDismissActivateDialog: () -> Unit
) {
    val modes = listOf(
        ModeType.BFAST to stringResource(R.string.aimi_modes_tab_bfast),
        ModeType.LUNCH to stringResource(R.string.aimi_modes_tab_lunch),
        ModeType.DINNER to stringResource(R.string.aimi_modes_tab_dinner),
        ModeType.HIGHCARB to stringResource(R.string.aimi_modes_tab_highcarb)
    )
    val selectedIndex = modes.indexOfFirst { it.first == selectedMode }.coerceAtLeast(0)
    val selectedLabel = modes[selectedIndex].second

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.aimi_modes_screen_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.aimi_modes_analyzer_cancel)
                        )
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
            PrimaryScrollableTabRow(
                selectedTabIndex = selectedIndex,
                edgePadding = 0.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                modes.forEachIndexed { index, (mode, label) ->
                    Tab(
                        selected = selectedIndex == index,
                        onClick = { onSelectMode(mode) },
                        text = {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selectedIndex == index) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }
            }

            // Parameters Card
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedTextField(
                            value = prebolus1Text,
                            onValueChange = onPrebolus1Change,
                            label = { Text(stringResource(R.string.aimi_modes_field_p1)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp)
                        )
                        OutlinedTextField(
                            value = prebolus2Text,
                            onValueChange = onPrebolus2Change,
                            label = { Text(stringResource(R.string.aimi_modes_field_p2)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp)
                        )
                    }

                    OutlinedTextField(
                        value = reactivityText,
                        onValueChange = onReactivityChange,
                        label = { Text(stringResource(R.string.aimi_modes_field_reactivity)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp)
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedTextField(
                            value = durationText,
                            onValueChange = onDurationChange,
                            label = { Text(stringResource(R.string.aimi_modes_field_duration)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp)
                        )
                        OutlinedTextField(
                            value = intervalText,
                            onValueChange = onIntervalChange,
                            label = { Text(stringResource(R.string.aimi_modes_field_interval)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp)
                        )
                    }
                }
            }

            // Smart On-Device History Analyzer Card
            ElevatedCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = stringResource(R.string.aimi_modes_analyzer_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Text(
                        text = stringResource(R.string.aimi_modes_analyzer_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AimiModeHistoryAnalyzer.SUPPORTED_LOOKBACK_DAYS.forEach { days ->
                            FilterChip(
                                selected = selectedWindowDays == days,
                                onClick = { onSelectWindowDays(days) },
                                label = {
                                    Text(
                                        text = stringResource(R.string.aimi_modes_analyzer_window_days, days),
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            )
                        }
                    }

                    FilledTonalButton(
                        onClick = onAnalyzeClick,
                        enabled = !isAnalyzing,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.aimi_modes_analyzer_btn))
                    }

                    if (isAnalyzing) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    when (analysisResult) {
                        is AnalysisResult.InsufficientData -> {
                            Text(
                                text = stringResource(
                                    R.string.aimi_modes_analyzer_insufficient,
                                    analysisResult.lookbackDays,
                                    analysisResult.foundMeals,
                                    analysisResult.requiredMeals
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        is AnalysisResult.Suggestion -> {
                            ElevatedCard(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.elevatedCardColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer
                                )
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    val textColor = MaterialTheme.colorScheme.onPrimaryContainer
                                    Text(
                                        text = stringResource(
                                            R.string.aimi_modes_analyzer_preview_meals,
                                            analysisResult.mealCount,
                                            analysisResult.lookbackDays
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Bold,
                                        color = textColor
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.aimi_modes_analyzer_preview_window,
                                            analysisResult.typicalStartHour,
                                            analysisResult.typicalEndHour
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = textColor
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.aimi_modes_analyzer_preview_carbs,
                                            analysisResult.medianCarbsGrams,
                                            analysisResult.medianBolusUnits
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = textColor
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.aimi_modes_analyzer_preview_params,
                                            analysisResult.suggestedPrebolus1Units,
                                            analysisResult.suggestedPrebolus2Units,
                                            analysisResult.suggestedDurationMin
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = textColor
                                    )
                                    analysisResult.avg2hBgDeltaMgDl?.let { delta ->
                                        Text(
                                            text = stringResource(
                                                R.string.aimi_modes_analyzer_preview_bg,
                                                delta,
                                                analysisResult.profileIc,
                                                analysisResult.maxBolusLimit
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = textColor
                                        )
                                    }
                                    if (analysisResult.wasSafetyClamped) {
                                        Text(
                                            text = stringResource(R.string.aimi_modes_analyzer_preview_clamped),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = onCancelSuggestion,
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Text(stringResource(R.string.aimi_modes_analyzer_cancel))
                                        }
                                        Button(
                                            onClick = { onApplySuggestion(analysisResult) },
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Text(stringResource(R.string.aimi_modes_analyzer_apply))
                                        }
                                    }
                                }
                            }
                        }
                        null -> Unit
                    }
                }
            }

            Button(
                onClick = onSaveClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.aimi_modes_btn_save),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            OutlinedButton(
                onClick = onActivateClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.aimi_modes_btn_activate, selectedLabel),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    if (showActivateDialog) {
        AlertDialog(
            onDismissRequest = onDismissActivateDialog,
            title = { Text(activateDialogTitle) },
            text = { Text(activateDialogMessage) },
            confirmButton = {
                Button(onClick = onConfirmActivate) {
                    Text(stringResource(R.string.aimi_ctx_ok))
                }
            },
            dismissButton = {
                OutlinedButton(onClick = onDismissActivateDialog) {
                    Text(stringResource(R.string.aimi_modes_analyzer_cancel))
                }
            }
        )
    }
}
