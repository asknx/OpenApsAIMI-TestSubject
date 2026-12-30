package app.aaps.plugins.aps.openAPSAIMI.advisor.meal.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.aaps.plugins.aps.R
import app.aaps.plugins.aps.openAPSAIMI.advisor.meal.EstimationResult
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MealAdvisorScreen(
    selectedBitmap: Bitmap?,
    description: String,
    onDescriptionChange: (String) -> Unit,
    isAnalyzing: Boolean,
    onAnalyzeClick: () -> Unit,
    onCameraClick: () -> Unit,
    onBarcodeClick: () -> Unit,
    onGalleryClick: () -> Unit,
    currentEstimate: EstimationResult?,
    carbsText: String,
    onCarbsChange: (String) -> Unit,
    fatText: String,
    onFatChange: (String) -> Unit,
    proteinText: String,
    onProteinChange: (String) -> Unit,
    showServingWeight: Boolean,
    servingGramsText: String,
    onServingGramsChange: (String) -> Unit,
    packageGramsHint: Double?,
    baseServingDescription: String,
    fpuAdvisorEnabled: Boolean,
    eCarbsEnabled: Boolean,
    onECarbsEnabledChange: (Boolean) -> Unit,
    eCarbsText: String,
    onECarbsChange: (String) -> Unit,
    delayText: String,
    onDelayChange: (String) -> Unit,
    durationText: String,
    onDurationChange: (String) -> Unit,
    fpuUnits: Double,
    fpuKcal: Double,
    fpuBelowThreshold: Boolean,
    fpuThreshold: Double,
    fpuClampedToMax: Boolean,
    fpuMaxECarbs: Int,
    effectiveFastCarbs: Int,
    effectiveECarbs: Int,
    effectiveDelayMin: Int,
    effectiveDurationMin: Int,
    proposalButtonText: String,
    reasoningText: String,
    onConfirmClick: () -> Unit,
    onBackClick: () -> Unit,
    showConfirmDialog: Boolean,
    confirmDialogMessage: String,
    onDismissConfirmDialog: () -> Unit,
    onToWizardClick: () -> Unit,
    onAimiProposeClick: () -> Unit,
    onRecordOnlyClick: () -> Unit,
    showFatSecretBlockedDialog: Boolean,
    onDismissFatSecretDialog: () -> Unit,
    activeProviderName: String,
    onSwitchProviderClick: () -> Unit,
    onFpuSettingsClick: () -> Unit,
    canSubmit: Boolean = true
) {
    val canAnalyze = !isAnalyzing && (selectedBitmap != null || description.trim().length >= 3)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.aimi_meal_title)) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.aimi_meal_back))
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
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // --- Provider switcher & FPU settings quick links ---
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onSwitchProviderClick,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = activeProviderName.ifBlank { stringResource(R.string.aimi_meal_switch_provider) },
                        maxLines = 1,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                OutlinedButton(
                    onClick = onFpuSettingsClick,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.aimi_meal_fpu_settings),
                        maxLines = 1,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }

            // --- Image Card / Preview ---
            ElevatedCard(
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    if (selectedBitmap != null) {
                        Image(
                            bitmap = selectedBitmap.asImageBitmap(),
                            contentDescription = stringResource(R.string.aimi_meal_photo_desc),
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(20.dp)),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(16.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Restaurant,
                                contentDescription = null,
                                modifier = Modifier.size(48.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.aimi_meal_photo_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            )
                        }
                    }
                }
            }

            // --- Context / Text Meal Description Input ---
            OutlinedTextField(
                value = description,
                onValueChange = onDescriptionChange,
                label = { Text(stringResource(R.string.aimi_meal_context_label)) },
                placeholder = { Text(stringResource(R.string.aimi_meal_context_placeholder)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = false,
                maxLines = 3,
                shape = RoundedCornerShape(12.dp)
            )

            // --- Action Buttons Row ---
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onCameraClick,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.aimi_meal_btn_camera), maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
                FilledTonalButton(
                    onClick = onBarcodeClick,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.aimi_meal_btn_barcode), maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
                FilledTonalButton(
                    onClick = onGalleryClick,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.aimi_meal_btn_gallery), maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
            }

            // --- Analyze Button (photo OR text >= 3 chars) ---
            Button(
                onClick = onAnalyzeClick,
                enabled = canAnalyze,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                if (isAnalyzing) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(stringResource(R.string.aimi_meal_analyzing))
                } else {
                    val labelRes = if (selectedBitmap != null) {
                        R.string.aimi_meal_btn_analyze_photo
                    } else {
                        R.string.aimi_meal_btn_analyze_text
                    }
                    Text(
                        text = stringResource(labelRes),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            if (selectedBitmap == null && description.trim().length < 3 && currentEstimate == null) {
                Text(
                    text = stringResource(R.string.aimi_meal_enter_description_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }

            // --- Results Section ---
            if (currentEstimate != null) {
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
                        // Confidence Badge
                        val (badgeColor, badgeText) = when (currentEstimate.confidence.uppercase(Locale.ROOT)) {
                            "HIGH" -> Color(0xFF065F46) to stringResource(R.string.aimi_meal_confidence_high)
                            "MEDIUM" -> Color(0xFF92400E) to stringResource(R.string.aimi_meal_confidence_medium)
                            else -> Color(0xFF991B1B) to stringResource(R.string.aimi_meal_confidence_low)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(badgeColor)
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                                .align(Alignment.CenterHorizontally)
                        ) {
                            Text(
                                text = badgeText,
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        // Meal Description
                        Text(
                            text = currentEstimate.description,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )

                        // Identified Items
                        if (currentEstimate.visibleItems.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.aimi_meal_identified_items),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            currentEstimate.visibleItems.forEach { item ->
                                Text(
                                    text = "• ${item.name} (${item.amountInfo})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // Barcode Serving Weight scaler
                        if (showServingWeight) {
                            OutlinedTextField(
                                value = servingGramsText,
                                onValueChange = onServingGramsChange,
                                label = { Text(stringResource(R.string.aimi_meal_label_serving_g)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(8.dp)
                            )
                            if (packageGramsHint != null && packageGramsHint > 0.0) {
                                Text(
                                    text = stringResource(
                                        R.string.aimi_meal_package_hint,
                                        packageGramsHint,
                                        baseServingDescription
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // Editable Macros Row: Carbs / Fat / Protein
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = carbsText,
                                onValueChange = onCarbsChange,
                                label = { Text(stringResource(R.string.aimi_meal_label_carbs)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp),
                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center
                                )
                            )
                            OutlinedTextField(
                                value = fatText,
                                onValueChange = onFatChange,
                                label = { Text(stringResource(R.string.aimi_meal_label_fat)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp),
                                textStyle = MaterialTheme.typography.bodyLarge.copy(textAlign = TextAlign.Center)
                            )
                            OutlinedTextField(
                                value = proteinText,
                                onValueChange = onProteinChange,
                                label = { Text(stringResource(R.string.aimi_meal_label_protein)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(8.dp),
                                textStyle = MaterialTheme.typography.bodyLarge.copy(textAlign = TextAlign.Center)
                            )
                        }

                        // Absorption Kinetics block (from LLM when present)
                        if (currentEstimate.absorptionDelayMin != null || currentEstimate.absorptionDurationMin != null || currentEstimate.kineticNote.isNotBlank()) {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = stringResource(R.string.aimi_meal_kinetic_header),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.aimi_meal_kinetic_summary,
                                            currentEstimate.mealType,
                                            currentEstimate.absorptionDelayMin ?: effectiveDelayMin,
                                            currentEstimate.absorptionDurationMin ?: effectiveDurationMin
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (currentEstimate.kineticNote.isNotBlank()) {
                                        Text(
                                            text = currentEstimate.kineticNote,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }

                        // --- Warsaw FPU / eCarbs Controls ---
                        if (fpuAdvisorEnabled) {
                            HorizontalDivider()

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = stringResource(R.string.aimi_meal_ecarbs_toggle),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                Switch(
                                    checked = eCarbsEnabled,
                                    onCheckedChange = onECarbsEnabledChange
                                )
                            }

                            if (eCarbsEnabled) {
                                if (fpuBelowThreshold && effectiveECarbs == 0) {
                                    Text(
                                        text = stringResource(
                                            R.string.aimi_meal_fpu_below_threshold,
                                            fpuUnits,
                                            fpuThreshold
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    Text(
                                        text = stringResource(
                                            R.string.aimi_meal_fpu_summary,
                                            fpuUnits,
                                            fpuKcal.toInt(),
                                            effectiveECarbs,
                                            effectiveDelayMin,
                                            effectiveDurationMin
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }

                                if (fpuClampedToMax) {
                                    Text(
                                        text = stringResource(R.string.aimi_meal_fpu_clamped, fpuMaxECarbs),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = eCarbsText,
                                        onValueChange = onECarbsChange,
                                        label = { Text(stringResource(R.string.aimi_meal_label_ecarbs)) },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        singleLine = true,
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    OutlinedTextField(
                                        value = delayText,
                                        onValueChange = onDelayChange,
                                        label = { Text(stringResource(R.string.aimi_meal_label_delay)) },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        singleLine = true,
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    OutlinedTextField(
                                        value = durationText,
                                        onValueChange = onDurationChange,
                                        label = { Text(stringResource(R.string.aimi_meal_label_duration)) },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        singleLine = true,
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                }

                                if (effectiveFastCarbs == 0 && effectiveECarbs > 0) {
                                    Text(
                                        text = stringResource(R.string.aimi_meal_ecarbs_only_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.tertiary
                                    )
                                }
                            } else {
                                Text(
                                    text = stringResource(R.string.aimi_meal_ecarbs_toggle_off_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // Recommended Carbs Reason
                        if (currentEstimate.recommendedCarbsReason.isNotEmpty()) {
                            Text(
                                text = currentEstimate.recommendedCarbsReason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        // Risk Warning
                        if (currentEstimate.hiddenCarbRisk == "HIGH" || currentEstimate.needsManualConfirmation) {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.aimi_meal_high_risk_prefix,
                                        currentEstimate.insulinRelevantNotes.joinToString(", ")
                                    ),
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }

                        // Reasoning
                        if (reasoningText.isNotEmpty()) {
                            Text(
                                text = reasoningText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        if (!canSubmit) {
                            Text(
                                text = stringResource(R.string.aimi_meal_nothing_to_record),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        // Review & choose one of 3 exit paths
                        Button(
                            onClick = onConfirmClick,
                            enabled = canSubmit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(60.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF10B981)
                            )
                        ) {
                            Text(
                                text = proposalButtonText.ifBlank { stringResource(R.string.aimi_meal_btn_review_actions) },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                                color = Color.White
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    // --- Confirmation Dialog: Strictly 3 clean exit paths (no direct bolus bypass) ---
    if (showConfirmDialog) {
        AlertDialog(
            onDismissRequest = onDismissConfirmDialog,
            title = { Text(stringResource(R.string.aimi_meal_confirm_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(confirmDialogMessage)
                    Text(
                        text = stringResource(R.string.aimi_meal_confirm_wizard_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Button(
                        onClick = onToWizardClick,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.aimi_meal_btn_to_wizard))
                    }
                    FilledTonalButton(
                        onClick = onAimiProposeClick,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.aimi_meal_btn_transfer_aimi))
                    }
                    OutlinedButton(
                        onClick = onRecordOnlyClick,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.aimi_meal_btn_record_only))
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = onDismissConfirmDialog) {
                    Text(stringResource(R.string.aimi_meal_close))
                }
            }
        )
    }

    // --- FatSecret IP Restriction Dialog ---
    if (showFatSecretBlockedDialog) {
        AlertDialog(
            onDismissRequest = onDismissFatSecretDialog,
            title = { Text(stringResource(R.string.aimi_meal_fatsecret_blocked_title)) },
            text = { Text(stringResource(R.string.aimi_meal_fatsecret_blocked_body)) },
            confirmButton = {
                Button(onClick = onDismissFatSecretDialog) {
                    Text(stringResource(R.string.aimi_meal_ok))
                }
            }
        )
    }
}
