package app.aaps.plugins.aps.openAPSAIMI.context

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.advisor.AiCoachingService
import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent.*
import app.aaps.plugins.aps.openAPSAIMI.llm.AimiLlmConfigResolver
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.json.JSONArray
import org.json.JSONObject
import kotlin.time.Duration.Companion.minutes

/**
 * LLM Client for intelligent parsing of user context prompts.
 *
 * - Reuses shared [AimiLlmConfigResolver] (all 9 AIMI 4.0 providers + per-provider models + CustomManual)
 * - Strictly outputs structured [ContextIntent] values (never insulin doses)
 * - Resilient JSON parser: handles markdown fences, `[...]` arrays and single `{...}` objects,
 *   Russian/English/French prompts, missing fields (`opt*`), and clamps duration to 5..1440 min.
 */
@SingleIn(AppScope::class)
class ContextLLMClient @Inject constructor(
    private val aiCoachingService: AiCoachingService,
    private val preferences: Preferences,
    private val aapsLogger: AAPSLogger,
    private val context: android.content.Context,
    private val geminiOAuthManager: app.aaps.plugins.aps.openAPSAIMI.llm.gemini.GeminiOAuthManager
) {
    @Volatile
    var lastError: String? = null

    companion object {
        internal const val MIN_DURATION_MIN = 5
        internal const val MAX_DURATION_MIN = 1440 // 24 hours max safety clamp
        internal const val DEFAULT_DURATION_MIN = 60

        private val SYSTEM_PROMPT = """
You are **Diaby**, AIMI's Context Analyst and Physiological Detective.
Your ONLY job is to extract structured context information regarding specific intents.
Input may be in Russian, English, French, or any other language.

**CRITICAL RULES**:
1. NEVER suggest insulin doses, corrections, or medical advice
2. ONLY extract context intents (activity, illness, meal risk, stress, alcohol, travel, cycle, custom)
3. Output MUST be valid JSON following the exact schema below
4. If uncertain, set confidence < 0.7
5. Duration must be realistic (between 5 and 1440 minutes)
6. Respond ONLY with JSON (array of intents), no markdown explanation

**OUTPUT SCHEMA** (JSON array of intents):
[
  {
    "type": "Activity" | "Illness" | "Stress" | "UnannouncedMealRisk" | "Alcohol" | "Travel" | "MenstrualCycle" | "Custom",
    "intensity": "LOW" | "MEDIUM" | "HIGH" | "EXTREME",
    "durationMinutes": <number 5..1440>,
    "confidence": <0.0-1.0>,
    "metadata": {
      // Activity: "activityType": "CARDIO"|"STRENGTH"|"YOGA"|"SPORT_INTENSE"|"WALKING"
      // Illness: "symptomType": "GENERAL"|"GASTRO"|"INFECTION"|"STRESS_CHRONIC"
      // Stress: "stressType": "EMOTIONAL"|"WORK"|"EXAM"
      // MenstrualCycle: "phase": "FOLLICULAR"|"OVULATION"|"LUTEAL"|"MENSTRUATION"
      // Travel: "timezoneShiftHours": <number>
      // Alcohol: "units": <number>
      // Custom: "description": "<text>", "suggestedStrategy": "<text>"
    }
  }
]

**EXAMPLES**:
User: "heavy cardio session 1 hour"
Output: [{"type":"Activity","intensity":"HIGH","durationMinutes":60,"confidence":0.95,"metadata":{"activityType":"CARDIO"}}]

User: "приболел, температура, плохо снижается сахар"
Output: [{"type":"Illness","intensity":"MEDIUM","durationMinutes":720,"confidence":0.90,"metadata":{"symptomType":"INFECTION"}}]

User: "силовая тренировка 50 минут"
Output: [{"type":"Activity","intensity":"MEDIUM","durationMinutes":50,"confidence":0.92,"metadata":{"activityType":"STRENGTH"}}]

User: "just had 2 beers"
Output: [{"type":"Alcohol","intensity":"MEDIUM","durationMinutes":720,"confidence":0.95,"metadata":{"units":2.0}}]

**NOW PARSE THIS USER MESSAGE** (respond ONLY with JSON array):
        """.trimIndent()

        internal fun toServiceProvider(provider: AimiLlmConfigResolver.Provider): AiCoachingService.Provider =
            when (provider) {
                AimiLlmConfigResolver.Provider.GEMINI -> AiCoachingService.Provider.GEMINI
                AimiLlmConfigResolver.Provider.OPENAI -> AiCoachingService.Provider.OPENAI
                AimiLlmConfigResolver.Provider.DEEPSEEK -> AiCoachingService.Provider.DEEPSEEK
                AimiLlmConfigResolver.Provider.CLAUDE -> AiCoachingService.Provider.CLAUDE
                AimiLlmConfigResolver.Provider.GLM -> AiCoachingService.Provider.GLM
                AimiLlmConfigResolver.Provider.GROK -> AiCoachingService.Provider.GROK
                AimiLlmConfigResolver.Provider.OPENROUTER -> AiCoachingService.Provider.OPENROUTER
                AimiLlmConfigResolver.Provider.GROQ -> AiCoachingService.Provider.GROQ
                AimiLlmConfigResolver.Provider.CUSTOM -> AiCoachingService.Provider.CUSTOM
            }

        /**
         * Pure JSON parser exposed for unit testing.
         * Accepts both `[...]` arrays and single `{...}` objects, with optional markdown fences.
         */
        internal fun parseIntentsFromJson(
            rawResponse: String,
            baseTimeMs: Long = System.currentTimeMillis()
        ): List<ContextIntent> {
            val cleaned = extractJsonPayload(rawResponse) ?: return emptyList()
            val array = try {
                when {
                    cleaned.startsWith("[") -> JSONArray(cleaned)
                    cleaned.startsWith("{") -> JSONArray().put(JSONObject(cleaned))
                    else -> return emptyList()
                }
            } catch (_: Exception) {
                return emptyList()
            }

            val result = mutableListOf<ContextIntent>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                parseSingleIntent(obj, baseTimeMs)?.let { result.add(it) }
            }
            return result
        }

        internal fun extractJsonPayload(rawText: String): String? {
            var clean = rawText.trim()
            if (clean.isEmpty()) return null

            // Strip markdown code fences even if surrounded by prose
            val fenceRegex = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
            val fencedMatch = fenceRegex.find(clean)
            if (fencedMatch != null) {
                clean = fencedMatch.groupValues[1].trim()
            }

            val arrStart = clean.indexOf('[')
            val arrEnd = clean.lastIndexOf(']')
            val objStart = clean.indexOf('{')
            val objEnd = clean.lastIndexOf('}')

            // Pick whichever outer container starts first and has a valid closing brace/bracket
            return when {
                arrStart != -1 && arrEnd > arrStart && (objStart == -1 || arrStart < objStart) ->
                    clean.substring(arrStart, arrEnd + 1)
                objStart != -1 && objEnd > objStart ->
                    clean.substring(objStart, objEnd + 1)
                arrStart != -1 && arrEnd > arrStart ->
                    clean.substring(arrStart, arrEnd + 1)
                else -> null
            }
        }

        private fun parseSingleIntent(json: JSONObject, baseTimeMs: Long): ContextIntent? {
            val type = json.optString("type", "").trim()
            if (type.isEmpty()) return null

            val intensityStr = json.optString("intensity", "MEDIUM").trim().uppercase()
            val rawDuration = json.optDouble("durationMinutes", DEFAULT_DURATION_MIN.toDouble())
            val durationMin = if (rawDuration.isFinite()) {
                rawDuration.toInt().coerceIn(MIN_DURATION_MIN, MAX_DURATION_MIN)
            } else {
                DEFAULT_DURATION_MIN
            }
            val rawConfidence = json.optDouble("confidence", 0.7)
            val confidence = if (rawConfidence.isFinite()) {
                rawConfidence.toFloat().coerceIn(0f, 1f)
            } else {
                0.7f
            }
            val durationMs = durationMin.minutes.inWholeMilliseconds

            val intensity = when (intensityStr) {
                "LOW" -> Intensity.LOW
                "MEDIUM" -> Intensity.MEDIUM
                "HIGH" -> Intensity.HIGH
                "EXTREME" -> Intensity.EXTREME
                else -> Intensity.MEDIUM
            }

            val metadata = json.optJSONObject("metadata") ?: JSONObject()

            return when (type.lowercase()) {
                "activity" -> {
                    val activityType = when (metadata.optString("activityType", "CARDIO").trim().uppercase()) {
                        "CARDIO" -> Activity.ActivityType.CARDIO
                        "STRENGTH" -> Activity.ActivityType.STRENGTH
                        "YOGA" -> Activity.ActivityType.YOGA
                        "SPORT_INTENSE", "SPORT" -> Activity.ActivityType.SPORT_INTENSE
                        "WALKING", "WALK" -> Activity.ActivityType.WALKING
                        else -> Activity.ActivityType.CARDIO
                    }
                    Activity(baseTimeMs, durationMs, intensity, confidence, activityType)
                }

                "illness" -> {
                    val symptomType = when (metadata.optString("symptomType", "GENERAL").trim().uppercase()) {
                        "GENERAL" -> Illness.SymptomType.GENERAL
                        "GASTRO" -> Illness.SymptomType.GASTRO
                        "INFECTION" -> Illness.SymptomType.INFECTION
                        "STRESS_CHRONIC" -> Illness.SymptomType.STRESS_CHRONIC
                        else -> Illness.SymptomType.GENERAL
                    }
                    Illness(baseTimeMs, durationMs, intensity, confidence, symptomType)
                }

                "stress" -> {
                    val stressType = when (metadata.optString("stressType", "EMOTIONAL").trim().uppercase()) {
                        "EMOTIONAL" -> Stress.StressType.EMOTIONAL
                        "WORK" -> Stress.StressType.WORK
                        "EXAM" -> Stress.StressType.EXAM
                        else -> Stress.StressType.EMOTIONAL
                    }
                    Stress(baseTimeMs, durationMs, intensity, confidence, stressType)
                }

                "unannouncedmealrisk", "unannouncedmeal", "mealrisk" -> {
                    UnannouncedMealRisk(baseTimeMs, durationMs, intensity, confidence, durationMin.minutes)
                }

                "alcohol" -> {
                    val rawUnits = metadata.optDouble("units", 0.0)
                    val units = if (rawUnits.isFinite()) rawUnits.toFloat().coerceIn(0f, 30f) else 0f
                    Alcohol(baseTimeMs, durationMs, intensity, confidence, units)
                }

                "travel" -> {
                    val tz = metadata.optInt("timezoneShiftHours", 0).coerceIn(-12, 14)
                    Travel(baseTimeMs, durationMs, intensity, confidence, tz)
                }

                "menstrualcycle", "cycle" -> {
                    val phase = when (metadata.optString("phase", "FOLLICULAR").trim().uppercase()) {
                        "FOLLICULAR" -> MenstrualCycle.CyclePhase.FOLLICULAR
                        "OVULATION" -> MenstrualCycle.CyclePhase.OVULATION
                        "LUTEAL" -> MenstrualCycle.CyclePhase.LUTEAL
                        "MENSTRUATION" -> MenstrualCycle.CyclePhase.MENSTRUATION
                        else -> MenstrualCycle.CyclePhase.FOLLICULAR
                    }
                    MenstrualCycle(baseTimeMs, durationMs, intensity, confidence, phase)
                }

                "custom" -> {
                    val description = metadata.optString("description", "Custom context").trim().ifEmpty { "Custom context" }
                    val suggestedStrategy = metadata.optString("suggestedStrategy", "").trim()
                    Custom(baseTimeMs, durationMs, intensity, confidence, description, suggestedStrategy)
                }

                else -> null
            }
        }
    }

    data class MedicalContext(
        val currentBG: Double,
        val iob: Double,
        val cob: Double,
        val currentTBR: Double? = null,
        val tbrDuration: Int? = null,
        val bgTrend: List<Double> = emptyList(),
        val delta: Double? = null,
        val shortAvgDelta: Double? = null,
        val trajectoryType: String? = null,
        val trajectoryScore: Double? = null,
        val dia: Double? = null,
        val peakTime: Double? = null,
        val wcyclePhase: String? = null,
        val timeOfDay: String? = null
    )

    suspend fun parseWithLLM(userText: String, medicalContext: MedicalContext? = null): List<ContextIntent> {
        if (userText.isBlank()) return emptyList()
        lastError = null

        val config = AimiLlmConfigResolver.resolve(preferences)
        if (!config.hasValidEndpoint()) {
            val err = "Custom Endpoint URL is not configured in AIMI Advisor settings"
            aapsLogger.error(LTag.APS, "[ContextLLM] Request error")
            lastError = err
            return emptyList()
        }
        if (!config.isConfigured()) {
            val err = "API key not configured for ${config.provider.id}"
            aapsLogger.error(LTag.APS, "[ContextLLM] Request error")
            lastError = err
            return emptyList()
        }

        return try {
            val prompt = buildEnrichedPrompt(userText, medicalContext)
            val serviceProvider = toServiceProvider(config.provider)

            val llmResponse = aiCoachingService.fetchText(
                context = context,
                prompt = prompt,
                apiKey = config.apiKey,
                oauthToken = null,
                useOAuth = false,
                provider = serviceProvider,
                customUrl = config.customUrl,
                customModel = config.model
            )

            if (llmResponse.startsWith("Erreur") || llmResponse.startsWith("[Provider:")) {
                aapsLogger.error(LTag.APS, "[ContextLLM] Service error")
                lastError = llmResponse
                return emptyList()
            }

            val parsed = parseIntentsFromJson(llmResponse)
            if (parsed.isEmpty()) {
                lastError = "AI response contained no valid context intents: ${llmResponse.take(150)}"
            } else {
                aapsLogger.info(LTag.APS, "[ContextLLM] Parsed ${parsed.size} intent(s) via ${config.provider.id}/${config.model}")
            }
            parsed
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "[ContextLLM] LLM parsing failed")
            if (lastError == null) {
                lastError = e.message ?: e.toString()
            }
            emptyList()
        }
    }

    private fun buildEnrichedPrompt(userText: String, medicalContext: MedicalContext?): String {
        val contextSection = if (medicalContext != null) {
            buildString {
                appendLine()
                appendLine("CURRENT MEDICAL CONTEXT:")
                appendLine("- BG: ${medicalContext.currentBG.toInt()} mg/dL")
                medicalContext.delta?.let { appendLine("- Delta: ${"%.1f".format(it)} mg/dL/5min") }
                medicalContext.shortAvgDelta?.let { appendLine("- Avg Delta: ${"%.1f".format(it)} mg/dL/5min") }
                if (medicalContext.bgTrend.isNotEmpty()) {
                    appendLine("- Recent trend: ${medicalContext.bgTrend.takeLast(4).joinToString(" → ") { it.toInt().toString() }} mg/dL")
                }
                appendLine("- IOB: ${"%.1f".format(medicalContext.iob)} U")
                appendLine("- COB: ${medicalContext.cob.toInt()} g")
                medicalContext.wcyclePhase?.let { appendLine("- Cycle phase: $it") }
                medicalContext.timeOfDay?.let { appendLine("- Time of day: $it") }
                appendLine()
            }
        } else {
            ""
        }

        return "$SYSTEM_PROMPT$contextSection\nUSER MESSAGE: \"$userText\""
    }
}
