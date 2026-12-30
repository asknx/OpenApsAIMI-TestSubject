package app.aaps.plugins.aps.openAPSAIMI.context.ui

import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.StringKey
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.MetroAppCompatActivity
import app.aaps.plugins.aps.R
import app.aaps.plugins.aps.openAPSAIMI.context.ContextInfluenceEngine
import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent
import app.aaps.plugins.aps.openAPSAIMI.context.ContextManager
import app.aaps.plugins.aps.openAPSAIMI.context.ContextMode
import app.aaps.plugins.aps.openAPSAIMI.context.ContextPreset
import app.aaps.plugins.aps.openAPSAIMI.context.PresetType
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.minutes

class ContextActivity : MetroAppCompatActivity() {

    @Inject lateinit var contextManager: ContextManager
    @Inject lateinit var contextInfluenceEngine: ContextInfluenceEngine
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var aapsLogger: AAPSLogger

    private val isContextEnabled = mutableStateOf(false)
    private val isLLMEnabled = mutableStateOf(false)
    private val inputText = mutableStateOf("")
    private val isParsing = mutableStateOf(false)
    private val activeIntents = mutableStateOf<List<Pair<String, ContextIntent>>>(emptyList())
    private val impactSummary = mutableStateOf<ContextImpactSummary?>(null)

    private val showExtendDialog = mutableStateOf(false)
    private val extendingIntentId = mutableStateOf<String?>(null)
    private val showClearAllDialog = mutableStateOf(false)
    private val parseFailureMessage = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        refreshState()

