package app.aaps.plugins.aps.openAPSAIMI.advisor.meal

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.IDs
import app.aaps.core.data.model.WarsawFpuCalculator
import app.aaps.core.data.model.WarsawFpuConfig
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.MetroAppCompatActivity
import app.aaps.plugins.aps.R
import app.aaps.plugins.aps.openAPSAIMI.advisor.meal.ui.MealAdvisorScreen
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

class MealAdvisorActivity : MetroAppCompatActivity() {

    @Inject lateinit var preferences: Preferences
    @Inject lateinit var persistenceLayer: app.aaps.core.interfaces.db.PersistenceLayer
    @Inject lateinit var profileFunction: app.aaps.core.interfaces.profile.ProfileFunction
    @Inject lateinit var dateUtil: app.aaps.core.interfaces.utils.DateUtil
    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var uiInteraction: app.aaps.core.interfaces.ui.UiInteraction
    @Inject lateinit var loop: app.aaps.core.interfaces.aps.Loop
    @Inject lateinit var geminiOAuthManager: app.aaps.plugins.aps.openAPSAIMI.llm.gemini.GeminiOAuthManager
    @Inject lateinit var iobCobCalculator: app.aaps.core.interfaces.iob.IobCobCalculator
    @Inject lateinit var fatSecretService: FatSecretService
    @Inject lateinit var openFoodFactsService: OpenFoodFactsService
    @Inject lateinit var constraints: app.aaps.core.interfaces.constraints.ConstraintsChecker

    private lateinit var recognitionService: FoodRecognitionService
    private val requestImageCapture = 1
    private val requestImagePick = 2
    private val requestBarcodeScan = 3

    private val selectedBitmap = mutableStateOf<Bitmap?>(null)
    private val description = mutableStateOf("")
    private val isAnalyzing = mutableStateOf(false)
    private val currentEstimate = mutableStateOf<EstimationResult?>(null)

    private val carbsText = mutableStateOf("")
    private val fatText = mutableStateOf("")
    private val proteinText = mutableStateOf("")

    // Barcode serving scaling state
    private val showServingWeight = mutableStateOf(false)
    private val servingGramsText = mutableStateOf("")
    private var barcodeBaseGrams: Double? = null
    private var barcodeBaseCarbs: Double = 0.0
    private var barcodeBaseFat: Double = 0.0
    private var barcodeBaseProtein: Double = 0.0
    private val barcodePackageGrams = mutableStateOf<Double?>(null)
    private val barcodeBaseServingDesc = mutableStateOf("")

    // Warsaw FPU / eCarbs state
    private val fpuAdvisorEnabled = mutableStateOf(true)
    private val eCarbsEnabled = mutableStateOf(false)
    private val eCarbsText = mutableStateOf("0")
    private val delayText = mutableStateOf("60")
    private val durationText = mutableStateOf("180")
    private val fpuUnits = mutableDoubleStateOf(0.0)
    private val fpuKcal = mutableDoubleStateOf(0.0)
    private val fpuBelowThreshold = mutableStateOf(true)
    private val fpuThreshold = mutableDoubleStateOf(1.0)
    private val fpuClampedToMax = mutableStateOf(false)
    private val fpuMaxECarbs = mutableIntStateOf(100)
    private var manualECarbsOverride = false
    private var manualTimingOverride = false
    private var lastLlmDelayMin: Int? = null
    private var lastLlmDurationMin: Int? = null

    private val proposalButtonText = mutableStateOf("")
    private val reasoningText = mutableStateOf("")
    private val showConfirmDialog = mutableStateOf(false)
    private val confirmDialogMessage = mutableStateOf("")
    private val showFatSecretBlockedDialog = mutableStateOf(false)
    private val showProviderDialog = mutableStateOf(false)
    private val activeProviderName = mutableStateOf("")

    private data class Confirmation(
        val fastCarbs: Int,
        val fat: Double,
        val protein: Double,
        val eCarbs: Int,
        val delayMin: Int,
        val durationMin: Int,
        val eCarbsEnabled: Boolean,
        val description: String,
        val dose: MealDose?
    )

    private val pending = mutableStateOf<Confirmation?>(null)
    private var submitting = false
    private var calculationId = 0L

