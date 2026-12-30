package app.aaps.plugins.aps.openAPSAIMI.advisor

import app.aaps.core.keys.IntNonKey
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.automation.Automation
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.MetroAppCompatActivity
import app.aaps.plugins.aps.R
import app.aaps.plugins.aps.openAPSAIMI.advisor.AimiModeHistoryAnalyzer.AnalysisResult
import app.aaps.plugins.aps.openAPSAIMI.advisor.AimiModeHistoryAnalyzer.ModeCategory
import app.aaps.plugins.aps.openAPSAIMI.advisor.ui.AimiModeSettingsScreen
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.TimeUnit

class AimiModeSettingsActivity : MetroAppCompatActivity() {

    @Inject lateinit var automation: Automation
    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var persistenceLayer: PersistenceLayer
    @Inject lateinit var profileFunction: ProfileFunction
    @Inject lateinit var constraintsChecker: ConstraintsChecker

    enum class ModeType { LUNCH, DINNER, BFAST, HIGHCARB }

    private val selectedMode = mutableStateOf(ModeType.BFAST)
    private val prebolus1Text = mutableStateOf("")
    private val prebolus2Text = mutableStateOf("")
    private val reactivityText = mutableStateOf("")
    private val durationText = mutableStateOf("")
    private val intervalText = mutableStateOf("")

    private val selectedWindowDays = mutableStateOf(AimiModeHistoryAnalyzer.DEFAULT_LOOKBACK_DAYS)
    private val isAnalyzing = mutableStateOf(false)
    private val analysisResult = mutableStateOf<AnalysisResult?>(null)

    private val showActivateDialog = mutableStateOf(false)
    private val activateDialogTitle = mutableStateOf("")
    private val activateDialogMessage = mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        loadValues(selectedMode.value)

