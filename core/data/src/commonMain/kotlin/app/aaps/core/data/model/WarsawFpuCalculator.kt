package app.aaps.core.data.model

import kotlin.math.roundToInt

/**
 * Pure Kotlin Warsaw-method (FPU / fat-protein units) calculator and shared note marker helpers.
 *
 * 1 FPU = 100 kcal from fat (9 kcal/g) and protein (4 kcal/g), conventionally equivalent to
 * ~10 g of slow carbohydrates (eCarbs) before applying the user's [WarsawFpuConfig.factorPercent].
 */
data class WarsawFpuConfig(
    val thresholdFpu: Double = 1.0,
    val factorPercent: Int = 100,
    val defaultDelayMin: Int = 60,
    val defaultDurationMin: Int = 180,
    val minDelayMin: Int = 30,
    val maxDelayMin: Int = 180,
    val minDurationMin: Int = 60,
    val maxDurationMin: Int = 480,
    val maxECarbsGrams: Int = 100,
    val useLlmTiming: Boolean = true
) {
    fun sanitize(): WarsawFpuConfig {
        val safeThreshold = if (thresholdFpu.isFinite()) thresholdFpu.coerceIn(0.0, 10.0) else 1.0
        val safeFactor = factorPercent.coerceIn(50, 120)
        val safeMinDelay = minDelayMin.coerceIn(0, 240)
        val safeMaxDelay = maxDelayMin.coerceIn(safeMinDelay, 240)
        val safeDefaultDelay = defaultDelayMin.coerceIn(safeMinDelay, safeMaxDelay)
        val safeMinDuration = minDurationMin.coerceIn(15, MAX_ALLOWED_DURATION_MIN)
        val safeMaxDuration = maxDurationMin.coerceIn(safeMinDuration, MAX_ALLOWED_DURATION_MIN)
        val safeDefaultDuration = defaultDurationMin.coerceIn(safeMinDuration, safeMaxDuration)
        val safeMaxECarbs = maxECarbsGrams.coerceIn(10, 200)
        return copy(
            thresholdFpu = safeThreshold,
            factorPercent = safeFactor,
            defaultDelayMin = safeDefaultDelay,
            defaultDurationMin = safeDefaultDuration,
            minDelayMin = safeMinDelay,
            maxDelayMin = safeMaxDelay,
            minDurationMin = safeMinDuration,
            maxDurationMin = safeMaxDuration,
            maxECarbsGrams = safeMaxECarbs
        )
    }

    companion object {
        const val MAX_ALLOWED_DURATION_MIN = 480
        const val EXPAND_STEP_MIN = 15
    }
}

data class WarsawFpuResult(
    val fatGrams: Double,
    val proteinGrams: Double,
    val kcalFromFatProtein: Double,
    val fpuUnits: Double,
    val rawECarbsGrams: Double,
    val eCarbsGrams: Int,
    val wasClampedToMax: Boolean,
    val belowThreshold: Boolean,
    val delayMinutes: Int,
    val durationMinutes: Int,
    val usedLlmTiming: Boolean
)

data class EffectiveDelayResult(
    val effectiveDelayMin: Int,
    val wasClampedToZero: Boolean
)

object WarsawFpuCalculator {

    const val ECARBS_MARKER = "[AIMI_ECARBS]"
    const val KCAL_PER_GRAM_FAT = 9.0
    const val KCAL_PER_GRAM_PROTEIN = 4.0
    const val KCAL_PER_FPU = 100.0
    const val BASE_ECARBS_PER_FPU = 10.0
    const val MAX_ALLOWED_DURATION_MIN = WarsawFpuConfig.MAX_ALLOWED_DURATION_MIN
    const val EXPAND_STEP_MIN = WarsawFpuConfig.EXPAND_STEP_MIN

    private val FP_METADATA_REGEX = Regex("""\[F/P:\s*(\d+(?:\.\d+)?)g/(\d+(?:\.\d+)?)g]""")

    fun sanitizeGrams(value: Double): Double =
        if (value.isFinite() && value > 0.0) value else 0.0

    fun calculateFpuUnits(fatGrams: Double, proteinGrams: Double): Double {
        val fat = sanitizeGrams(fatGrams)
        val protein = sanitizeGrams(proteinGrams)
        return (fat * KCAL_PER_GRAM_FAT + protein * KCAL_PER_GRAM_PROTEIN) / KCAL_PER_FPU
    }

    fun calculateRawECarbs(fatGrams: Double, proteinGrams: Double, factorPercent: Int): Double {
        val safeFactor = factorPercent.coerceIn(50, 120)
        return calculateFpuUnits(fatGrams, proteinGrams) * BASE_ECARBS_PER_FPU * (safeFactor / 100.0)
    }

