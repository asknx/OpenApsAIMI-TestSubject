package app.aaps.plugins.aps.openAPSAIMI.advisor

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.WarsawFpuCalculator
import app.aaps.core.data.model.GV
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Pure on-device analyzer that derives safe, previewable AIMI Mode parameter
 * suggestions from the user's own carb, bolus, and CGM history.
 *
 * No network or LLM calls, no hidden profile mutations.
 */
object AimiModeHistoryAnalyzer {

    enum class ModeCategory(val startHourInclusive: Int, val endHourInclusive: Int) {
        BFAST(5, 10),
        LUNCH(11, 15),
        DINNER(16, 22),
        HIGHCARB(0, 23)
    }

    sealed class AnalysisResult {
        data class InsufficientData(
            val mode: ModeCategory,
            val lookbackDays: Int,
            val foundMeals: Int,
            val requiredMeals: Int
        ) : AnalysisResult()

        data class Suggestion(
            val mode: ModeCategory,
            val lookbackDays: Int,
            val mealCount: Int,
            val typicalStartHour: Int,
            val typicalEndHour: Int,
            val medianCarbsGrams: Double,
            val medianBolusUnits: Double,
            val avg2hBgDeltaMgDl: Double?,
            val suggestedPrebolus1Units: Double,
            val suggestedPrebolus2Units: Double,
            val suggestedDurationMin: Int,
            val profileIc: Double,
            val profileIsfMgDl: Double,
            val maxBolusLimit: Double,
            val wasSafetyClamped: Boolean
        ) : AnalysisResult()
    }

    internal fun canApply(s: AnalysisResult.Suggestion, ic: Double, isf: Double, limit: Double): Boolean =
        validProfile(ic, isf, limit) && ic == s.profileIc && isf == s.profileIsfMgDl &&
            s.suggestedPrebolus1Units + s.suggestedPrebolus2Units <= minOf(limit, s.maxBolusLimit) + 1e-9

    private const val MIN_MEAL_CARBS_GRAMS = 5.0
    private const val DEFAULT_MIN_MEALS = 3
    private const val DEFAULT_HIGH_CARB_THRESHOLD_G = 60.0
    private const val SAFETY_CARB_BOLUS_FRACTION = 0.70

    private const val PREBOLUS_SEARCH_BEFORE_MS = 30L * 60_000L
    private const val PREBOLUS_SEARCH_AFTER_MS = 45L * 60_000L
    private const val BASELINE_BG_BEFORE_MS = 20L * 60_000L
    private const val BASELINE_BG_AFTER_MS = 15L * 60_000L
    private const val POST_BG_TARGET_MS = 120L * 60_000L
    private const val POST_BG_TOLERANCE_MS = 30L * 60_000L

    const val DEFAULT_LOOKBACK_DAYS = 14
    val SUPPORTED_LOOKBACK_DAYS = listOf(14, 21, 30)

    internal fun validProfile(ic: Double, isf: Double, limit: Double) =
        ic.isFinite() && ic > 0.1 && isf.isFinite() && isf > 1.0 && limit.isFinite() && limit > 0.0

