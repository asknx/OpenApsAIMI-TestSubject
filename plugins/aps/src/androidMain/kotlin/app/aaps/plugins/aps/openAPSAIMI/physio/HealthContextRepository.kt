package app.aaps.plugins.aps.openAPSAIMI.physio

import android.content.Context
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.core.keys.BooleanKey
import app.aaps.plugins.aps.openAPSAIMI.steps.UnifiedActivityProviderMTR
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * 🏥 Health Context Repository
 *
 * Responsible for merging physiological data from multiple sources:
 * 1. Health Connect (Primary, Historical)
 * 2. Real-time Watch / Phone Service (Fallback/Augmentation)
 *
 * No fake defaults (no hardcoded RHR=60 or fake hrAvg15m=hrNow).
 */
@SingleIn(AppScope::class)
class HealthContextRepository @Inject constructor(
    private val context: Context,
    private val hcRepo: AIMIPhysioDataRepositoryMTR,
    private val featureExtractor: AIMIPhysioFeatureExtractorMTR,
    private val aggregator: PhysioAggregator,
    private val unifiedProvider: UnifiedActivityProviderMTR,
    private val sp: SP,
    private val aapsLogger: AAPSLogger
) {
    companion object {
        private const val TAG = "HealthContextRepo"
    }

    private var lastSnapshot: HealthContextSnapshot = HealthContextSnapshot.EMPTY

    fun fetchSnapshot(): HealthContextSnapshot {
        val now = System.currentTimeMillis()
        val sleepEnabled = sp.getBoolean(BooleanKey.AimiPhysioSleepDataEnable.key, true)
        val hrvEnabled = sp.getBoolean(BooleanKey.AimiPhysioHRVDataEnable.key, true)

        // 1. Fetch HC data honoring user toggles
        val sleepData = if (sleepEnabled) hcRepo.fetchSleepData() else null
        val hrvList = if (hrvEnabled) hcRepo.fetchHRVData(1).sortedBy { it.timestamp } else emptyList()
        val rhrList = hcRepo.fetchMorningRHR(7).sortedBy { it.timestamp }

        // 2. Fetch real-time data (Unified Provider: Wear > HC > Phone)
        val steps5Result = unifiedProvider.getStepsTotalSince(now - 5 * 60 * 1000L)
        val steps15Result = unifiedProvider.getStepsTotalSince(now - 15 * 60 * 1000L)
        val steps60Result = unifiedProvider.getStepsTotalSince(now - 60 * 60 * 1000L)
        val hrResult = unifiedProvider.getLatestHeartRate(15 * 60 * 1000L)

        val steps5: Int = steps5Result?.steps ?: 0
        val steps15: Int = steps15Result?.steps ?: 0
        val steps60: Int = steps60Result?.steps ?: 0
        val currentHR: Int = (hrResult?.bpm ?: 0.0).toInt()
        val hrAvg15m: Int = unifiedProvider.getAverageHeartRate(15 * 60 * 1000L)?.toInt() ?: 0

        // Nocturnal HRV priority using sorted timestamps
        val hrv = if (hrvList.isNotEmpty()) {
            if (sleepData != null && sleepData.hasValidData()) {
                hrvList.filter { it.timestamp in sleepData.startTime..sleepData.endTime }
                    .map { it.rmssd }
                    .average()
                    .takeIf { !it.isNaN() }
                    ?: hrvList.maxByOrNull { it.timestamp }?.rmssd
                    ?: 0.0
            } else {
                hrvList.maxByOrNull { it.timestamp }?.rmssd ?: 0.0
            }
        } else {
            0.0
        }

        // Honest RHR: 0 when no valid RHR readings exist (no fake 60 bpm default)
        val rhr = rhrList.filter { it.hasValidData() }.minByOrNull { it.bpm }?.bpm ?: 0

        // Sleep debt relative to 7.5h reference when valid sleep exists
        val sleepDebt = if (sleepData != null && sleepData.hasValidData()) {
            ((7.5 - sleepData.durationHours) * 60).toInt().coerceAtLeast(0)
        } else {
            0
        }

        // Confidence includes steps and honors enabled data sources
        var confidence = 0.0
        if (hrv > 0.0) confidence += 0.30
        if (currentHR > 0) confidence += 0.20
        if (sleepData?.hasValidData() == true) confidence += 0.30
        if (steps15 > 0 || steps60 > 0) confidence += 0.20

        val snapshot = HealthContextSnapshot(
            stepsLast5m = steps5,
            stepsLast15m = steps15,
            stepsLast60m = steps60,
            activityState = if (steps15 > 1000) "ACTIVE" else "IDLE",
            hrNow = currentHR,
            hrAvg15m = hrAvg15m,
            hrvRmssd = hrv,
            rhrResting = rhr,
            sleepDebtMinutes = sleepDebt,
            sleepEfficiency = sleepData?.efficiency ?: 0.0,
            timestamp = now,
            confidence = confidence.coerceIn(0.0, 1.0),
            source = "Merged(Unified+HC)",
            isValid = confidence > 0.25
        )

        lastSnapshot = snapshot
        return snapshot
    }

    fun getLastSnapshot(): HealthContextSnapshot = lastSnapshot

    fun getHcRepo(): AIMIPhysioDataRepositoryMTR = hcRepo

    fun forceHeavyRefresh() {
        if (sp.getBoolean(BooleanKey.AimiPhysioSleepDataEnable.key, true)) {
            hcRepo.fetchSleepData()
        }
        hcRepo.fetchMorningRHR(7)
        if (sp.getBoolean(BooleanKey.AimiPhysioHRVDataEnable.key, true)) {
            hcRepo.fetchHRVData(7)
        }
        fetchSnapshot()
    }
}
