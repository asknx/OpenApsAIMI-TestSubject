package app.aaps.plugins.aps.openAPSAIMI.advisor.meal

import android.graphics.Bitmap
import app.aaps.core.data.model.WarsawFpuCalculator
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.round

/**
 * Common interface for AI vision and text meal-analysis providers
 */
interface AIVisionProvider {
    suspend fun estimateFromImage(bitmap: Bitmap, userDescription: String, apiKey: String, glucoseContext: String?): EstimationResult
    suspend fun estimateFromText(userDescription: String, apiKey: String, glucoseContext: String?): EstimationResult
    val displayName: String
    val providerId: String
}

/**
 * Refined Nutrition Models for V2
 */
data class VisibleFoodItem(val name: String, val amountInfo: String)

data class MacroRange(val estimate: Double, val min: Double, val max: Double)

data class EstimationResult(
    val description: String,
    val visibleItems: List<VisibleFoodItem>,
    val uncertainItems: List<String>,
    val carbs: MacroRange,
    val protein: MacroRange,
    val fat: MacroRange,
    /** eCarbs gram equivalent: (fat*9 + protein*4) / 10 (kept for backwards compatibility). */
    val fpuEquivalent: Double,
    val glycemicIndex: String,
    val absorptionSpeed: String,
    val confidence: String,
    val portionConfidence: String,
    val hiddenCarbRisk: String,
    val needsManualConfirmation: Boolean,
    val insulinRelevantNotes: List<String>,
    val reasoning: String,
    val recommendedCarbsForDose: Double,
    val recommendedCarbsReason: String,
    /** True Fat-Protein Units: (fat*9 + protein*4) / 100. */
    val fpuUnits: Double = 0.0,
    /** LLM-suggested eCarbs onset delay in minutes (unclamped to user prefs yet; sanity-bounded 0..240). */
    val absorptionDelayMin: Int? = null,
    /** LLM-suggested eCarbs absorption duration in minutes (sanity-bounded 60..480). */
    val absorptionDurationMin: Int? = null,
    val mealType: String = "MIXED",
    val kineticNote: String = ""
)

object FoodAnalysisPrompt {
    const val SYSTEM_PROMPT = """
You are a Clinical Nutritionist and Diabetic Carb-Counting expert.
Analyze the meal (image if provided, otherwise text description) and return STRICT JSON ONLY.

## NUTRITION PROTOCOL
1. Identify visible or described items and volume cues.
2. **FATSECRET / OPENFOODFACTS DATA (TRUTH SOURCE)**: If the "User clarification" contains database data, treat those nutritional values as HIGH-ACCURACY lab data for the identified product. Use them as your primary source for per-serving macros.
3. Carefully analyze other context in the "User clarification" field (e.g., "Half portion"). If it specifies a portion, calculate final totals adjusted by that portion.
4. Estimate mass (g) for Carbs, Protein, and Fat.
5. Assess Glycemic Impact, meal absorption kinetics (eCarbs delay/duration for fat & protein), and confidence levels.
6. If uncertain about volume or ingredients, lean conservative on 'estimate'.
7. Protein/Fat: Do NOT hallucinate hidden oils; be realistic/conservative.

## ABSORPTION KINETICS (ADVISORY FOR WARSAW FPU / eCarbs)
- `meal_type`: "FAST_CARB" | "MIXED" | "HIGH_FAT_PROTEIN" | "LOW_CARB_PROTEIN_FAT"
- `absorption_delay_min`: integer 0..240 (or null if negligible fat/protein). Typical: 60 for mixed meals, 90-120 for pizza/high-fat.
- `absorption_duration_min`: integer 60..480 (or null if negligible fat/protein). Typical: 180-300 depending on fat/protein load.
- `kinetic_note`: short explanation of expected glucose rise profile.

## GLUCOSE CONTEXT (ADVISORY)
If glucose context is provided (BG readings and trend):
- Use it to refine your **rationale** and **safety warnings**.
- **CRITICAL**: Do NOT adjust the `carbs_g` estimate based on glucose levels. Provide the most accurate **PHYSICAL MASS** estimate of the food regardless of the user's BG.
- Mention the trend and any insulin-relevant risks in your 'rationale'.

## JSON SCHEMA
{
  "food_name": "string",
  "visible_items": [{"name": "string", "amount": "string"}],
  "uncertain_items": ["string"],
  "carbs_g": { "estimate": number, "min": number, "max": number },
  "protein_g": { "estimate": number, "min": number, "max": number },
  "fat_g": { "estimate": number, "min": number, "max": number },
  "absorption_speed": "FAST" | "MIXED" | "SLOW",
  "meal_type": "FAST_CARB" | "MIXED" | "HIGH_FAT_PROTEIN" | "LOW_CARB_PROTEIN_FAT",
  "absorption_delay_min": integer | null,
  "absorption_duration_min": integer | null,
  "kinetic_note": "string",
  "glycemic_index": "LOW" | "MEDIUM" | "HIGH",
  "confidence": "LOW" | "MEDIUM" | "HIGH",
  "portion_confidence": "LOW" | "MEDIUM" | "HIGH",
  "hidden_carb_risk": "LOW" | "MEDIUM" | "HIGH",
  "needs_manual_confirmation": boolean,
  "insulin_relevant_notes": ["concise notes on glazes, hidden sugars, or high fiber"],
  "rationale": "concise nutrition summary including impact of glucose context and user clarification if provided"
}
"""

