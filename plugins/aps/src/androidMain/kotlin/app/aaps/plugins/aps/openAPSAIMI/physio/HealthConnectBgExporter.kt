package app.aaps.plugins.aps.openAPSAIMI.physio

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.BloodGlucoseRecord
import androidx.health.connect.client.records.MealType
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.BloodGlucose
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventNewBG
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.BooleanKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay

/**
 * Exports blood glucose readings from AAPS (including GlucodataMinutePlugin and all other CGM sources)
 * into Health Connect as [BloodGlucoseRecord].
 *
 * Disabled by default via [BooleanKey.AimiHealthConnectWriteBgEnable] to avoid conflicts
 * with external exporters such as Glucy or JugglucoNG.
 * Deduplicates entries using a deterministic `clientRecordId` based on timestamp.
 */
@SingleIn(AppScope::class)
class HealthConnectBgExporter @Inject constructor(
    private val context: Context,
    private val rxBus: RxBus,
    private val persistenceLayer: PersistenceLayer,
    private val preferences: Preferences,
    private val aapsLogger: AAPSLogger
) {
    companion object {
        private const val TAG = "HC_BG_EXPORT"
        internal const val MIN_VALID_BG_MGDL = 39.0
        internal const val MAX_VALID_BG_MGDL = 500.0
        private const val RECORD_ID_PREFIX = "aaps_aimi_bg_"

        internal fun buildClientRecordId(timestampMs: Long): String = "$RECORD_ID_PREFIX$timestampMs"

        internal fun isValidBgForExport(mgdl: Double): Boolean =
            mgdl.isFinite() && mgdl in MIN_VALID_BG_MGDL..MAX_VALID_BG_MGDL
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var collectorJob: Job? = null

    private val healthConnectClient: HealthConnectClient? by lazy {
        try {
            if (HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE) {
                HealthConnectClient.getOrCreate(context)
            } else null
        } catch (e: Exception) {
            aapsLogger.warn(LTag.APS, "[$TAG] Health Connect client unavailable: ${e.javaClass.simpleName}")
            null
        }
    }

    fun start() {
        stop()
        collectorJob = scope.launch {
            rxBus.toFlow(EventNewBG::class).collect { event ->
                if (!preferences.get(BooleanKey.AimiHealthConnectWriteBgEnable)) {
                    return@collect
                }
                exportReading(event.glucoseValueTimestamp)
            }
        }
        aapsLogger.info(LTag.APS, "[$TAG] Subscribed to EventNewBG (enabled=${isEnabled()})")
    }

    fun stop() {
        collectorJob?.cancel()
        collectorJob = null
    }

    fun isEnabled(): Boolean =
        preferences.get(BooleanKey.AimiHealthConnectWriteBgEnable)

    private suspend fun exportReading(requestedTimestampMs: Long?) {
        val client = healthConnectClient ?: return
        try {
            val granted = client.permissionController.getGrantedPermissions()
            if (AIMIHealthConnectPermissions.BG_WRITE_PERMISSION !in granted) {
                return
            }

            val now = System.currentTimeMillis()
            val windowStart = (requestedTimestampMs ?: now) - 10 * 60_000L
            val windowEnd = (requestedTimestampMs ?: now) + 60_000L
            suspend fun lookup() = persistenceLayer.getBgReadingsDataFromTimeToTime(windowStart, windowEnd, false)
                .firstOrNull { it.isValid && (requestedTimestampMs == null || it.timestamp == requestedTimestampMs) }
            val reading = lookup() ?: run {
                delay(500L)
                lookup()
            } ?: return
            if (!isEnabled() || !isValidBgForExport(reading.value)) return

            val instant = Instant.ofEpochMilli(reading.timestamp)
            val zoneOffset = ZoneId.systemDefault().rules.getOffset(instant)
            val record = BloodGlucoseRecord(
                time = instant,
                zoneOffset = zoneOffset,
                level = BloodGlucose.milligramsPerDeciliter(reading.value),
                specimenSource = BloodGlucoseRecord.SPECIMEN_SOURCE_INTERSTITIAL_FLUID,
                mealType = MealType.MEAL_TYPE_UNKNOWN,
                relationToMeal = BloodGlucoseRecord.RELATION_TO_MEAL_UNKNOWN,
                metadata = Metadata(
                    clientRecordId = buildClientRecordId(reading.timestamp),
                    clientRecordVersion = maxOf(1L, reading.dateCreated) + reading.version.coerceAtLeast(0).toLong()
                )
            )
            client.insertRecords(listOf(record))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: SecurityException) {
            aapsLogger.warn(LTag.APS, "[$TAG] Missing WRITE_BLOOD_GLUCOSE permission: ${e.javaClass.simpleName}")
        } catch (e: Exception) {
            aapsLogger.warn(LTag.APS, "[$TAG] Failed to export BG to Health Connect: ${e.javaClass.simpleName}")
        }
    }
}
