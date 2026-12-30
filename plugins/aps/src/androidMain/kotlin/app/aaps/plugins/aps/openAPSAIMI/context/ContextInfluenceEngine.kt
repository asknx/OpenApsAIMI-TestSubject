package app.aaps.plugins.aps.openAPSAIMI.context

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent.*
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * Context Influence Engine — transforms active user context intents into bounded modulations.
 *
 * Safety bounds:
 * - smbFactorClamp: [0.50, 1.10]
 * - extraIntervalMin: [0, 10]
 * - Travel, MenstrualCycle (covered by WCycle), and Custom are strictly INFORMATIONAL (0% dose impact).
 */
@SingleIn(AppScope::class)
class ContextInfluenceEngine @Inject constructor(
    private val aapsLogger: AAPSLogger
) {

    data class ContextInfluence(
        val smbFactorClamp: Float,
        val extraIntervalMin: Int,
        val preferBasal: Boolean,
        val targetOverrideMgDl: Double? = null,
        val informationalOnly: Boolean = false,
        val reasoningSteps: List<String>
    ) {
        init {
            require(smbFactorClamp in 0.50f..1.10f) {
                "smbFactorClamp must be [0.50, 1.10], got $smbFactorClamp"
            }
            require(extraIntervalMin in 0..10) {
                "extraIntervalMin must be [0, 10], got $extraIntervalMin"
            }
        }

        val smbDeltaPercent: Int
            get() = kotlin.math.round((smbFactorClamp - 1.0f) * 100f).toInt()

        companion object {
            fun neutral() = ContextInfluence(
                smbFactorClamp = 1.0f,
                extraIntervalMin = 0,
                preferBasal = false,
                targetOverrideMgDl = null,
                informationalOnly = false,
                reasoningSteps = listOf("No active context")
            )
        }
    }

    fun computeInfluence(
        snapshot: ContextSnapshot,
        currentBG: Double,
        iob: Double,
        cob: Double,
        mode: ContextMode = ContextMode.BALANCED,
        configuredActivityTargetMgDl: Double = 150.0
    ): ContextInfluence {
        if (snapshot.intentCount == 0) {
            return ContextInfluence.neutral()
        }

        val reasoning = mutableListOf<String>()
        var smbFactor = 1.0f
        var extraInterval = 0
        var preferBasal = false
        var hasDoseModulatingIntent = false

        // Activity (highest priority for safety - hypo risk)
        if (snapshot.hasActivity) {
            hasDoseModulatingIntent = true
            val activityInfluence = processActivity(
                snapshot.activeIntents.filterIsInstance<Activity>(),
                currentBG, iob, mode, reasoning
            )
            smbFactor *= activityInfluence.smbFactor
            extraInterval = maxOf(extraInterval, activityInfluence.extraInterval)
            preferBasal = preferBasal || activityInfluence.preferBasal
        }

        // Illness (resistance - may allow slightly higher SMB when BG high)
        if (snapshot.hasIllness) {
            hasDoseModulatingIntent = true
            val illnessInfluence = processIllness(
                snapshot.activeIntents.filterIsInstance<Illness>(),
                currentBG, mode, reasoning
            )
            smbFactor *= illnessInfluence.smbFactor
            extraInterval = maxOf(extraInterval, illnessInfluence.extraInterval)
        }

        // Stress (milder than illness)
        if (snapshot.hasStress) {
            hasDoseModulatingIntent = true
            val stressInfluence = processStress(
                snapshot.activeIntents.filterIsInstance<Stress>(),
                currentBG, mode, reasoning
            )
            smbFactor *= stressInfluence.smbFactor
            extraInterval = maxOf(extraInterval, stressInfluence.extraInterval)
        }

        // Alcohol (delayed hypo risk - very conservative)
        if (snapshot.hasAlcohol) {
            hasDoseModulatingIntent = true
            val alcoholInfluence = processAlcohol(
                snapshot.activeIntents.filterIsInstance<Alcohol>(),
                currentBG, iob, mode, reasoning
            )
            smbFactor *= alcoholInfluence.smbFactor
            extraInterval = maxOf(extraInterval, alcoholInfluence.extraInterval)
            preferBasal = preferBasal || alcoholInfluence.preferBasal
        }

        // Unannounced meal risk (interval adjustment only)
        if (snapshot.hasMealRisk) {
            hasDoseModulatingIntent = true
            val mealInfluence = processMealRisk(
                snapshot.activeIntents.filterIsInstance<UnannouncedMealRisk>(),
                mode, reasoning
            )
            extraInterval = maxOf(extraInterval, mealInfluence.extraInterval)
        }

        // Informational-only intents (0% dose impact per medical safety policy)
        val informationalIntents = snapshot.activeIntents.filter {
            it is Travel || it is MenstrualCycle || it is Custom
        }
        if (informationalIntents.isNotEmpty()) {
            val names = informationalIntents.mapNotNull { it::class.simpleName }.distinct().joinToString(", ")
            reasoning.add("Informational only ($names): no dose impact")
        }

        val clampedSmb = if (hasDoseModulatingIntent) smbFactor.coerceIn(0.50f, 1.10f) else 1.0f
        val clampedInterval = if (hasDoseModulatingIntent) extraInterval.coerceIn(0, 10) else 0
        val targetOverride = if (preferBasal && snapshot.hasActivity) {
            configuredActivityTargetMgDl.coerceIn(100.0, 220.0)
        } else {
            null
        }

        if (hasDoseModulatingIntent && clampedSmb != smbFactor) {
            reasoning.add("SMB factor clamped: ${smbFactor.format(2)} → ${clampedSmb.format(2)} (safety bounds)")
        }

        aapsLogger.info(
            LTag.APS,
            "[ContextInfluence] Result: smb=$clampedSmb interval=+${clampedInterval}min preferBasal=$preferBasal targetOverride=$targetOverride infoOnly=${!hasDoseModulatingIntent}"
        )

        return ContextInfluence(
            smbFactorClamp = clampedSmb,
            extraIntervalMin = clampedInterval,
            preferBasal = preferBasal,
            targetOverrideMgDl = targetOverride,
            informationalOnly = !hasDoseModulatingIntent,
            reasoningSteps = reasoning
        )
    }

    private data class IntentInfluence(
        val smbFactor: Float,
        val extraInterval: Int,
        val preferBasal: Boolean
    )

    private fun processActivity(
        activities: List<Activity>,
        currentBG: Double,
        iob: Double,
        mode: ContextMode,
        reasoning: MutableList<String>
    ): IntentInfluence {
        val maxIntensity = activities.maxByOrNull { it.intensity }?.intensity ?: return IntentInfluence(1.0f, 0, false)
        val (smbFactor, intervalAdd, preferBasal) = when (maxIntensity) {
            Intensity.EXTREME -> Triple(0.60f, 8, true)
            Intensity.HIGH -> Triple(0.75f, 5, true)
            Intensity.MEDIUM -> Triple(0.85f, 3, true)
            Intensity.LOW -> Triple(0.92f, 1, false)
        }
        val adjustedSmb = when {
            currentBG < 90 -> (smbFactor * 0.85f).coerceAtLeast(0.50f)
            currentBG < 110 && iob > 2.0 -> (smbFactor * 0.90f).coerceAtLeast(0.50f)
            else -> smbFactor
        }
        val modeSmb = applyModeToSmb(adjustedSmb, mode)
        val modeInterval = applyModeToInterval(intervalAdd, mode)
        reasoning.add("Activity ${maxIntensity.name} [$mode] → SMB×${modeSmb.format(2)} +${modeInterval}min preferBasal=$preferBasal")
        return IntentInfluence(modeSmb, modeInterval, preferBasal)
    }

    private fun processIllness(
        illnesses: List<Illness>,
        currentBG: Double,
        mode: ContextMode,
        reasoning: MutableList<String>
    ): IntentInfluence {
        val maxIntensity = illnesses.maxByOrNull { it.intensity }?.intensity ?: return IntentInfluence(1.0f, 0, false)
        val (smbFactor, intervalAdd) = when {
            currentBG > 160 && maxIntensity >= Intensity.MEDIUM -> Pair(1.05f, 1)
            currentBG > 130 -> Pair(1.0f, 2)
            else -> Pair(0.95f, 3)
        }
        val modeSmb = applyModeToSmb(smbFactor, mode)
        val modeInterval = applyModeToInterval(intervalAdd, mode)
        reasoning.add("Illness ${maxIntensity.name} [$mode] BG=${currentBG.toInt()} → SMB×${modeSmb.format(2)} +${modeInterval}min")
        return IntentInfluence(modeSmb, modeInterval, false)
    }

    private fun processStress(
        stresses: List<Stress>,
        currentBG: Double,
        mode: ContextMode,
        reasoning: MutableList<String>
    ): IntentInfluence {
        val maxIntensity = stresses.maxByOrNull { it.intensity }?.intensity ?: return IntentInfluence(1.0f, 0, false)
        val (smbFactor, intervalAdd) = when (maxIntensity) {
            Intensity.EXTREME, Intensity.HIGH -> if (currentBG > 150) Pair(1.03f, 1) else Pair(0.98f, 2)
            Intensity.MEDIUM -> Pair(0.98f, 1)
            Intensity.LOW -> Pair(0.99f, 0)
        }
        val modeSmb = applyModeToSmb(smbFactor, mode)
        val modeInterval = applyModeToInterval(intervalAdd, mode)
        reasoning.add("Stress ${maxIntensity.name} [$mode] → SMB×${modeSmb.format(2)} +${modeInterval}min")
        return IntentInfluence(modeSmb, modeInterval, false)
    }

    private fun processAlcohol(
        alcohols: List<Alcohol>,
        currentBG: Double,
        iob: Double,
        mode: ContextMode,
        reasoning: MutableList<String>
    ): IntentInfluence {
        val maxIntensity = alcohols.maxByOrNull { it.intensity }?.intensity ?: return IntentInfluence(1.0f, 0, false)
        val (smbFactor, intervalAdd, preferBasal) = when (maxIntensity) {
            Intensity.EXTREME -> Triple(0.50f, 10, true)
            Intensity.HIGH -> Triple(0.65f, 7, true)
            Intensity.MEDIUM -> Triple(0.75f, 5, true)
            Intensity.LOW -> Triple(0.85f, 3, true)
        }
        val adjustedSmb = when {
            iob > 3.0 -> (smbFactor * 0.90f).coerceAtLeast(0.50f)
            currentBG < 110 -> (smbFactor * 0.85f).coerceAtLeast(0.50f)
            else -> smbFactor
        }
        val modeSmb = applyModeToSmb(adjustedSmb, mode)
        val modeInterval = applyModeToInterval(intervalAdd, mode)
        reasoning.add("Alcohol ${maxIntensity.name} [$mode] IOB=${iob.format(1)}U → SMB×${modeSmb.format(2)} +${modeInterval}min preferBasal=$preferBasal")
        return IntentInfluence(modeSmb, modeInterval, preferBasal)
    }

    private fun processMealRisk(
        mealRisks: List<UnannouncedMealRisk>,
        mode: ContextMode,
        reasoning: MutableList<String>
    ): IntentInfluence {
        val maxIntensity = mealRisks.maxByOrNull { it.intensity }?.intensity ?: return IntentInfluence(1.0f, 0, false)
        val baseInterval = when (maxIntensity) {
            Intensity.EXTREME, Intensity.HIGH -> 4
            Intensity.MEDIUM -> 2
            Intensity.LOW -> 1
        }
        val modeInterval = applyModeToInterval(baseInterval, mode)
        reasoning.add("MealRisk ${maxIntensity.name} [$mode] → interval +${modeInterval}min")
        return IntentInfluence(1.0f, modeInterval, false)
    }

    private fun applyModeToSmb(baseSmb: Float, mode: ContextMode): Float = when (mode) {
        ContextMode.CONSERVATIVE -> (baseSmb * 0.95f).coerceIn(0.50f, 1.10f)
        ContextMode.BALANCED -> baseSmb.coerceIn(0.50f, 1.10f)
        ContextMode.AGGRESSIVE -> (baseSmb / 0.95f).coerceIn(0.50f, 1.10f)
    }

    private fun applyModeToInterval(baseInterval: Int, mode: ContextMode): Int = when (mode) {
        ContextMode.CONSERVATIVE -> (baseInterval + 1).coerceIn(0, 10)
        ContextMode.BALANCED -> baseInterval.coerceIn(0, 10)
        ContextMode.AGGRESSIVE -> (baseInterval - 1).coerceIn(0, 10)
    }

    private fun Float.format(decimals: Int): String = "%.${decimals}f".format(this)
    private fun Double.format(decimals: Int): String = "%.${decimals}f".format(this)
}

enum class ContextMode {
    CONSERVATIVE,
    BALANCED,
    AGGRESSIVE
}