    fun buildUserPrompt(userDescription: String, glucoseContext: String?, hasImage: Boolean): String {
        return StringBuilder().apply {
            if (userDescription.isNotBlank()) {
                append(
                    if (hasImage) "User clarification: \"$userDescription\". "
                    else "Meal description: \"$userDescription\". "
                )
            }
            if (glucoseContext != null) append("$glucoseContext. ")
            append(
                if (hasImage) "Analyze this meal image and return JSON only according to the required schema."
                else "Analyze this meal description (no image provided) and return JSON only according to the required schema."
            )
        }.toString()
    }

    fun cleanJsonResponse(raw: String): String {
        return raw.trim()
            .removePrefix("```json").removePrefix("```")
            .removeSuffix("```")
            .trim()
            .let { if (!it.startsWith("{")) it.substringAfter("{").let { s -> "{$s" }.substringBeforeLast("}").let { s -> "$s}" } else it }
    }

    private fun roundToHalf(value: Double): Double = round(value * 2.0) / 2.0

    private fun clamp(v: Double): Double = if (v.isFinite()) v.coerceIn(0.0, 500.0) else 0.0

    private fun normalizeLevel(input: String?): String = input?.uppercase()?.let {
        if (it in listOf("LOW", "MEDIUM", "HIGH")) it else "MEDIUM"
    } ?: "MEDIUM"

    private fun normalizeSpeed(input: String?): String = input?.uppercase()?.let {
        if (it in listOf("FAST", "MIXED", "SLOW")) it else "MIXED"
    } ?: "MIXED"

    private fun normalizeMealType(input: String?): String = input?.uppercase()?.let {
        if (it in listOf("FAST_CARB", "MIXED", "HIGH_FAT_PROTEIN", "LOW_CARB_PROTEIN_FAT")) it else "MIXED"
    } ?: "MIXED"

    private fun JSONObject.optBoundedInt(key: String, min: Int, max: Int): Int? {
        if (!has(key) || isNull(key)) return null
        val raw = optDouble(key, Double.NaN)
        if (!raw.isFinite()) return null
        return raw.toInt().coerceIn(min, max)
    }

    private fun JSONObject.optMacroRange(key: String): MacroRange {
        val obj = optJSONObject(key)
        return if (obj != null) {
            val est = clamp(obj.optDouble("estimate", 0.0))
            val min = clamp(obj.optDouble("min", est))
            val max = clamp(obj.optDouble("max", est))
            MacroRange(est, min.coerceAtMost(est), max.coerceAtLeast(est))
        } else {
            val v = clamp(optDouble(key.removeSuffix("_g"), 0.0))
            MacroRange(v, v, v)
        }
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        val list = mutableListOf<String>()
        for (i in 0 until length()) list.add(optString(i))
        return list.filter { it.isNotBlank() }
    }

    private fun computeECarbsEquivalent(fat: Double, protein: Double): Double {
        return roundToHalf((fat * 9.0 + protein * 4.0) / 10.0)
    }

