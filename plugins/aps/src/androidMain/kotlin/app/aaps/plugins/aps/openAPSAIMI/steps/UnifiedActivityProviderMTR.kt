package app.aaps.plugins.aps.openAPSAIMI.steps

import app.aaps.core.keys.StringNonKey
import kotlinx.coroutines.runBlocking
import app.aaps.core.data.model.SC
import app.aaps.core.data.model.HR
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.AppScope

/**
 * 🎛️ Unified Activity Provider - MTR Implementation
 * 
 * Orchestrates data retrieval from multiple sources (Wear OS, Health Connect, Phone)
 * based on user preferences and data freshness validation.
 * 
 * Logic:
 * - Queries PersistenceLayer for data within specified window (freshness check)
 * - Filters by source based on preferred Mode (Wear, Auto, HC Only)
 * - Returns the most recent valid data point
 * 
 * @author MTR & Lyra AI - AIMI Activity Orchestrator
 */
@SingleIn(AppScope::class)
class UnifiedActivityProviderMTR @Inject constructor(
    private val persistenceLayer: PersistenceLayer,
    private val preferences: Preferences,
    private val aapsLogger: AAPSLogger
) : ActivityVitalsProvider {

    companion object {
        private const val TAG = "ActivityProvider"
        
        // Mode Values
        const val MODE_PREFER_WEAR = "prefer_wear"
        const val MODE_AUTO_FALLBACK = "auto"
        const val MODE_HEALTH_CONNECT_ONLY = "hc_only"
        const val MODE_DISABLED = "disabled"
        
        // Default Mode
        const val DEFAULT_MODE = MODE_AUTO_FALLBACK
        
        // Known Source Identifiers
        private const val SOURCE_HC = "HealthConnect"
        private const val SOURCE_PHONE = "PhoneSensor"
        

    }

    override fun getLatestSteps(windowMs: Long): StepsResult? {
        val mode = getMode()
        if (mode == MODE_DISABLED) return null
        
        val now = System.currentTimeMillis()
        val start = now - windowMs
        
        try {
            // Fetch all records in window
            // Note: getStepsCountFromTimeToTime returns list ordered by ?? Usually time.
            // We'll sort descending to be safe.
            val records = runBlocking { persistenceLayer.getStepsCountFromTimeToTime(start, now) }
                .sortedByDescending { it.timestamp }
                
            if (records.isEmpty()) return null
            
            // Separate by source
            val wearRecord = records.firstOrNull { isWearDevice(it.device) }
            val hcRecord = records.firstOrNull { it.device == SOURCE_HC }
            val phoneRecord = records.firstOrNull { it.device == SOURCE_PHONE }
            
            return when (mode) {
                MODE_PREFER_WEAR -> {
                    // Strict Wear OS preference (no fallback to HC/Phone)
                    wearRecord?.let { toStepsResult(it) }
                }
                MODE_HEALTH_CONNECT_ONLY -> {
                    hcRecord?.let { toStepsResult(it) }
                }
                MODE_AUTO_FALLBACK -> {
                    // Priority: Wear > HC > Phone
                    wearRecord?.let { toStepsResult(it) } 
                        ?: hcRecord?.let { toStepsResult(it) }
                        ?: phoneRecord?.let { toStepsResult(it) }
                }
                else -> null
            }
            
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "[$TAG] Error fetching steps", e)
            return null
        }
    }

    fun getStepsTotalSince(startMs: Long): StepsResult? {
        val mode = getMode()
        if (mode == MODE_DISABLED) return null

        val now = System.currentTimeMillis()

        return try {
            val records = runBlocking {
                persistenceLayer.getStepsCountFromTimeToTime(startMs, now)
            }.sortedBy { it.timestamp } // zeitlich vorwärts

            if (records.isEmpty()) return null

            // Quelle nach Modus auswählen
            val filtered = when (mode) {
                MODE_PREFER_WEAR ->
                    records.filter { isWearDevice(it.device) }

                MODE_HEALTH_CONNECT_ONLY ->
                    records.filter { it.device == SOURCE_HC }

                MODE_AUTO_FALLBACK -> {
                    val wear = records.filter { isWearDevice(it.device) }
                    // 🚀 FIX: Priority fallback - prefer HC over Phone instead of summing both
                    wear.ifEmpty { 
                        val hc = records.filter { it.device == SOURCE_HC }
                        hc.ifEmpty { records.filter { it.device == SOURCE_PHONE } }
                    }
                }
                else -> emptyList()
            }

            if (filtered.isEmpty()) return null

            // WICHTIG: nur Delta-Felder summieren
            // Snapshots contain rolling five-minute totals. Never add overlapping windows.
            val latest = filtered.last()
            val totalSteps = when ((now - startMs) / 60_000L) {
                5L -> latest.steps5min
                15L -> latest.steps15min
                60L -> latest.steps60min
                else -> {
                    var end = now
                    filtered.asReversed().sumOf { record ->
                        if (record.timestamp > end) 0 else {
                            end = record.timestamp - 300_000L
                            record.steps5min
                        }
                    }
                }
            }

            StepsResult(
                steps = totalSteps,
                timestamp = latest.timestamp,
                source = filtered.first().device,
                duration = now - startMs
            )
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "[$TAG] Error fetching total steps", e)
            null
        }
    }

    override fun getLatestHeartRate(windowMs: Long): HrResult? {
        val mode = getMode()
        if (mode == MODE_DISABLED) return null
        
        val now = System.currentTimeMillis()
        val start = now - windowMs
        
        try {
            val records = runBlocking { persistenceLayer.getHeartRatesFromTimeToTime(start, now) }
                .sortedByDescending { it.timestamp }
                
            if (records.isEmpty()) return null
            
            val wearRecord = records.firstOrNull { isWearDevice(it.device) }
            val hcRecord = records.firstOrNull { it.device == SOURCE_HC }
            
            return when (mode) {
                MODE_PREFER_WEAR -> wearRecord?.let { toHrResult(it) }
                MODE_HEALTH_CONNECT_ONLY -> hcRecord?.let { toHrResult(it) }
                MODE_AUTO_FALLBACK -> {
                    // Priority: Wear > HC
                    wearRecord?.let { toHrResult(it) } 
                        ?: hcRecord?.let { toHrResult(it) }
                }
                else -> null
            }
            
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "[$TAG] Error fetching HR", e)
            return null
        }
    }

    fun getAverageHeartRate(windowMs: Long): Double? {
        val mode = getMode()
        if (mode == MODE_DISABLED) return null

        val now = System.currentTimeMillis()
        val start = now - windowMs

        return try {
            val records = runBlocking { persistenceLayer.getHeartRatesFromTimeToTime(start, now) }
                .filter { it.beatsPerMinute > 0.0 }
            if (records.isEmpty()) return null

            val filtered = when (mode) {
                MODE_PREFER_WEAR -> records.filter { isWearDevice(it.device) }
                MODE_HEALTH_CONNECT_ONLY -> records.filter { it.device == SOURCE_HC }
                MODE_AUTO_FALLBACK -> {
                    val wear = records.filter { isWearDevice(it.device) }
                    wear.ifEmpty { records.filter { it.device == SOURCE_HC } }
                }
                else -> emptyList()
            }
            if (filtered.isEmpty()) null else filtered.map { it.beatsPerMinute }.average()
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "[$TAG] Error fetching average HR", e)
            null
        }
    }
    
    // Helpers
    
    private fun getMode(): String {
        return preferences.get(StringNonKey.AimiActivitySource)
    }
    
    private fun isWearDevice(device: String?): Boolean {
        if (device == null) return false
        return device != SOURCE_HC && device != SOURCE_PHONE
    }
    
    private fun toStepsResult(sc: SC): StepsResult {
        // Steps5min is usually the "recent rate". 
        // Or should we return sum of window? The method is getLatestSteps.
        // Returning the latest record's steps5min gives "current activity level".
        return StepsResult(
            steps = sc.steps5min, // Using 5min as standard accumulator
            timestamp = sc.timestamp,
            source = sc.device,
            duration = sc.duration
        )
    }
    
    private fun toHrResult(hr: HR): HrResult {
        return HrResult(
            bpm = hr.beatsPerMinute,
            timestamp = hr.timestamp,
            source = hr.device
        )
    }
}