        setContent {
            AapsTheme {
                AimiModeSettingsScreen(
                    selectedMode = selectedMode.value,
                    onSelectMode = { switchMode(it) },
                    prebolus1Text = prebolus1Text.value,
                    onPrebolus1Change = { accepted.remove(selectedMode.value); prebolus1Text.value = it },
                    prebolus2Text = prebolus2Text.value,
                    onPrebolus2Change = { accepted.remove(selectedMode.value); prebolus2Text.value = it },
                    reactivityText = reactivityText.value,
                    onReactivityChange = { reactivityText.value = it },
                    durationText = durationText.value,
                    onDurationChange = { durationText.value = it },
                    intervalText = intervalText.value,
                    onIntervalChange = { intervalText.value = it },
                    selectedWindowDays = selectedWindowDays.value,
                    onSelectWindowDays = { days ->
                        selectedWindowDays.value = days
                        invalidateAnalysis()
                    },
                    isAnalyzing = isAnalyzing.value,
                    analysisResult = analysisResult.value,
                    onAnalyzeClick = { runHistoryAnalysis() },
                    onApplySuggestion = { suggestion -> validateDraft(suggestion) { applySuggestionToFields(suggestion) } },
                    onCancelSuggestion = { analysisResult.value = null },
                    onSaveClick = { validateDraft { saveValues(finishAfterSave = true) } },
                    onActivateClick = { promptActivateMode() },
                    onBackClick = { finish() },
                    showActivateDialog = showActivateDialog.value,
                    activateDialogTitle = activateDialogTitle.value,
                    activateDialogMessage = activateDialogMessage.value,
                    onConfirmActivate = { validateDraft { if (showActivateDialog.value) confirmActivateMode() } },
                    onDismissActivateDialog = { showActivateDialog.value = false }
                )
            }
        }
    }

    private val drafts = mutableMapOf<ModeType, List<String>>()
    private var requestId = 0L
    private var analysisJob: kotlinx.coroutines.Job? = null

    private fun invalidateAnalysis() {
        requestId++
        analysisJob?.cancel()
        isAnalyzing.value = false
        analysisResult.value = null
    }

    private fun switchMode(mode: ModeType) {
        if (selectedMode.value == mode) return
        val fields = listOf(prebolus1Text, prebolus2Text, reactivityText, durationText, intervalText)
        validationJob?.cancel()
        drafts[selectedMode.value] = fields.map { it.value }
        invalidateAnalysis()
        selectedMode.value = mode
        drafts[mode]?.let { values -> fields.zip(values).forEach { (field, text) -> field.value = text } }
            ?: loadValues(mode)
    }

    private fun loadValues(mode: ModeType) {
        when (mode) {
            ModeType.LUNCH -> {
                prebolus1Text.value = getStringPref(DoubleKey.OApsAIMILunchPrebolus)
                prebolus2Text.value = getStringPref(DoubleKey.OApsAIMILunchPrebolus2)
                reactivityText.value = getStringPref(DoubleKey.OApsAIMILunchFactor)
                durationText.value = preferences.get(IntNonKey.AimiLunchMinutes).toString()
                intervalText.value = getStringPref(IntKey.OApsAIMILunchinterval)
            }
            ModeType.DINNER -> {
                prebolus1Text.value = getStringPref(DoubleKey.OApsAIMIDinnerPrebolus)
                prebolus2Text.value = getStringPref(DoubleKey.OApsAIMIDinnerPrebolus2)
                reactivityText.value = getStringPref(DoubleKey.OApsAIMIDinnerFactor)
                durationText.value = preferences.get(IntNonKey.AimiDinnerMinutes).toString()
                intervalText.value = getStringPref(IntKey.OApsAIMIDinnerinterval)
            }
            ModeType.BFAST -> {
                prebolus1Text.value = getStringPref(DoubleKey.OApsAIMIBFPrebolus)
                prebolus2Text.value = getStringPref(DoubleKey.OApsAIMIBFPrebolus2)
                reactivityText.value = getStringPref(DoubleKey.OApsAIMIBFFactor)
                durationText.value = preferences.get(IntNonKey.AimiBreakfastMinutes).toString()
                intervalText.value = getStringPref(IntKey.OApsAIMIBFinterval)
            }
            ModeType.HIGHCARB -> {
                prebolus1Text.value = getStringPref(DoubleKey.OApsAIMIHighCarbPrebolus)
                prebolus2Text.value = getStringPref(DoubleKey.OApsAIMIHighCarbPrebolus2)
                reactivityText.value = getStringPref(DoubleKey.OApsAIMIHCFactor)
                durationText.value = preferences.get(IntNonKey.AimiHighCarbMinutes).toString()
                intervalText.value = getStringPref(IntKey.OApsAIMIHCinterval)
            }
        }
    }

    private val accepted = mutableMapOf<ModeType, AnalysisResult.Suggestion>()
    private var validationJob: kotlinx.coroutines.Job? = null

    private fun validateDraft(applying: AnalysisResult.Suggestion? = null, action: () -> Unit) {
        if (validationJob?.isActive == true) return
        val mode = selectedMode.value
        val proposal = applying ?: accepted[mode]
        val (first, second) = when (mode) {
            ModeType.BFAST -> DoubleKey.OApsAIMIBFPrebolus to DoubleKey.OApsAIMIBFPrebolus2
            ModeType.LUNCH -> DoubleKey.OApsAIMILunchPrebolus to DoubleKey.OApsAIMILunchPrebolus2
            ModeType.DINNER -> DoubleKey.OApsAIMIDinnerPrebolus to DoubleKey.OApsAIMIDinnerPrebolus2
            ModeType.HIGHCARB -> DoubleKey.OApsAIMIHighCarbPrebolus to DoubleKey.OApsAIMIHighCarbPrebolus2
        }
        fun fields() = listOf(prebolus1Text.value, prebolus2Text.value, durationText.value, reactivityText.value, intervalText.value)
        val snapshot = fields()
        val p1 = applying?.suggestedPrebolus1Units ?: snapshot[0].replace(',', '.').toDoubleOrNull()
        val p2 = applying?.suggestedPrebolus2Units ?: snapshot[1].replace(',', '.').toDoubleOrNull()
        if (p1 == null || p2 == null || p1 !in first.min..first.max || p2 !in second.min..second.max) {
            showActivateDialog.value = false
            Toast.makeText(this, R.string.aimi_invalid_fields, Toast.LENGTH_LONG).show()
            return
        }
        if (proposal == null) return action()
        validationJob = lifecycleScope.launch {
            val valid = withContext(Dispatchers.IO) {
                try {
                    val profile = profileFunction.getProfile() ?: return@withContext false
                    AimiModeHistoryAnalyzer.canApply(proposal, profile.getIc(),
                        profile.getIsfMgdl("AimiModeHistoryAnalyzer"), constraintsChecker.getMaxBolusAllowed().value())
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
            }
            if (selectedMode.value != mode || fields() != snapshot || isFinishing) return@launch
            if (valid) action() else {
                showActivateDialog.value = false
                Toast.makeText(this@AimiModeSettingsActivity, R.string.aimi_invalid_profile, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun saveValues(finishAfterSave: Boolean): Boolean {
        val rawP1 = prebolus1Text.value.replace(',', '.').toDoubleOrNull()
        val rawP2 = prebolus2Text.value.replace(',', '.').toDoubleOrNull()
        val rawReact = reactivityText.value.replace(',', '.').toDoubleOrNull()
        val dur = (durationText.value.toIntOrNull() ?: 60).coerceIn(15, 360)
        val rawInterv = intervalText.value.toIntOrNull()
        if (listOf(rawP1, rawP2, rawReact).any { it == null || !it.isFinite() } ||
            rawInterv == null || durationText.value.toIntOrNull() == null) {
            Toast.makeText(this, R.string.aimi_invalid_fields, Toast.LENGTH_LONG).show()
            return false
        }

        when (selectedMode.value) {
            ModeType.LUNCH -> {
                saveClampedDouble(DoubleKey.OApsAIMILunchPrebolus, rawP1)
                saveClampedDouble(DoubleKey.OApsAIMILunchPrebolus2, rawP2)
                saveClampedDouble(DoubleKey.OApsAIMILunchFactor, rawReact)
                preferences.put(IntNonKey.AimiLunchMinutes, dur)
                saveClampedInt(IntKey.OApsAIMILunchinterval, rawInterv)
            }
            ModeType.DINNER -> {
                saveClampedDouble(DoubleKey.OApsAIMIDinnerPrebolus, rawP1)
                saveClampedDouble(DoubleKey.OApsAIMIDinnerPrebolus2, rawP2)
                saveClampedDouble(DoubleKey.OApsAIMIDinnerFactor, rawReact)
                preferences.put(IntNonKey.AimiDinnerMinutes, dur)
                saveClampedInt(IntKey.OApsAIMIDinnerinterval, rawInterv)
            }
            ModeType.BFAST -> {
                saveClampedDouble(DoubleKey.OApsAIMIBFPrebolus, rawP1)
                saveClampedDouble(DoubleKey.OApsAIMIBFPrebolus2, rawP2)
                saveClampedDouble(DoubleKey.OApsAIMIBFFactor, rawReact)
                preferences.put(IntNonKey.AimiBreakfastMinutes, dur)
                saveClampedInt(IntKey.OApsAIMIBFinterval, rawInterv)
            }
            ModeType.HIGHCARB -> {
                saveClampedDouble(DoubleKey.OApsAIMIHighCarbPrebolus, rawP1)
                saveClampedDouble(DoubleKey.OApsAIMIHighCarbPrebolus2, rawP2)
                saveClampedDouble(DoubleKey.OApsAIMIHCFactor, rawReact)
                preferences.put(IntNonKey.AimiHighCarbMinutes, dur)
                saveClampedInt(IntKey.OApsAIMIHCinterval, rawInterv)
            }
        }

        if (finishAfterSave) {
            Toast.makeText(this, getString(R.string.aimi_modes_saved), Toast.LENGTH_SHORT).show()
            finish()
        }
        return true
    }

    private fun saveClampedDouble(key: DoubleKey, parsed: Double?) {
        val value = (parsed ?: key.defaultValue).coerceIn(key.min, key.max)
        preferences.put(key, value)
    }

    private fun saveClampedInt(key: IntKey, parsed: Int?) {
        val value = (parsed ?: key.defaultValue).coerceIn(key.min, key.max)
        preferences.put(key, value)
    }

    private fun runHistoryAnalysis() {
        val mode = selectedMode.value
        val days = selectedWindowDays.value
        val category = when (mode) {
            ModeType.BFAST -> ModeCategory.BFAST
            ModeType.LUNCH -> ModeCategory.LUNCH
            ModeType.DINNER -> ModeCategory.DINNER
            ModeType.HIGHCARB -> ModeCategory.HIGHCARB
        }

        invalidateAnalysis()
        val id = requestId
        analysisJob = lifecycleScope.launch {
            isAnalyzing.value = true
            try {
                val result = withContext(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    val fromTime = now - TimeUnit.DAYS.toMillis(days.toLong())
                    val carbs = persistenceLayer.getCarbsFromTime(fromTime, true)
                    val boluses = persistenceLayer.getBolusesFromTimeToTime(fromTime - 30 * 60_000L, now + 45 * 60_000L, true)
                    val bgReadings = persistenceLayer.getBgReadingsDataFromTimeToTime(fromTime - 30 * 60_000L, now, true)
                    val profile = checkNotNull(profileFunction.getProfile()) { getString(R.string.aimi_invalid_profile) }
                    val ic = profile.getIc()
                    val isf = profile.getIsfMgdl("AimiModeHistoryAnalyzer")
                    val maxBolus = constraintsChecker.getMaxBolusAllowed().value()
                    check(AimiModeHistoryAnalyzer.validProfile(ic, isf, maxBolus)) { getString(R.string.aimi_invalid_profile) }

                    AimiModeHistoryAnalyzer.analyze(
                        mode = category,
                        carbs = carbs,
                        boluses = boluses,
                        bgReadings = bgReadings,
                        profileIc = ic,
                        profileIsfMgDl = isf,
                        maxBolus = maxBolus,
                        lookbackDays = days,
                        nowMs = now
                    )
                }
                if (id == requestId && mode == selectedMode.value && days == selectedWindowDays.value)
                    analysisResult.value = result
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Toast.makeText(this@AimiModeSettingsActivity, e.message ?: getString(R.string.aimi_invalid_fields), Toast.LENGTH_LONG).show()
            } finally {
                if (id == requestId) isAnalyzing.value = false
            }
        }
    }

    private fun applySuggestionToFields(suggestion: AnalysisResult.Suggestion) {
        if (analysisResult.value !== suggestion || suggestion.mode.name != selectedMode.value.name ||
            suggestion.lookbackDays != selectedWindowDays.value) return
        accepted[selectedMode.value] = suggestion
        prebolus1Text.value = String.format(Locale.US, "%.2f", suggestion.suggestedPrebolus1Units)
        prebolus2Text.value = String.format(Locale.US, "%.2f", suggestion.suggestedPrebolus2Units)
        durationText.value = suggestion.suggestedDurationMin.toString()
        analysisResult.value = null
        Toast.makeText(this, getString(R.string.aimi_modes_analyzer_applied), Toast.LENGTH_LONG).show()
    }

    private fun promptActivateMode() {
        val modeNote = getModeNoteName(selectedMode.value)
        val durationMin = (durationText.value.toIntOrNull() ?: 60).coerceIn(15, 360)
        activateDialogTitle.value = getString(R.string.aimi_modes_activate_title, modeNote)
        activateDialogMessage.value = getString(R.string.aimi_modes_activate_msg, modeNote, durationMin)
        showActivateDialog.value = true
    }

    private fun confirmActivateMode() {
        showActivateDialog.value = false
        if (!saveValues(finishAfterSave = false)) return
        val modeNote = getModeNoteName(selectedMode.value)
        val durationMin = (durationText.value.toIntOrNull() ?: 60).coerceIn(15, 360)
        val durationMs = durationMin * 60 * 1000L

        val te = TE(
            timestamp = System.currentTimeMillis(),
            type = TE.Type.NOTE,
            note = modeNote,
            duration = durationMs,
            enteredBy = "AIMI Advisor",
            glucoseUnit = GlucoseUnit.MGDL
        )

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                persistenceLayer.insertOrUpdateTherapyEvent(te)
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@AimiModeSettingsActivity,
                        getString(R.string.aimi_modes_activated, modeNote, durationMin),
                        Toast.LENGTH_SHORT
                    ).show()
                    finish()
                }
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@AimiModeSettingsActivity, error.message ?: getString(R.string.aimi_invalid_fields), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun getModeNoteName(mode: ModeType): String = when (mode) {
        ModeType.LUNCH -> "Lunch"
        ModeType.DINNER -> "Dinner"
        ModeType.BFAST -> "Breakfast"
        ModeType.HIGHCARB -> "High Carb"
    }

    private fun getStringPref(key: DoubleKey): String = try {
        preferences.get(key).toString()
    } catch (_: Exception) {
        key.defaultValue.toString()
    }

    private fun getStringPref(key: IntKey): String = try {
        preferences.get(key).toString()
    } catch (_: Exception) {
        key.defaultValue.toString()
    }
}
