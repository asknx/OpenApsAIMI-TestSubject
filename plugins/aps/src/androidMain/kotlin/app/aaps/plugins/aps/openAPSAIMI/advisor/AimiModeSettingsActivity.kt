package app.aaps.plugins.aps.openAPSAIMI.advisor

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
    private val sp by lazy { androidx.preference.PreferenceManager.getDefaultSharedPreferences(this) }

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
                    onPrebolus1Change = { prebolus1Text.value = it },
                    prebolus2Text = prebolus2Text.value,
                    onPrebolus2Change = { prebolus2Text.value = it },
                    reactivityText = reactivityText.value,
                    onReactivityChange = { reactivityText.value = it },
                    durationText = durationText.value,
                    onDurationChange = { durationText.value = it },
                    intervalText = intervalText.value,
                    onIntervalChange = { intervalText.value = it },
                    selectedWindowDays = selectedWindowDays.value,
                    onSelectWindowDays = { days ->
                        selectedWindowDays.value = days
                        analysisResult.value = null
                    },
                    isAnalyzing = isAnalyzing.value,
                    analysisResult = analysisResult.value,
                    onAnalyzeClick = { runHistoryAnalysis() },
                    onApplySuggestion = { suggestion -> applySuggestionToFields(suggestion) },
                    onCancelSuggestion = { analysisResult.value = null },
                    onSaveClick = { saveValues(finishAfterSave = true) },
                    onActivateClick = { promptActivateMode() },
                    onBackClick = { finish() },
                    showActivateDialog = showActivateDialog.value,
                    activateDialogTitle = activateDialogTitle.value,
                    activateDialogMessage = activateDialogMessage.value,
                    onConfirmActivate = { confirmActivateMode() },
                    onDismissActivateDialog = { showActivateDialog.value = false }
                )
            }
        }
    }

    private fun switchMode(mode: ModeType) {
        if (selectedMode.value == mode) return
        saveValues(finishAfterSave = false)
        selectedMode.value = mode
        analysisResult.value = null
        loadValues(mode)
    }

    private fun loadValues(mode: ModeType) {
        when (mode) {
            ModeType.LUNCH -> {
                prebolus1Text.value = getStringPref(DoubleKey.OApsAIMILunchPrebolus)
                prebolus2Text.value = getStringPref(DoubleKey.OApsAIMILunchPrebolus2)
                reactivityText.value = getStringPref(DoubleKey.OApsAIMILunchFactor)
                durationText.value = sp.getInt("aimi_mode_lunch_duration", 60).toString()
                intervalText.value = getStringPref(IntKey.OApsAIMILunchinterval)
            }
            ModeType.DINNER -> {
                prebolus1Text.value = getStringPref(DoubleKey.OApsAIMIDinnerPrebolus)
                prebolus2Text.value = getStringPref(DoubleKey.OApsAIMIDinnerPrebolus2)
                reactivityText.value = getStringPref(DoubleKey.OApsAIMIDinnerFactor)
                durationText.value = sp.getInt("aimi_mode_dinner_duration", 60).toString()
                intervalText.value = getStringPref(IntKey.OApsAIMIDinnerinterval)
            }
            ModeType.BFAST -> {
                prebolus1Text.value = getStringPref(DoubleKey.OApsAIMIBFPrebolus)
                prebolus2Text.value = getStringPref(DoubleKey.OApsAIMIBFPrebolus2)
                reactivityText.value = getStringPref(DoubleKey.OApsAIMIBFFactor)
                durationText.value = sp.getInt("aimi_mode_bfast_duration", 60).toString()
                intervalText.value = getStringPref(IntKey.OApsAIMIBFinterval)
            }
            ModeType.HIGHCARB -> {
                prebolus1Text.value = getStringPref(DoubleKey.OApsAIMIHighCarbPrebolus)
                prebolus2Text.value = getStringPref(DoubleKey.OApsAIMIHighCarbPrebolus2)
                reactivityText.value = getStringPref(DoubleKey.OApsAIMIHCFactor)
                durationText.value = sp.getInt("aimi_mode_hc_duration", 90).toString()
                intervalText.value = getStringPref(IntKey.OApsAIMIHCinterval)
            }
        }
    }

    private fun saveValues(finishAfterSave: Boolean) {
        val rawP1 = prebolus1Text.value.replace(',', '.').toDoubleOrNull()
        val rawP2 = prebolus2Text.value.replace(',', '.').toDoubleOrNull()
        val rawReact = reactivityText.value.replace(',', '.').toDoubleOrNull()
        val dur = (durationText.value.toIntOrNull() ?: 60).coerceIn(15, 360)
        val rawInterv = intervalText.value.toIntOrNull()

        when (selectedMode.value) {
            ModeType.LUNCH -> {
                saveClampedDouble(DoubleKey.OApsAIMILunchPrebolus, rawP1)
                saveClampedDouble(DoubleKey.OApsAIMILunchPrebolus2, rawP2)
                saveClampedDouble(DoubleKey.OApsAIMILunchFactor, rawReact)
                sp.edit().putInt("aimi_mode_lunch_duration", dur).apply()
                saveClampedInt(IntKey.OApsAIMILunchinterval, rawInterv)
            }
            ModeType.DINNER -> {
                saveClampedDouble(DoubleKey.OApsAIMIDinnerPrebolus, rawP1)
                saveClampedDouble(DoubleKey.OApsAIMIDinnerPrebolus2, rawP2)
                saveClampedDouble(DoubleKey.OApsAIMIDinnerFactor, rawReact)
                sp.edit().putInt("aimi_mode_dinner_duration", dur).apply()
                saveClampedInt(IntKey.OApsAIMIDinnerinterval, rawInterv)
            }
            ModeType.BFAST -> {
                saveClampedDouble(DoubleKey.OApsAIMIBFPrebolus, rawP1)
                saveClampedDouble(DoubleKey.OApsAIMIBFPrebolus2, rawP2)
                saveClampedDouble(DoubleKey.OApsAIMIBFFactor, rawReact)
                sp.edit().putInt("aimi_mode_bfast_duration", dur).apply()
                saveClampedInt(IntKey.OApsAIMIBFinterval, rawInterv)
            }
            ModeType.HIGHCARB -> {
                saveClampedDouble(DoubleKey.OApsAIMIHighCarbPrebolus, rawP1)
                saveClampedDouble(DoubleKey.OApsAIMIHighCarbPrebolus2, rawP2)
                saveClampedDouble(DoubleKey.OApsAIMIHCFactor, rawReact)
                sp.edit().putInt("aimi_mode_hc_duration", dur).apply()
                saveClampedInt(IntKey.OApsAIMIHCinterval, rawInterv)
            }
        }

        if (finishAfterSave) {
            Toast.makeText(this, getString(R.string.aimi_modes_saved), Toast.LENGTH_SHORT).show()
            finish()
        }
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

        lifecycleScope.launch {
            isAnalyzing.value = true
            try {
                val result = withContext(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    val fromTime = now - TimeUnit.DAYS.toMillis(days.toLong())
                    val carbs = persistenceLayer.getCarbsFromTime(fromTime, true)
                    val boluses = persistenceLayer.getBolusesFromTimeToTime(fromTime - 30 * 60_000L, now + 45 * 60_000L, true)
                    val bgReadings = persistenceLayer.getBgReadingsDataFromTimeToTime(fromTime - 30 * 60_000L, now, true)
                    val profile = profileFunction.getProfile()
                    val ic = profile?.getIc() ?: 10.0
                    val isf = profile?.getIsfMgdl("AimiModeHistoryAnalyzer") ?: 50.0
                    val maxBolus = try {
                        constraintsChecker.getMaxBolusAllowed().value()
                    } catch (_: Exception) {
                        preferences.get(DoubleKey.SafetyMaxBolus)
                    }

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
                analysisResult.value = result
            } catch (e: Exception) {
                Toast.makeText(this@AimiModeSettingsActivity, e.message ?: "Error", Toast.LENGTH_LONG).show()
            } finally {
                isAnalyzing.value = false
            }
        }
    }

    private fun applySuggestionToFields(suggestion: AnalysisResult.Suggestion) {
        prebolus1Text.value = String.format(Locale.US, "%.2f", suggestion.suggestedPrebolus1Units)
        prebolus2Text.value = String.format(Locale.US, "%.2f", suggestion.suggestedPrebolus2Units)
        durationText.value = suggestion.suggestedDurationMin.toString()
        analysisResult.value = null
        Toast.makeText(this, getString(R.string.aimi_modes_analyzer_applied), Toast.LENGTH_LONG).show()
    }

    private fun promptActivateMode() {
        saveValues(finishAfterSave = false)

        val modeNote = getModeNoteName(selectedMode.value)
        val durationMin = (durationText.value.toIntOrNull() ?: 60).coerceIn(15, 360)
        activateDialogTitle.value = getString(R.string.aimi_modes_activate_title, modeNote)
        activateDialogMessage.value = getString(R.string.aimi_modes_activate_msg, modeNote, durationMin)
        showActivateDialog.value = true
    }

    private fun confirmActivateMode() {
        showActivateDialog.value = false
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
                    Toast.makeText(this@AimiModeSettingsActivity, error.message ?: "Error", Toast.LENGTH_LONG).show()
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