    private fun readFpuConfig(): WarsawFpuConfig = WarsawFpuConfig(
        thresholdFpu = preferences.get(DoubleKey.AimiFpuThresholdFpu),
        factorPercent = preferences.get(IntKey.AimiFpuFactorPercent),
        defaultDelayMin = preferences.get(IntKey.AimiFpuDefaultDelayMin),
        defaultDurationMin = preferences.get(IntKey.AimiFpuDefaultDurationMin),
        minDelayMin = preferences.get(IntKey.AimiFpuMinDelayMin),
        maxDelayMin = preferences.get(IntKey.AimiFpuMaxDelayMin),
        minDurationMin = preferences.get(IntKey.AimiFpuMinDurationMin),
        maxDurationMin = preferences.get(IntKey.AimiFpuMaxDurationMin),
        maxECarbsGrams = preferences.get(IntKey.AimiFpuMaxECarbsGrams),
        useLlmTiming = preferences.get(BooleanKey.AimiFpuUseLlmTiming)
    ).sanitize()

    private fun parseNonNegativeDouble(raw: String): Double =
        raw.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0

    private fun parseNonNegativeInt(raw: String): Int =
        raw.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.roundToInt() ?: 0

    private fun currentFastCarbsInt(): Int = parseNonNegativeInt(carbsText.value)
    private fun currentFat(): Double = parseNonNegativeDouble(fatText.value)
    private fun currentProtein(): Double = parseNonNegativeDouble(proteinText.value)

    private fun effectiveECarbsInt(): Int {
        if (!fpuAdvisorEnabled.value || !eCarbsEnabled.value) return 0
        val cfg = readFpuConfig()
        return WarsawFpuCalculator.clampECarbsGrams(parseNonNegativeInt(eCarbsText.value), cfg)
    }

    private fun effectiveDelayMinutes(): Int {
        val cfg = readFpuConfig()
        return WarsawFpuCalculator.clampDelayMinutes(parseNonNegativeInt(delayText.value), cfg)
    }