    /** Classic Warsaw absorption duration scale in minutes, rounded to [EXPAND_STEP_MIN]. */
    fun classicWarsawDurationMin(fpuUnits: Double): Int = when {
        !fpuUnits.isFinite() || fpuUnits < 1.5 -> 180
        fpuUnits < 2.5 -> 240
        fpuUnits < 3.5 -> 300
        fpuUnits < 4.5 -> 360
        else -> 480
    }

    fun roundDurationToStep(minutes: Int, stepMin: Int = EXPAND_STEP_MIN): Int {
        if (minutes <= 0) return stepMin
        return ((minutes + stepMin / 2) / stepMin) * stepMin
    }

    fun clampDelayMinutes(delayMin: Int, config: WarsawFpuConfig): Int {
        val safe = config.sanitize()
        return delayMin.coerceIn(safe.minDelayMin, safe.maxDelayMin)
    }

    fun clampDurationMinutes(durationMin: Int, config: WarsawFpuConfig): Int {
        val safe = config.sanitize()
        val rounded = roundDurationToStep(durationMin)
        return rounded.coerceIn(safe.minDurationMin, safe.maxDurationMin.coerceAtMost(MAX_ALLOWED_DURATION_MIN))
    }

    fun clampECarbsGrams(grams: Int, config: WarsawFpuConfig): Int {
        val safe = config.sanitize()
        return grams.coerceIn(0, safe.maxECarbsGrams)
    }

    /**
     * Computes effective eCarbs start delay relative to `now` when the meal itself has a
     * [carbTimeOffsetMin] (negative means meal was eaten in the past).
     * Never returns a negative delay so eCarbs cannot be scheduled into the past.
     */
    fun effectiveDelayMinutes(baseDelayMin: Int, carbTimeOffsetMin: Int): EffectiveDelayResult {
        val safeBase = baseDelayMin.coerceAtLeast(0)
        val raw = safeBase + carbTimeOffsetMin
        return if (raw < 0) {
            EffectiveDelayResult(effectiveDelayMin = 0, wasClampedToZero = true)
        } else {
            EffectiveDelayResult(effectiveDelayMin = raw, wasClampedToZero = false)
        }
    }

    fun calculate(
        fatGrams: Double,
        proteinGrams: Double,
        config: WarsawFpuConfig = WarsawFpuConfig(),
        llmDelayMin: Int? = null,
        llmDurationMin: Int? = null
    ): WarsawFpuResult {
        val safe = config.sanitize()
        val fat = sanitizeGrams(fatGrams)
        val protein = sanitizeGrams(proteinGrams)
        val kcal = fat * KCAL_PER_GRAM_FAT + protein * KCAL_PER_GRAM_PROTEIN
        val fpu = kcal / KCAL_PER_FPU
        val rawECarbs = fpu * BASE_ECARBS_PER_FPU * (safe.factorPercent / 100.0)

        val belowThreshold = fpu <= 0.0 || fpu < safe.thresholdFpu
        if (belowThreshold) {
            return WarsawFpuResult(
                fatGrams = fat,
                proteinGrams = protein,
                kcalFromFatProtein = kcal,
                fpuUnits = fpu,
                rawECarbsGrams = rawECarbs,
                eCarbsGrams = 0,
                wasClampedToMax = false,
                belowThreshold = true,
                delayMinutes = 0,
                durationMinutes = 0,
                usedLlmTiming = false
            )
        }

        val roundedECarbs = rawECarbs.roundToInt().coerceAtLeast(0)
        val clampedECarbs = roundedECarbs.coerceAtMost(safe.maxECarbsGrams)
        val wasClamped = roundedECarbs > safe.maxECarbsGrams

        val validLlmDelay = if (safe.useLlmTiming && llmDelayMin != null && llmDelayMin >= 0) llmDelayMin else null
        val validLlmDuration = if (safe.useLlmTiming && llmDurationMin != null && llmDurationMin > 0) llmDurationMin else null

        val delay = if (validLlmDelay != null) {
            clampDelayMinutes(validLlmDelay, safe)
        } else {
            safe.defaultDelayMin
        }

        val duration = if (validLlmDuration != null) {
            clampDurationMinutes(validLlmDuration, safe)
        } else {
            clampDurationMinutes(classicWarsawDurationMin(fpu).coerceAtLeast(safe.defaultDurationMin.coerceAtMost(safe.minDurationMin)), safe)
        }

        return WarsawFpuResult(
            fatGrams = fat,
            proteinGrams = protein,
            kcalFromFatProtein = kcal,
            fpuUnits = fpu,
            rawECarbsGrams = rawECarbs,
            eCarbsGrams = clampedECarbs,
            wasClampedToMax = wasClamped,
            belowThreshold = false,
            delayMinutes = delay,
            durationMinutes = duration,
            usedLlmTiming = validLlmDelay != null || validLlmDuration != null
        )
    }