    private fun computeRecommendedCarbs(carbs: MacroRange, confidence: String, hiddenRisk: String, manualConf: Boolean): Pair<Double, String> {
        val conf = confidence.uppercase()
        val risk = hiddenRisk.uppercase()

        return when {
            (conf == "LOW" && manualConf) || (conf == "LOW" && risk == "LOW") ->
                carbs.min to "Confidence LOW: using minimum to avoid over-bolusing."
            conf == "LOW" && risk == "HIGH" ->
                carbs.estimate to "Confidence LOW but risk HIGH: using baseline estimate."
            conf == "MEDIUM" && risk == "HIGH" ->
                roundToHalf((carbs.estimate + carbs.max) / 2.0) to "Medium confidence & High Risk: leaning towards max."
            else ->
                carbs.estimate to "Stable estimate applied."
        }
    }

    fun parseJsonToResult(json: String): EstimationResult {
        val root = JSONObject(json)

        val carbs = root.optMacroRange("carbs_g")
        val protein = root.optMacroRange("protein_g")
        val fat = root.optMacroRange("fat_g")

        val confidence = normalizeLevel(root.optString("confidence"))
        val risk = normalizeLevel(root.optString("hidden_carb_risk"))
        val manualConf = root.optBoolean("needs_manual_confirmation", false)

        val fpuEquivalent = computeECarbsEquivalent(fat.estimate, protein.estimate)
        val fpuUnits = WarsawFpuCalculator.calculateFpuUnits(fat.estimate, protein.estimate)
        val (recCarbs, recReason) = computeRecommendedCarbs(carbs, confidence, risk, manualConf)

        val visibleJson = root.optJSONArray("visible_items")
        val visibleItems = mutableListOf<VisibleFoodItem>()
        if (visibleJson != null) {
            for (i in 0 until visibleJson.length()) {
                val item = visibleJson.optJSONObject(i) ?: continue
                visibleItems.add(VisibleFoodItem(item.optString("name"), item.optString("amount")))
            }
        }

        val delayMin = root.optBoundedInt("absorption_delay_min", 0, 240)
        val durationMin = root.optBoundedInt("absorption_duration_min", 60, WarsawFpuCalculator.MAX_ALLOWED_DURATION_MIN)
        val mealType = normalizeMealType(root.optString("meal_type", ""))
        val kineticNote = if (root.has("kinetic_note") && !root.isNull("kinetic_note")) {
            root.optString("kinetic_note", "").trim()
        } else {
            ""
        }

        return EstimationResult(
            description = root.optString("food_name", "Unknown Food"),
            visibleItems = visibleItems,
            uncertainItems = root.optJSONArray("uncertain_items").toStringList(),
            carbs = carbs,
            protein = protein,
            fat = fat,
            fpuEquivalent = fpuEquivalent,
            glycemicIndex = normalizeLevel(root.optString("glycemic_index")),
            absorptionSpeed = normalizeSpeed(root.optString("absorption_speed")),
            confidence = confidence,
            portionConfidence = normalizeLevel(root.optString("portion_confidence")),
            hiddenCarbRisk = risk,
            needsManualConfirmation = manualConf,
            insulinRelevantNotes = root.optJSONArray("insulin_relevant_notes").toStringList(),
            reasoning = root.optString("rationale", "No rationale provided."),
            recommendedCarbsForDose = roundToHalf(recCarbs),
            recommendedCarbsReason = recReason,
            fpuUnits = fpuUnits,
            absorptionDelayMin = delayMin,
            absorptionDurationMin = durationMin,
            mealType = mealType,
            kineticNote = kineticNote
        )
    }

    fun emptyErrorResult(desc: String, reason: String): EstimationResult {
        val zero = MacroRange(0.0, 0.0, 0.0)
        return EstimationResult(
            description = desc,
            visibleItems = emptyList(),
            uncertainItems = emptyList(),
            carbs = zero,
            protein = zero,
            fat = zero,
            fpuEquivalent = 0.0,
            glycemicIndex = "MEDIUM",
            absorptionSpeed = "MIXED",
            confidence = "LOW",
            portionConfidence = "LOW",
            hiddenCarbRisk = "LOW",
            needsManualConfirmation = true,
            insulinRelevantNotes = emptyList(),
            reasoning = reason,
            recommendedCarbsForDose = 0.0,
            recommendedCarbsReason = "Error recovery",
            fpuUnits = 0.0,
            absorptionDelayMin = null,
            absorptionDurationMin = null,
            mealType = "MIXED",
            kineticNote = ""
        )
    }
}
