package app.aaps.plugins.aps.openAPSAIMI.context.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddAlarm
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.aaps.plugins.aps.R
import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent
import app.aaps.plugins.aps.openAPSAIMI.context.ContextPreset
import kotlin.math.roundToInt

data class ContextImpactSummary(
    val informationalOnly: Boolean,
    val smbDeltaPercent: Int,
    val extraIntervalMin: Int,
    val preferBasal: Boolean,
    val targetOverrideMgDl: Double?,
    val modeName: String
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ContextScreen(
    isContextEnabled: Boolean,
    onContextEnabledChange: (Boolean) -> Unit,
    isLLMEnabled: Boolean,
    onLLMEnabledChange: (Boolean) -> Unit,
    inputText: String,
    onInputTextChange: (String) -> Unit,
    isParsing: Boolean,
    onSendClick: () -> Unit,
    onClearInputClick: () -> Unit,
    presets: List<ContextPreset>,
    formatPresetName: (ContextPreset) -> String,
    onPresetClick: (ContextPreset) -> Unit,
    activeIntents: List<Pair<String, ContextIntent>>,
    impactSummary: ContextImpactSummary?,
    onRemoveIntent: (String) -> Unit,
    onExtendIntent: (String) -> Unit,
    onClearAllClick: () -> Unit,
    onBackClick: () -> Unit,
    formatTimeRemaining: (ContextIntent) -> String,
    formatDisplayString: (ContextIntent) -> String,
    showExtendDialog: Boolean,
    onSelectExtendMinutes: (Int) -> Unit,
    onDismissExtendDialog: () -> Unit,
    showClearAllDialog: Boolean,
    onConfirmClearAll: () -> Unit,
    onDismissClearAllDialog: () -> Unit,
    parseFailureMessage: String?,
    onDismissParseFailureDialog: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.aimi_ctx_title)) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.aimi_ctx_cancel)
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
            // Settings Card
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
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.aimi_ctx_enable),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = isContextEnabled,
                            onCheckedChange = onContextEnabledChange
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.aimi_ctx_llm_enable),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = isLLMEnabled,
                            onCheckedChange = onLLMEnabledChange
                        )
                    }
                }
            }

            // Input Card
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
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = onInputTextChange,
                        label = { Text(stringResource(R.string.aimi_ctx_input_label)) },
                        placeholder = { Text(stringResource(R.string.aimi_ctx_input_placeholder)) },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 3,
                        shape = RoundedCornerShape(12.dp)
                    )

                    if (isParsing) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = onClearInputClick,
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Default.Clear, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.aimi_ctx_btn_clear))
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        Button(
                            onClick = onSendClick,
                            enabled = inputText.isNotBlank() && !isParsing,
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Default.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.aimi_ctx_btn_send))
                        }
                    }
                }
            }

            // Current Loop Impact Summary Card
            if (activeIntents.isNotEmpty() && impactSummary != null) {
                ElevatedCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = if (impactSummary.informationalOnly) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.primaryContainer
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Info,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = if (impactSummary.informationalOnly) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                }
                            )
                            Text(
                                text = stringResource(R.string.aimi_ctx_impact_header) + impactSummary.modeName.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty(),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (impactSummary.informationalOnly) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                }
                            )
                        }

                        if (impactSummary.informationalOnly) {
                            Text(
                                text = stringResource(R.string.aimi_ctx_impact_info_only),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        } else {
                            val textColor = MaterialTheme.colorScheme.onPrimaryContainer
                            Text(
                                text = stringResource(R.string.aimi_ctx_impact_smb, impactSummary.smbDeltaPercent),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = textColor
                            )
                            if (impactSummary.extraIntervalMin > 0) {
                                Text(
                                    text = stringResource(R.string.aimi_ctx_impact_interval, impactSummary.extraIntervalMin),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = textColor
                                )
                            }
                            if (impactSummary.preferBasal) {
                                Text(
                                    text = stringResource(R.string.aimi_ctx_impact_prefer_basal),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = textColor
                                )
                            }
                            impactSummary.targetOverrideMgDl?.let { target ->
                                Text(
                                    text = stringResource(R.string.aimi_ctx_impact_target, target.roundToInt()),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = textColor
                                )
                            }
                        }
                    }
                }
            }

            // Quick Presets Section
            if (presets.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.aimi_ctx_presets_header),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    presets.forEach { preset ->
                        SuggestionChip(
                            onClick = { onPresetClick(preset) },
                            label = { Text("${preset.icon} ${formatPresetName(preset)}") },
                            shape = RoundedCornerShape(10.dp)
                        )
                    }
                }
            }

            // Active Contexts Header & List
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.aimi_ctx_active_header, activeIntents.size),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )

                if (activeIntents.isNotEmpty()) {
                    TextButton(onClick = onClearAllClick) {
                        Text(
                            text = stringResource(R.string.aimi_ctx_clear_all),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            if (activeIntents.isEmpty()) {
                ElevatedCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    )
                ) {
                    Text(
                        text = stringResource(R.string.aimi_ctx_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp)
                    )
                }
            } else {
                activeIntents.forEach { (id, intent) ->
                    ElevatedCard(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = formatDisplayString(intent),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = formatTimeRemaining(intent),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            FilledTonalButton(
                                onClick = { onExtendIntent(id) },
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Icon(Icons.Default.AddAlarm, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.aimi_ctx_extend),
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }

                            IconButton(onClick = { onRemoveIntent(id) }) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = stringResource(R.string.aimi_ctx_remove),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    if (showExtendDialog) {
        val options = listOf(
            15 to stringResource(R.string.aimi_ctx_extend_15m),
            30 to stringResource(R.string.aimi_ctx_extend_30m),
            60 to stringResource(R.string.aimi_ctx_extend_1h),
            120 to stringResource(R.string.aimi_ctx_extend_2h)
        )
        AlertDialog(
            onDismissRequest = onDismissExtendDialog,
            title = { Text(stringResource(R.string.aimi_ctx_extend_title)) },
            text = {
                Column {
                    options.forEach { (mins, label) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectExtendMinutes(mins) }
                                .padding(vertical = 12.dp)
                        ) {
                            Text(text = label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = onDismissExtendDialog) {
                    Text(stringResource(R.string.aimi_ctx_cancel))
                }
            }
        )
    }

    if (showClearAllDialog) {
        AlertDialog(
            onDismissRequest = onDismissClearAllDialog,
            title = { Text(stringResource(R.string.aimi_ctx_clear_all_title)) },
            text = { Text(stringResource(R.string.aimi_ctx_clear_all_message)) },
            confirmButton = {
                Button(onClick = onConfirmClearAll) {
                    Text(stringResource(R.string.aimi_ctx_delete))
                }
            },
            dismissButton = {
                OutlinedButton(onClick = onDismissClearAllDialog) {
                    Text(stringResource(R.string.aimi_ctx_cancel))
                }
            }
        )
    }

    parseFailureMessage?.let { msg ->
        AlertDialog(
            onDismissRequest = onDismissParseFailureDialog,
            title = { Text(stringResource(R.string.aimi_ctx_parse_failed_title)) },
            text = { Text(msg) },
            confirmButton = {
                Button(onClick = onDismissParseFailureDialog) {
                    Text(stringResource(R.string.aimi_ctx_ok))
                }
            }
        )
    }
}