        setContent {
            AapsTheme {
                ContextScreen(
                    isContextEnabled = isContextEnabled.value,
                    onContextEnabledChange = { enabled ->
                        isContextEnabled.value = enabled
                        contextManager.lastImpact = null
                        preferences.put(BooleanKey.OApsAIMIContextEnabled, enabled)
                        refreshState()
                    },
                    isLLMEnabled = isLLMEnabled.value,
                    onLLMEnabledChange = { enabled ->
                        isLLMEnabled.value = enabled
                        preferences.put(BooleanKey.OApsAIMIContextLLMEnabled, enabled)
                    },
                    inputText = inputText.value,
                    onInputTextChange = { inputText.value = it },
                    isParsing = isParsing.value,
                    onSendClick = { sendContextChat() },
                    onClearInputClick = { inputText.value = "" },
                    presets = ContextPreset.ALL_PRESETS,
                    formatPresetName = { getPresetLabel(it) },
                    onPresetClick = { addPreset(it) },
                    activeIntents = activeIntents.value,
                    impactSummary = impactSummary.value,
                    onRemoveIntent = { id ->
                        contextManager.removeIntent(id)
                        refreshState()
                    },
                    onExtendIntent = { id ->
                        extendingIntentId.value = id
                        showExtendDialog.value = true
                    },
                    onClearAllClick = { showClearAllDialog.value = true },
                    onBackClick = { finish() },
                    formatTimeRemaining = { getTimeRemaining(it) },
                    formatDisplayString = { getDisplayString(it) },
                    showExtendDialog = showExtendDialog.value,
                    onSelectExtendMinutes = { mins ->
                        extendingIntentId.value?.let { id ->
                            contextManager.extendDuration(id, mins.minutes)
                            refreshState()
                        }
                        showExtendDialog.value = false
                        extendingIntentId.value = null
                    },
                    onDismissExtendDialog = {
                        showExtendDialog.value = false
                        extendingIntentId.value = null
                    },
                    showClearAllDialog = showClearAllDialog.value,
                    onConfirmClearAll = {
                        contextManager.clearAll()
                        showClearAllDialog.value = false
                        refreshState()
                    },
                    onDismissClearAllDialog = { showClearAllDialog.value = false },
                    parseFailureMessage = parseFailureMessage.value,
                    onDismissParseFailureDialog = { parseFailureMessage.value = null }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshJob = lifecycleScope.launch {
            while (true) {
                refreshState()
                clock.value = System.currentTimeMillis()
                kotlinx.coroutines.delay(15_000L)
            }
        }
    }

    private val clock = mutableStateOf(System.currentTimeMillis())
    private var refreshJob: kotlinx.coroutines.Job? = null

    override fun onPause() {
        refreshJob?.cancel()
        super.onPause()
    }

    private fun refreshState() {
        val now = System.currentTimeMillis()
        val snapshot = contextManager.getSnapshot(now)
        activeIntents.value = contextManager.getAllIntents().toList()
        isContextEnabled.value = preferences.get(BooleanKey.OApsAIMIContextEnabled)
        isLLMEnabled.value = preferences.get(BooleanKey.OApsAIMIContextLLMEnabled)
        val impact = contextManager.lastImpact?.takeIf {
            isContextEnabled.value && snapshot.intentCount > 0 &&
                it.snapshot.activeIntents.toSet() == snapshot.activeIntents.toSet()
        }
        val onlyInfo = snapshot.activeIntents.all {
            it is ContextIntent.Travel || it is ContextIntent.MenstrualCycle || it is ContextIntent.Custom
        }
        impactSummary.value = when {
            !isContextEnabled.value || snapshot.intentCount == 0 -> null
            onlyInfo -> ContextImpactSummary(true, 0, 0, false, null, "")
            impact == null -> null
            else -> ContextImpactSummary(
                informationalOnly = false,
                smbDeltaPercent = if (impact.smbPaused) -100 else impact.influence.smbDeltaPercent,
                extraIntervalMin = impact.intervalAdded,
                preferBasal = impact.smbPaused,
                targetOverrideMgDl = impact.influence.targetOverrideMgDl,
                modeName = android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(impact.snapshot.timestampMs))
            )
        }
    }

    private fun sendContextChat() {
        val text = inputText.value.trim()
        if (text.isBlank()) return

        lifecycleScope.launch {
            isParsing.value = true
            try {
                val ids = contextManager.addIntent(text)
                if (ids.isNotEmpty()) {
                    inputText.value = ""
                    Toast.makeText(
                        this@ContextActivity,
                        getString(R.string.aimi_ctx_added_count, ids.size),
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    val isLLM = preferences.get(BooleanKey.OApsAIMIContextLLMEnabled)
                    val provider = (preferences.getIfExists(StringKey.AimiAdvisorProvider) ?: "GEMINI")
                    val llmErr = contextManager.getLastLLMError()

                    parseFailureMessage.value = if (isLLM) {
                        if (!llmErr.isNullOrBlank()) {
                            getString(R.string.aimi_ctx_error_llm, provider, llmErr)
                        } else {
                            getString(R.string.aimi_ctx_error_llm_empty, provider)
                        }
                    } else {
                        getString(R.string.aimi_ctx_error_offline)
                    }
                }
                refreshState()
            } catch (e: Exception) {
                Toast.makeText(this@ContextActivity, e.message ?: getString(R.string.aimi_invalid_fields), Toast.LENGTH_LONG).show()
            } finally {
                isParsing.value = false
            }
        }
    }

    private fun addPreset(preset: ContextPreset) {
        lifecycleScope.launch {
            try {
                contextManager.addPreset(preset)
                Toast.makeText(
                    this@ContextActivity,
                    getString(R.string.aimi_ctx_added_preset, getPresetLabel(preset)),
                    Toast.LENGTH_SHORT
                ).show()
                refreshState()
            } catch (e: Exception) {
                Toast.makeText(this@ContextActivity, e.message ?: getString(R.string.aimi_invalid_fields), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun getPresetLabel(preset: ContextPreset): String = when (preset.type) {
        PresetType.CARDIO -> getString(R.string.aimi_ctx_preset_cardio)
        PresetType.STRENGTH -> getString(R.string.aimi_ctx_preset_strength)
        PresetType.YOGA -> getString(R.string.aimi_ctx_preset_yoga)
        PresetType.SPORT -> getString(R.string.aimi_ctx_preset_sport)
        PresetType.WALKING -> getString(R.string.aimi_ctx_preset_walking)
        PresetType.SICK -> getString(R.string.aimi_ctx_preset_sick)
        PresetType.STRESS -> getString(R.string.aimi_ctx_preset_stress)
        PresetType.MEAL_RISK -> getString(R.string.aimi_ctx_preset_meal_risk)
        PresetType.ALCOHOL -> getString(R.string.aimi_ctx_preset_alcohol)
        PresetType.TRAVEL -> getString(R.string.aimi_ctx_preset_travel)
    }

    private fun getTimeRemaining(intent: ContextIntent): String {
        val remaining = (intent.endTimeMs - clock.value + 59_999L) / 60_000L
        return when {
            remaining <= 0 -> getString(R.string.aimi_ctx_expired)
            remaining < 60 -> getString(R.string.aimi_ctx_min_left, remaining.toInt())
            else -> getString(R.string.aimi_ctx_h_min_left, (remaining / 60).toInt(), (remaining % 60).toInt())
        }
    }

    private fun label(name: String): String = when (name) {
        "LOW" -> getString(R.string.aimi_enum_low)
        "MEDIUM" -> getString(R.string.aimi_enum_medium)
        "HIGH" -> getString(R.string.aimi_enum_high)
        "EXTREME" -> getString(R.string.aimi_enum_extreme)
        "CARDIO" -> getString(R.string.aimi_enum_cardio)
        "STRENGTH" -> getString(R.string.aimi_enum_strength)
        "YOGA" -> getString(R.string.aimi_enum_yoga)
        "SPORT_INTENSE" -> getString(R.string.aimi_enum_sport_intense)
        "WALKING" -> getString(R.string.aimi_enum_walking)
        "GENERAL" -> getString(R.string.aimi_enum_general)
        "GASTRO" -> getString(R.string.aimi_enum_gastro)
        "INFECTION" -> getString(R.string.aimi_enum_infection)
        "STRESS_CHRONIC" -> getString(R.string.aimi_enum_stress_chronic)
        "EMOTIONAL" -> getString(R.string.aimi_enum_emotional)
        "WORK" -> getString(R.string.aimi_enum_work)
        "EXAM" -> getString(R.string.aimi_enum_exam)
        "FOLLICULAR" -> getString(R.string.aimi_enum_follicular)
        "OVULATION" -> getString(R.string.aimi_enum_ovulation)
        "LUTEAL" -> getString(R.string.aimi_enum_luteal)
        "MENSTRUATION" -> getString(R.string.aimi_enum_menstruation)
        else -> name
    }

    private fun getDisplayString(intent: ContextIntent): String = when (intent) {
        is ContextIntent.Activity ->
            "🏃 " + getString(R.string.aimi_ctx_label_activity, label(intent.activityType.name), label(intent.intensity.name))
        is ContextIntent.Illness ->
            "🤒 " + getString(R.string.aimi_ctx_label_illness, label(intent.symptomType.name), label(intent.intensity.name))
        is ContextIntent.Stress ->
            "😰 " + getString(R.string.aimi_ctx_label_stress, label(intent.stressType.name), label(intent.intensity.name))
        is ContextIntent.UnannouncedMealRisk ->
            "🍕 " + getString(R.string.aimi_ctx_label_meal_risk, label(intent.intensity.name))
        is ContextIntent.Alcohol ->
            "🍷 " + getString(R.string.aimi_ctx_label_alcohol, intent.units, label(intent.intensity.name))
        is ContextIntent.Travel ->
            "✈️ " + getString(R.string.aimi_ctx_label_travel, label(intent.intensity.name))
        is ContextIntent.MenstrualCycle ->
            "🔄 " + getString(R.string.aimi_ctx_label_cycle, label(intent.phase.name))
        is ContextIntent.Custom ->
            "📝 " + getString(R.string.aimi_ctx_label_custom, intent.description)
    }
}