    fun analyze(
        mode: ModeCategory,
        carbs: List<CA>,
        boluses: List<BS>,
        bgReadings: List<GV>,
        profileIc: Double,
        profileIsfMgDl: Double,
        maxBolus: Double,
        lookbackDays: Int = DEFAULT_LOOKBACK_DAYS,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        minMeals: Int = DEFAULT_MIN_MEALS,
        highCarbThresholdGrams: Double = DEFAULT_HIGH_CARB_THRESHOLD_G
    ): AnalysisResult {
        val safeDays = lookbackDays.coerceIn(7, 60)
        require(validProfile(profileIc, profileIsfMgDl, maxBolus))
        require(minMeals > 0 && highCarbThresholdGrams.isFinite() && highCarbThresholdGrams > 0)
        val safeIc = profileIc
        val safeIsf = profileIsfMgDl
        val safeMaxBolus = maxBolus.coerceAtMost(20.0)
        val windowStartMs = nowMs - TimeUnit.DAYS.toMillis(safeDays.toLong())

        val cal = Calendar.getInstance(timeZone)
        val validCarbs = carbs.filter {
            // Wizard shares the note with the immediate portion. Only the extended row is virtual.
            it.isValid && it.amount.isFinite() && it.amount >= MIN_MEAL_CARBS_GRAMS &&
                it.timestamp in windowStartMs..nowMs && !(it.duration > 0 && WarsawFpuCalculator.hasECarbsMarker(it.notes))
        }
        val validBoluses = boluses.filter { it.isValid && it.type == BS.Type.NORMAL && !it.isBasalInsulin && it.amount.isFinite() && it.amount > 0.0 && it.timestamp <= nowMs }
        val validBg = bgReadings.filter { it.isValid && it.value in 39.0..500.0 }.sortedBy { it.timestamp }

        fun inMode(ca: CA): Boolean {
            cal.timeInMillis = ca.timestamp
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            return when (mode) {
                ModeCategory.HIGHCARB -> ca.amount >= highCarbThresholdGrams
                else -> hour in mode.startHourInclusive..mode.endHourInclusive
            }
        }

        // Nearby split entries count once. Assign each bolus to its nearest meal only.
        val grouped = mutableListOf<CA>()
        for (entry in validCarbs.sortedBy { it.timestamp }) {
            val last = grouped.lastOrNull()
            if (last != null && entry.timestamp - last.timestamp <= PREBOLUS_SEARCH_BEFORE_MS) {
                grouped[grouped.lastIndex] = last.copy(amount = last.amount + entry.amount)
            } else grouped.add(entry)
        }
        val linked = validBoluses.groupBy { b ->
            grouped.filter { b.timestamp in (it.timestamp - PREBOLUS_SEARCH_BEFORE_MS)..(it.timestamp + PREBOLUS_SEARCH_AFTER_MS) }
                .minByOrNull { kotlin.math.abs(it.timestamp - b.timestamp) }?.timestamp
        }
        val clustered = grouped.filter { it.amount.isFinite() && inMode(it) && linked.containsKey(it.timestamp) }

        if (clustered.size < minMeals) {
            return AnalysisResult.InsufficientData(
                mode = mode,
                lookbackDays = safeDays,
                foundMeals = clustered.size,
                requiredMeals = minMeals
            )
        }

        val mealHours = clustered.map { ca ->
            cal.timeInMillis = ca.timestamp
            cal.get(Calendar.HOUR_OF_DAY)
        }.sorted()

        val carbAmounts = clustered.map { it.amount }.sorted()
        val mealBoluses = clustered.map { ca ->
            linked.getValue(ca.timestamp).sumOf { it.amount }
        }.sorted()

        val bgDeltas = clustered.mapNotNull { ca ->
            val baseline = findClosestBg(
                validBg,
                targetMs = ca.timestamp,
                minMs = ca.timestamp - BASELINE_BG_BEFORE_MS,
                maxMs = ca.timestamp + BASELINE_BG_AFTER_MS
            )
            val twoHour = findClosestBg(
                validBg,
                targetMs = ca.timestamp + POST_BG_TARGET_MS,
                minMs = ca.timestamp + POST_BG_TARGET_MS - POST_BG_TOLERANCE_MS,
                maxMs = ca.timestamp + POST_BG_TARGET_MS + POST_BG_TOLERANCE_MS
            )
            if (baseline != null && twoHour != null) twoHour.value - baseline.value else null
        }

        val medianCarbs = median(carbAmounts)
        val medianBolus = median(mealBoluses)
        require(medianBolus.isFinite() && medianCarbs.isFinite())
        val avgDelta = if (bgDeltas.isNotEmpty()) bgDeltas.average() else null

        val baseTotalUnits = if (medianBolus > 0.0) {
            medianBolus
        } else {
            medianCarbs / safeIc
        }

        // Gentle BG-response feedback (bounded)
        val adjustedTotalUnits = when {
            avgDelta != null && avgDelta > 40.0 -> {
                val extraFromDelta = ((avgDelta - 25.0) / safeIsf).coerceIn(0.0, 0.15 * baseTotalUnits)
                baseTotalUnits + extraFromDelta
            }
            avgDelta != null && avgDelta < -20.0 -> baseTotalUnits * 0.85
            else -> baseTotalUnits
        }

        // Hard safety clamp: P1 + P2 <= min(maxBolus, 0.70 * medianCarbs / IC)
        val carbSafeCap = (SAFETY_CARB_BOLUS_FRACTION * medianCarbs / safeIc).coerceAtLeast(0.0)
        val totalCap = minOf(safeMaxBolus, carbSafeCap).coerceAtLeast(0.0)

        var rawP1 = adjustedTotalUnits * 0.55
        var rawP2 = adjustedTotalUnits * 0.45
        var wasClamped = false

        if (rawP1 + rawP2 > totalCap) {
            val scale = if (rawP1 + rawP2 > 0.0) totalCap / (rawP1 + rawP2) else 0.0
            rawP1 *= scale
            rawP2 *= scale
            wasClamped = true
        }

        val p1 = roundToStep(rawP1, 0.05).coerceIn(0.0, 10.0)
        val p2 = roundToStep(rawP2, 0.05).coerceIn(0.0, 10.0)

        // Ensure rounding cannot push P1 + P2 over totalCap
        val finalP1: Double
        val finalP2: Double
        if (p1 + p2 > totalCap + 1e-9 && totalCap >= 0.0) {
            val floorP1 = floorToStep(rawP1, 0.05).coerceIn(0.0, 10.0)
            val floorP2 = floorToStep(rawP2, 0.05).coerceIn(0.0, 10.0)
            finalP1 = floorP1
            finalP2 = floorP2
            wasClamped = true
        } else {
            finalP1 = p1
            finalP2 = p2
        }

        val baseDuration = if (mode == ModeCategory.HIGHCARB) 90 else 60
        val suggestedDuration = when {
            avgDelta != null && avgDelta > 60.0 -> (baseDuration + 30).coerceIn(30, 240)
            avgDelta != null && avgDelta > 35.0 -> (baseDuration + 15).coerceIn(30, 240)
            else -> baseDuration
        }

        val typicalStart = mealHours.first()
        val typicalEnd = mealHours.last() + 1

        return AnalysisResult.Suggestion(
            mode = mode,
            lookbackDays = safeDays,
            mealCount = clustered.size,
            typicalStartHour = typicalStart,
            typicalEndHour = typicalEnd,
            medianCarbsGrams = medianCarbs,
            medianBolusUnits = medianBolus,
            avg2hBgDeltaMgDl = avgDelta,
            suggestedPrebolus1Units = finalP1,
            suggestedPrebolus2Units = finalP2,
            suggestedDurationMin = suggestedDuration,
            profileIc = safeIc,
            profileIsfMgDl = safeIsf,
            maxBolusLimit = safeMaxBolus,
            wasSafetyClamped = wasClamped
        )
    }

    private fun findClosestBg(
        sortedReadings: List<GV>,
        targetMs: Long,
        minMs: Long,
        maxMs: Long
    ): GV? = sortedReadings
        .asSequence()
        .filter { it.timestamp in minMs..maxMs }
        .minByOrNull { kotlin.math.abs(it.timestamp - targetMs) }

    internal fun median(sortedValues: List<Double>): Double {
        if (sortedValues.isEmpty()) return 0.0
        val mid = sortedValues.size / 2
        return if (sortedValues.size % 2 == 0) {
            (sortedValues[mid - 1] + sortedValues[mid]) / 2.0
        } else {
            sortedValues[mid]
        }
    }

    private fun roundToStep(value: Double, step: Double): Double =
        (value / step).roundToInt() * step

    private fun floorToStep(value: Double, step: Double): Double =
        kotlin.math.floor(value / step + 1e-9) * step
}