    fun formatMacroValue(value: Double): String {
        val safe = sanitizeGrams(value)
        val roundedInt = safe.roundToInt()
        return if (kotlin.math.abs(safe - roundedInt) < 0.05) {
            roundedInt.toString()
        } else {
            val tenths = (safe * 10.0).roundToInt()
            "${tenths / 10}.${tenths % 10}"
        }
    }

    /** Formats `[F/P: Xg/Yg]` metadata without marking the entry as scheduled eCarbs. */
    fun formatFatProteinMetadata(fatGrams: Double, proteinGrams: Double, extra: String? = null): String {
        val tag = "[F/P: ${formatMacroValue(fatGrams)}g/${formatMacroValue(proteinGrams)}g]"
        val trimmedExtra = extra?.trim()?.takeIf { it.isNotEmpty() }
        return if (trimmedExtra == null) tag else "$trimmedExtra $tag"
    }

    /** Formats a `CA.notes` string tagged with [ECARBS_MARKER] and optional `[F/P: Xg/Yg]`. */
    fun formatECarbsNote(
        fatGrams: Double = 0.0,
        proteinGrams: Double = 0.0,
        extra: String? = null
    ): String {
        val parts = mutableListOf<String>()
        val trimmedExtra = extra?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmedExtra != null && !trimmedExtra.contains(ECARBS_MARKER)) {
            parts += trimmedExtra
        } else if (trimmedExtra != null) {
            return trimmedExtra
        }
        parts += ECARBS_MARKER
        if (sanitizeGrams(fatGrams) > 0.0 || sanitizeGrams(proteinGrams) > 0.0) {
            parts += "[F/P: ${formatMacroValue(fatGrams)}g/${formatMacroValue(proteinGrams)}g]"
        }
        return parts.joinToString(" ")
    }

    fun hasECarbsMarker(notes: String?): Boolean =
        notes?.contains(ECARBS_MARKER) == true

    fun hasFatProteinMetadata(notes: String?): Boolean =
        notes != null && FP_METADATA_REGEX.containsMatchIn(notes)

    /**
     * Parses `[F/P: Xg/Yg]` metadata into `(fatGrams, proteinGrams)` if present.
     */
    fun parseFatProteinMetadata(notes: String?): Pair<Double, Double>? {
        if (notes == null) return null
        val match = FP_METADATA_REGEX.find(notes) ?: return null
        val fat = match.groupValues[1].toDoubleOrNull() ?: return null
        val protein = match.groupValues[2].toDoubleOrNull() ?: return null
        return fat to protein
    }

    /**
     * Returns true if any valid unexpanded [CA] row represents an active or future AIMI eCarbs
     * entry (including rows that have already started whose absorption tail extends past [nowMs]).
     *
     * Must be called with **unexpanded** `CA` records because `AppRepository.expandCarbs()` does
     * not copy `notes` onto generated 15-minute ticks.
     */
    fun hasActiveOrFutureECarbs(carbs: List<CA>, nowMs: Long, requireMarker: Boolean = true): Boolean =
        carbs.any { ca ->
            ca.isValid &&
                ca.amount > 0.0 &&
                (!requireMarker || hasECarbsMarker(ca.notes)) &&
                (ca.timestamp + ca.duration.coerceAtLeast(0L)) > nowMs
        }

    /**
     * Computes remaining grams of unexpanded [CA] entries that have not yet been absorbed at [nowMs],
     * including the unelapsed tail of currently active extended carbs (`timestamp <= nowMs < timestamp + duration`).
     */
    fun remainingFutureTailGrams(carbs: List<CA>, nowMs: Long): Double {
        var total = 0.0
        for (ca in carbs) {
            if (!ca.isValid || ca.amount <= 0.0) continue
            val duration = ca.duration.coerceAtLeast(0L)
            total += when {
                ca.timestamp > nowMs -> ca.amount
                duration > 0L && (ca.timestamp + duration) > nowMs -> {
                    val remainingMs = (ca.timestamp + duration) - nowMs
                    ca.amount * (remainingMs.toDouble() / duration.toDouble())
                }
                else -> 0.0
            }
        }
        return total
    }
}