    private fun effectiveDurationMinutes(): Int {
        val cfg = readFpuConfig()
        val raw = parseNonNegativeInt(durationText.value).takeIf { it > 0 } ?: cfg.defaultDurationMin
        return WarsawFpuCalculator.clampDurationMinutes(raw, cfg)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        activeProviderName.value = preferences.get(StringKey.AimiAdvisorProvider)
        refreshFpuPreferences(resetToggle = true)
        proposalButtonText.value = getString(R.string.aimi_meal_btn_review_actions)
        recognitionService = FoodRecognitionService(this, preferences, persistenceLayer, geminiOAuthManager)

        setContent {
            AapsTheme {
                val fastCarbsNow = currentFastCarbsInt()
                val eCarbsNow = effectiveECarbsInt()
                val canSubmit = fastCarbsNow > 0 || eCarbsNow > 0

                MealAdvisorScreen(
                    selectedBitmap = selectedBitmap.value,
                    description = description.value,
                    onDescriptionChange = { description.value = it },
                    isAnalyzing = isAnalyzing.value,
                    onAnalyzeClick = { triggerAnalysis() },
                    onCameraClick = { dispatchTakePictureIntent() },
                    onBarcodeClick = { dispatchBarcodeScanIntent() },
                    onGalleryClick = { dispatchPickPictureIntent() },
                    currentEstimate = currentEstimate.value,
                    carbsText = carbsText.value,
                    onCarbsChange = {
                        carbsText.value = it
                        recalculateProposal()
                    },
                    fatText = fatText.value,
                    onFatChange = {
                        fatText.value = it
                        manualECarbsOverride = false
                        recalculateFpu()
                        recalculateProposal()
                    },
                    proteinText = proteinText.value,
                    onProteinChange = {
                        proteinText.value = it
                        manualECarbsOverride = false
                        recalculateFpu()
                        recalculateProposal()
                    },
                    showServingWeight = showServingWeight.value,
                    servingGramsText = servingGramsText.value,
                    onServingGramsChange = { onServingWeightEdited(it) },
                    packageGramsHint = barcodePackageGrams.value,
                    baseServingDescription = barcodeBaseServingDesc.value,
                    fpuAdvisorEnabled = fpuAdvisorEnabled.value,
                    eCarbsEnabled = eCarbsEnabled.value,
                    onECarbsEnabledChange = {
                        eCarbsEnabled.value = it
                        recalculateFpu()
                        recalculateProposal()
                    },
                    eCarbsText = eCarbsText.value,
                    onECarbsChange = {
                        eCarbsText.value = it
                        manualECarbsOverride = true
                        recalculateProposal()
                    },
                    delayText = delayText.value,
                    onDelayChange = {
                        delayText.value = it
                        manualTimingOverride = true
                    },
                    durationText = durationText.value,
                    onDurationChange = {
                        durationText.value = it
                        manualTimingOverride = true
                    },
                    fpuUnits = fpuUnits.doubleValue,
                    fpuKcal = fpuKcal.doubleValue,
                    fpuBelowThreshold = fpuBelowThreshold.value,
                    fpuThreshold = fpuThreshold.doubleValue,
                    fpuClampedToMax = fpuClampedToMax.value,
                    fpuMaxECarbs = fpuMaxECarbs.intValue,
                    effectiveFastCarbs = fastCarbsNow,
                    effectiveECarbs = eCarbsNow,
                    effectiveDelayMin = effectiveDelayMinutes(),
                    effectiveDurationMin = effectiveDurationMinutes(),
                    proposalButtonText = proposalButtonText.value,
                    reasoningText = reasoningText.value,
                    onConfirmClick = { confirmAction() },
                    onBackClick = { finish() },
                    showConfirmDialog = showConfirmDialog.value,
                    confirmDialogMessage = confirmDialogMessage.value,
                    onDismissConfirmDialog = {
                        pending.value = null
                        showConfirmDialog.value = false
                    },
                    onToWizardClick = { openInBolusWizard() },
                    onAimiProposeClick = { submit(isAimiPropose = true) },
                    onRecordOnlyClick = { submit(isAimiPropose = false) },
                    showFatSecretBlockedDialog = showFatSecretBlockedDialog.value,
                    onDismissFatSecretDialog = { showFatSecretBlockedDialog.value = false },
                    activeProviderName = activeProviderName.value,
                    onSwitchProviderClick = { showProviderDialog.value = true },
                    onFpuSettingsClick = { openFpuSettings() },
                    canSubmit = canSubmit
                )

                if (showProviderDialog.value) {
                    val providers = listOf("GEMINI", "OPENAI", "DEEPSEEK", "CLAUDE", "GLM", "GROK", "OPENROUTER", "GROQ", "CUSTOM")
                    AlertDialog(
                        onDismissRequest = { showProviderDialog.value = false },
                        title = { Text(getString(R.string.aimi_meal_select_provider)) },
                        text = {
                            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                                providers.forEach { prov ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                preferences.put(StringKey.AimiAdvisorProvider, prov)
                                                activeProviderName.value = prov
                                                showProviderDialog.value = false
                                            }
                                            .padding(vertical = 10.dp)
                                    ) {
                                        RadioButton(
                                            selected = activeProviderName.value.equals(prov, ignoreCase = true),
                                            onClick = {
                                                preferences.put(StringKey.AimiAdvisorProvider, prov)
                                                activeProviderName.value = prov
                                                showProviderDialog.value = false
                                            }
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(prov)
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showProviderDialog.value = false }) {
                                Text(getString(R.string.aimi_meal_close))
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshFpuPreferences(resetToggle = false)
        if (currentEstimate.value != null) {
            recalculateFpu()
            recalculateProposal()
        }
    }

    private fun refreshFpuPreferences(resetToggle: Boolean) {
        val cfg = readFpuConfig()
        fpuAdvisorEnabled.value = preferences.get(BooleanKey.AimiFpuMealAdvisorEnabled)
        fpuThreshold.doubleValue = cfg.thresholdFpu
        fpuMaxECarbs.intValue = cfg.maxECarbsGrams
        if (resetToggle) {
            eCarbsEnabled.value = fpuAdvisorEnabled.value && preferences.get(BooleanKey.AimiFpuDefaultToggleOn)
            delayText.value = cfg.defaultDelayMin.toString()
            durationText.value = cfg.defaultDurationMin.toString()
        }
    }

    private fun openFpuSettings() {
        val intent = Intent().apply {
            setClassName(this@MealAdvisorActivity, "app.aaps.ComposeMainActivity")
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("aimi_open_preference_screen", "AIMI_FPU")
        }
        startActivity(intent)
    }

    private fun dispatchTakePictureIntent() {
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) != 0) {
            ActivityCompat.requestPermissions(this, arrayOf(android.Manifest.permission.CAMERA), 100)
        } else {
            val intent = Intent(this, MealAdvisorCameraActivity::class.java).apply {
                putExtra(MealAdvisorCameraActivity.EXTRA_MODE, MealAdvisorCameraActivity.MODE_CAMERA)
            }
            startActivityForResult(intent, requestImageCapture)
        }
    }

    private fun dispatchPickPictureIntent() {
        val intent = Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        startActivityForResult(intent, requestImagePick)
    }

    private fun dispatchBarcodeScanIntent() {
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) != 0) {
            ActivityCompat.requestPermissions(this, arrayOf(android.Manifest.permission.CAMERA), 100)
        } else {
            val intent = Intent(this, MealAdvisorCameraActivity::class.java).apply {
                putExtra(MealAdvisorCameraActivity.EXTRA_MODE, MealAdvisorCameraActivity.MODE_BARCODE)
            }
            startActivityForResult(intent, requestBarcodeScan)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK) {
            when (requestCode) {
                requestImageCapture -> {
                    data?.data?.let { uri ->
                        contentResolver.openInputStream(uri)?.use {
                            android.graphics.BitmapFactory.decodeStream(it)?.let { bmp ->
                                selectedBitmap.value = bmp
                            }
                        }
                    } ?: (data?.extras?.get("data") as? Bitmap)?.let { bmp ->
                        selectedBitmap.value = bmp
                    }
                }
                requestImagePick -> {
                    data?.data?.let { uri ->
                        contentResolver.openInputStream(uri)?.use {
                            android.graphics.BitmapFactory.decodeStream(it)?.let { bmp ->
                                selectedBitmap.value = bmp
                            }
                        }
                    }
                }
                requestBarcodeScan -> {
                    data?.getStringExtra("barcode")?.let { barcode ->
                        Toast.makeText(this@MealAdvisorActivity, "Barcode: $barcode", Toast.LENGTH_SHORT).show()
                        fetchBarcodeData(barcode)
                    }
                }
            }
        }
    }

    private fun triggerAnalysis() {
        val bmp = selectedBitmap.value
        val desc = description.value.trim()
        if (bmp != null) {
            runImageAnalysis(bmp)
        } else if (desc.length >= 3) {
            runTextAnalysis(desc)
        } else {
            Toast.makeText(this, R.string.aimi_meal_enter_description_hint, Toast.LENGTH_SHORT).show()
        }
    }

    private fun fetchBarcodeData(barcode: String) {
        val dbMode = preferences.get(StringKey.AimiFoodDatabaseProvider)
        val providerName = when (dbMode) {
            "FATSECRET" -> "FatSecret"
            "MIXED" -> "OpenFoodFacts + FatSecret"
            else -> "Open Food Facts"
        }

        lifecycleScope.launch {
            var product: FatSecretService.ProductInfo? = null
            var resolvedProvider = "Open Food Facts"

            when (dbMode) {
                "FATSECRET" -> {
                    product = fatSecretService.findProductByBarcode(barcode)
                    resolvedProvider = "FatSecret"
                }
                "MIXED" -> {
                    val offProduct = openFoodFactsService.findProductByBarcode(barcode)
                    if (offProduct != null) {
                        product = FatSecretService.ProductInfo(
                            name = offProduct.name,
                            carbs = offProduct.carbs,
                            protein = offProduct.protein,
                            fat = offProduct.fat,
                            calories = offProduct.calories,
                            servingDescription = offProduct.servingDescription,
                            servingGrams = offProduct.servingGrams,
                            packageGrams = offProduct.packageGrams
                        )
                        resolvedProvider = "Open Food Facts"
                    } else {
                        product = fatSecretService.findProductByBarcode(barcode)
                        resolvedProvider = "FatSecret"
                    }
                }
                else -> {
                    val offProduct = openFoodFactsService.findProductByBarcode(barcode)
                    if (offProduct != null) {
                        product = FatSecretService.ProductInfo(
                            name = offProduct.name,
                            carbs = offProduct.carbs,
                            protein = offProduct.protein,
                            fat = offProduct.fat,
                            calories = offProduct.calories,
                            servingDescription = offProduct.servingDescription,
                            servingGrams = offProduct.servingGrams,
                            packageGrams = offProduct.packageGrams
                        )
                    }
                    resolvedProvider = "Open Food Facts"
                }
            }

            if (product != null) {
                if (product.name == "IP_BLOCKED") {
                    showFatSecretBlockedDialog.value = true
                    return@launch
                }

                val barcodeInfo = "$resolvedProvider Data: ${product.name} " +
                    "(${product.carbs}g C, ${product.protein}g P, ${product.fat}g F, ${product.calories}kcal per ${product.servingDescription})."

                val currentText = description.value.trim()
                description.value = if (currentText.isEmpty()) {
                    "$resolvedProvider: ${product.name}"
                } else {
                    "$currentText ($resolvedProvider: ${product.name})"
                }

                Toast.makeText(this@MealAdvisorActivity, product.name, Toast.LENGTH_LONG).show()

                if (selectedBitmap.value != null) {
                    runImageAnalysis(selectedBitmap.value!!, barcodeInfo)
                } else {
                    updateUIWithBarcodeData(product, resolvedProvider)
                }
            } else {
                Toast.makeText(this@MealAdvisorActivity, "$providerName: not found", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun formatOneDecimal(value: Double): String {
        val rounded = (value * 10.0).roundToInt() / 10.0
        return if (rounded == rounded.roundToInt().toDouble()) {
            rounded.roundToInt().toString()
        } else {
            String.format(Locale.US, "%.1f", rounded)
        }
    }

    private fun updateUIWithBarcodeData(product: FatSecretService.ProductInfo, providerName: String) {
        val baseGrams = product.servingGrams?.takeIf { it > 0.0 }
        barcodeBaseGrams = baseGrams
        barcodeBaseCarbs = product.carbs
        barcodeBaseFat = product.fat
        barcodeBaseProtein = product.protein
        barcodePackageGrams.value = product.packageGrams
        barcodeBaseServingDesc.value = product.servingDescription
        showServingWeight.value = baseGrams != null
        servingGramsText.value = baseGrams?.let { formatOneDecimal(it) } ?: ""

        val result = EstimationResult(
            description = product.name,
            visibleItems = listOf(VisibleFoodItem(product.name, product.servingDescription)),
            uncertainItems = emptyList(),
            carbs = MacroRange(product.carbs, product.carbs, product.carbs),
            protein = MacroRange(product.protein, product.protein, product.protein),
            fat = MacroRange(product.fat, product.fat, product.fat),
            fpuEquivalent = ((product.fat * 9.0 + product.protein * 4.0) / 10.0 * 2.0).roundToInt() / 2.0,
            glycemicIndex = "MEDIUM",
            absorptionSpeed = "MIXED",
            confidence = "HIGH",
            portionConfidence = "HIGH",
            hiddenCarbRisk = "LOW",
            needsManualConfirmation = false,
            insulinRelevantNotes = emptyList(),
            reasoning = "$providerName (${product.servingDescription}).",
            recommendedCarbsForDose = product.carbs,
            recommendedCarbsReason = providerName,
            fpuUnits = WarsawFpuCalculator.calculateFpuUnits(product.fat, product.protein),
            absorptionDelayMin = null,
            absorptionDurationMin = null,
            mealType = "MIXED",
            kineticNote = ""
        )
        currentEstimate.value = result
        applyEstimateToFields(result)
    }

    private fun onServingWeightEdited(raw: String) {
        servingGramsText.value = raw
        val baseGrams = barcodeBaseGrams ?: return
        val newGrams = parseNonNegativeDouble(raw)
        if (newGrams <= 0.0 || baseGrams <= 0.0) return
        val factor = newGrams / baseGrams
        carbsText.value = formatOneDecimal(barcodeBaseCarbs * factor)
        fatText.value = formatOneDecimal(barcodeBaseFat * factor)
        proteinText.value = formatOneDecimal(barcodeBaseProtein * factor)
        manualECarbsOverride = false
        recalculateFpu()
        recalculateProposal()
    }

    private fun runImageAnalysis(bitmap: Bitmap, customInfo: String = "") {
        val rawDesc = description.value.trim()
        val userDesc = if (rawDesc.length >= 3 && rawDesc.any { it.isLetter() }) rawDesc else ""
        val finalDesc = if (customInfo.isNotEmpty()) "$customInfo. User Note: $userDesc" else userDesc

        isAnalyzing.value = true
        showServingWeight.value = false
        barcodeBaseGrams = null
        barcodePackageGrams.value = null

        lifecycleScope.launch {
            try {
                val result = recognitionService.estimateCarbsFromImage(bitmap, finalDesc)
                currentEstimate.value = result
                applyEstimateToFields(result)
            } catch (e: Exception) {
                Toast.makeText(this@MealAdvisorActivity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                isAnalyzing.value = false
            }
        }
    }

    private fun runTextAnalysis(userDesc: String) {
        isAnalyzing.value = true
        showServingWeight.value = false
        barcodeBaseGrams = null
        barcodePackageGrams.value = null

        lifecycleScope.launch {
            try {
                val result = recognitionService.estimateCarbsFromText(userDesc)
                currentEstimate.value = result
                applyEstimateToFields(result)
            } catch (e: Exception) {
                Toast.makeText(this@MealAdvisorActivity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                isAnalyzing.value = false
            }
        }
    }

    private fun applyEstimateToFields(result: EstimationResult) {
        carbsText.value = formatOneDecimal(result.recommendedCarbsForDose)
        fatText.value = formatOneDecimal(result.fat.estimate)
        proteinText.value = formatOneDecimal(result.protein.estimate)
        lastLlmDelayMin = result.absorptionDelayMin
        lastLlmDurationMin = result.absorptionDurationMin
        manualECarbsOverride = false
        manualTimingOverride = false
        reasoningText.value = result.reasoning
        recalculateFpu()
        recalculateProposal()
    }

    private fun recalculateFpu() {
        val cfg = readFpuConfig()
        fpuThreshold.doubleValue = cfg.thresholdFpu
        fpuMaxECarbs.intValue = cfg.maxECarbsGrams
        val calc = WarsawFpuCalculator.calculate(
            fatGrams = currentFat(),
            proteinGrams = currentProtein(),
            config = cfg,
            llmDelayMin = lastLlmDelayMin,
            llmDurationMin = lastLlmDurationMin
        )
        fpuUnits.doubleValue = calc.fpuUnits
        fpuKcal.doubleValue = calc.kcalFromFatProtein
        fpuBelowThreshold.value = calc.belowThreshold
        fpuClampedToMax.value = calc.wasClampedToMax
        if (!manualECarbsOverride) {
            eCarbsText.value = calc.eCarbsGrams.toString()
        }
        if (!manualTimingOverride) {
            delayText.value = (if (calc.belowThreshold) cfg.defaultDelayMin else calc.delayMinutes).toString()
            durationText.value = (if (calc.belowThreshold) cfg.defaultDurationMin else calc.durationMinutes).toString()
        }
    }

    data class MealDose(
        val mealInsulin: Double,
        val correctionInsulin: Double,
        val totalIob: Double,
        val currentCob: Double,
        val netIob: Double,
        val totalInsulin: Double,
        val bg: Double,
        val timestamp: Long
    )

    private suspend fun calculateMealDose(carbs: Double): MealDose? {
        val profile = profileFunction.getProfile() ?: return null
        val ic = profile.getIc().takeIf { it.isFinite() && it > 0.1 } ?: return null
        val isf = profile.getIsfMgdl("MealAdvisor")

        val mealInsulin = carbs / ic
        val reading = persistenceLayer.getLastGlucoseValue() ?: return null
        if (!reading.isValid || dateUtil.now() - reading.timestamp !in 0L..app.aaps.plugins.aps.openAPSAIMI.GlucoseStatusCalculatorAimi.Defaults.FRESHNESS_MIN * 60_000L) return null
        val lastBg = reading.value
        if (!isf.isFinite() || isf <= 1 || !lastBg.isFinite() || lastBg <= 0) return null
        val target = profile.getTargetMgdl()

        val bolusIob = iobCobCalculator.calculateIobFromBolus().iob
        val basalIob = iobCobCalculator.calculateIobFromTempBasalsIncludingConvertedExtended().basaliob
        val totalIob = bolusIob + basalIob
        val currentCob = iobCobCalculator.getMealDataWithWaitingForCalculationFinish().mealCOB

        val insulinReservedForCob = currentCob / ic
        val netIob = (totalIob - insulinReservedForCob).coerceAtLeast(0.0)
        val correctionInsulin = if (isf > 1.0) (lastBg - target) / isf else 0.0
        val totalInsulin = (mealInsulin + correctionInsulin - netIob).coerceAtLeast(0.0)

        if (!totalInsulin.isFinite()) return null
        val allowed = constraints.applyBolusConstraints(ConstraintObject(totalInsulin, aapsLogger)).value()
        if (!allowed.isFinite() || allowed < 0 || (totalInsulin > 0.05 && allowed <= 0.05)) return null
        return MealDose(
            mealInsulin = mealInsulin,
            correctionInsulin = correctionInsulin,
            totalIob = totalIob,
            currentCob = currentCob,
            netIob = netIob,
            totalInsulin = if (totalInsulin <= 0.05) 0.0 else allowed,
            bg = lastBg,
            timestamp = reading.timestamp
        )
    }

    private fun recalculateProposal() {
        val id = ++calculationId
        val fastCarbs = currentFastCarbsInt()
        val eCarbs = effectiveECarbsInt()
        lifecycleScope.launch(Dispatchers.Default) {
            try {
                val dose = if (fastCarbs > 0) calculateMealDose(fastCarbs.toDouble()) else null
                withContext(Dispatchers.Main) {
                    if (id != calculationId || submitting) return@withContext
                    if (fastCarbs == 0 && eCarbs == 0) {
                        proposalButtonText.value = getString(R.string.aimi_meal_btn_review_actions)
                        return@withContext
                    }
                    val base = getString(R.string.aimi_meal_btn_review_actions)
                    val summary = if (dose != null) {
                        "$base\n${fastCarbs}g + ${eCarbs}g eCarbs (≈ %.1f U)".format(Locale.US, dose.totalInsulin)
                    } else {
                        "$base\n${fastCarbs}g + ${eCarbs}g eCarbs"
                    }
                    proposalButtonText.value = summary
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    if (id == calculationId && !submitting) {
                        proposalButtonText.value = getString(R.string.aimi_meal_btn_review_actions)
                    }
                }
            }
        }
    }

    private suspend fun validatedDose(carbs: Double) = withContext(Dispatchers.IO) {
        try {
            calculateMealDose(carbs)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun confirmAction() {
        if (submitting || showConfirmDialog.value) return
        val fastCarbs = currentFastCarbsInt()
        val fat = currentFat()
        val protein = currentProtein()
        val eCarbsOn = fpuAdvisorEnabled.value && eCarbsEnabled.value
        val eCarbs = if (eCarbsOn) effectiveECarbsInt() else 0
        if (fastCarbs == 0 && eCarbs == 0) {
            Toast.makeText(this, R.string.aimi_meal_nothing_to_record, Toast.LENGTH_SHORT).show()
            return
        }
        val delayMin = if (eCarbs > 0) effectiveDelayMinutes() else 0
        val durationMin = if (eCarbs > 0) effectiveDurationMinutes() else 0
        val estimate = currentEstimate.value
        val isErrorFallback = estimate?.recommendedCarbsReason == "Error recovery"
        val desc = if (isErrorFallback) {
            description.value.trim()
        } else {
            estimate?.description?.trim().takeUnless { it.isNullOrEmpty() } ?: description.value.trim()
        }

        val id = ++calculationId
        lifecycleScope.launch {
            val dose = if (fastCarbs > 0) validatedDose(fastCarbs.toDouble()) else null
            if (id != calculationId ||
                submitting ||
                currentFastCarbsInt() != fastCarbs ||
                effectiveECarbsInt() != eCarbs
            ) return@launch

            pending.value = Confirmation(
                fastCarbs = fastCarbs,
                fat = fat,
                protein = protein,
                eCarbs = eCarbs,
                delayMin = delayMin,
                durationMin = durationMin,
                eCarbsEnabled = eCarbsOn,
                description = desc,
                dose = dose
            )

            val modeLabel = getString(
                if (eCarbsOn && eCarbs > 0) R.string.aimi_meal_mode_ecarbs_on
                else R.string.aimi_meal_mode_ecarbs_off
            )
            val body = getString(
                R.string.aimi_meal_confirm_record_body,
                fastCarbs,
                fat,
                protein,
                eCarbs,
                delayMin,
                durationMin,
                modeLabel
            )
            val bgSuffix = if (dose != null) {
                val mmol = profileFunction.getUnits() == GlucoseUnit.MMOL
                val bgStr = if (mmol) String.format(Locale.US, "%.1f mmol/L", dose.bg / 18.0182)
                else String.format(Locale.US, "%.0f mg/dL", dose.bg)
                "\nBG: $bgStr • IOB: %.2f U • COB: %.1f g".format(Locale.US, dose.totalIob, dose.currentCob)
            } else {
                ""
            }
            confirmDialogMessage.value = body + bgSuffix
            showConfirmDialog.value = true
        }
    }

    private fun formatMealNote(desc: String): String =
        desc.trim().takeIf { it.isNotEmpty() }?.let { "AIMI Meal: $it" } ?: "AIMI Meal"

    private fun openInBolusWizard() {
        val confirmation = pending.value ?: return
        if (submitting) return
        pending.value = null
        showConfirmDialog.value = false

        val note = formatMealNote(confirmation.description)
        val intent = Intent().apply {
            setClassName(this@MealAdvisorActivity, "app.aaps.ComposeMainActivity")
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("aimi_open_wizard_carbs", confirmation.fastCarbs)
            putExtra("aimi_open_wizard_notes", note)
            putExtra("aimi_open_wizard_fat", confirmation.fat)
            putExtra("aimi_open_wizard_protein", confirmation.protein)
            putExtra("aimi_open_wizard_ecarbs_on", confirmation.eCarbsEnabled && confirmation.eCarbs > 0)
            if (manualECarbsOverride && confirmation.eCarbsEnabled && confirmation.eCarbs > 0) {
                putExtra("aimi_open_wizard_ecarbs_grams", confirmation.eCarbs)
            }
            putExtra("aimi_open_wizard_ecarbs_delay", confirmation.delayMin)
            putExtra("aimi_open_wizard_ecarbs_duration", confirmation.durationMin)
        }
        startActivity(intent)
        finish()
    }

    private fun submit(isAimiPropose: Boolean) {
        val confirmation = pending.value ?: return
        if (submitting) return
        pending.value = null
        showConfirmDialog.value = false

        // Re-validate bound state against current UI inputs to avoid stale submissions
        if (currentFastCarbsInt() != confirmation.fastCarbs ||
            effectiveECarbsInt() != confirmation.eCarbs ||
            (confirmation.fastCarbs == 0 && confirmation.eCarbs == 0)
        ) {
            Toast.makeText(this, R.string.aimi_review_again, Toast.LENGTH_LONG).show()
            recalculateProposal()
            return
        }

        if (listOf(confirmation.fastCarbs, confirmation.eCarbs).any {
                it > 0 && constraints.applyCarbsConstraints(ConstraintObject(it, aapsLogger)).value() != it
            }
        ) {
            Toast.makeText(this, R.string.aimi_meal_carbs_limit, Toast.LENGTH_LONG).show()
            return
        }

        submitting = true
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val now = dateUtil.now()
                    val rows = mutableListOf<CA>()
                    val baseNote = formatMealNote(confirmation.description)

                    // 1. Insert fast carbs ONLY when > 0 (never create an empty 0 g row).
                    if (confirmation.fastCarbs > 0) {
                        val fastNote = if (!confirmation.eCarbsEnabled && (confirmation.fat > 0.0 || confirmation.protein > 0.0)) {
                            WarsawFpuCalculator.formatFatProteinMetadata(
                                fatGrams = confirmation.fat,
                                proteinGrams = confirmation.protein,
                                extra = baseNote
                            )
                        } else {
                            baseNote
                        }
                        val fastCa = CA(
                            timestamp = now,
                            isValid = true,
                            duration = 0,
                            amount = confirmation.fastCarbs.toDouble(),
                            notes = fastNote,
                            ids = IDs()
                        )
                        rows += fastCa
                    }

                    // 2. Insert delayed eCarbs ONLY when eCarbs toggle is ON and amount > 0.
                    if (confirmation.eCarbsEnabled && confirmation.eCarbs > 0) {
                        val eCarbsNote = WarsawFpuCalculator.formatECarbsNote(
                            fatGrams = confirmation.fat,
                            proteinGrams = confirmation.protein,
                            extra = baseNote
                        )
                        val eCarbsCa = CA(
                            timestamp = now + confirmation.delayMin * 60_000L,
                            isValid = true,
                            duration = confirmation.durationMin * 60_000L,
                            amount = confirmation.eCarbs.toDouble(),
                            notes = eCarbsNote,
                            ids = IDs()
                        )
                        rows += eCarbsCa
                    }

                    persistenceLayer.insertMealCarbs(rows, Action.TREATMENT, Sources.CarbDialog)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                aapsLogger.error(LTag.APS, "MealAdvisor save failed", e)
                submitting = false
                Toast.makeText(this@MealAdvisorActivity, R.string.aimi_meal_check, Toast.LENGTH_LONG).show()
                return@launch
            }

            // The meal is committed. A loop failure must never re-enable submission.
            val message = if (isAimiPropose) {
                try {
                    withContext(Dispatchers.IO) { loop.invoke("MealAdvisor_AIMI", true) }
                    R.string.aimi_meal_transferred_aimi
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    aapsLogger.error(LTag.APS, "Meal saved but loop invocation failed", e)
                    R.string.aimi_meal_loop_failed
                }
            } else R.string.aimi_meal_recorded_summary
            Toast.makeText(
                this@MealAdvisorActivity,
                getString(message, confirmation.fastCarbs, confirmation.eCarbs),
                Toast.LENGTH_LONG
            ).show()
            finish()
        }
    }
}
