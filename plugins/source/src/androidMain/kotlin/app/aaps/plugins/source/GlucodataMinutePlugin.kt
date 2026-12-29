package app.aaps.plugins.source

import android.os.Bundle
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventNewBG
import app.aaps.core.interfaces.rx.events.EventRefreshOverview
import app.aaps.core.interfaces.source.BgSource
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.icons.IcGenericCgm
import app.aaps.plugins.source.compose.BgSourceComposeContent
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Isolated BG source plugin consuming Glucy / JugglucoNG native `glucodata.Minute` broadcasts
 * (`tk.glucodata.JugglucoSend`).
 *
 * Reception is wired through the existing static `DataReceiver` in `app/src/main/AndroidManifest.xml`
 * so the app package is registered once in Glucy's `queryBroadcastReceivers("glucodata.Minute")` list.
 * Leaves `XdripSourcePlugin` and `NSClient` untouched.
 */
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(570)
@SingleIn(AppScope::class)
@Inject
class GlucodataMinutePlugin(
    rh: ResourceHelper,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    config: Config,
    notificationManager: NotificationManager,
    private val persistenceLayer: PersistenceLayer,
    private val dateUtil: DateUtil,
    internal val rxBus: RxBus
) : AbstractBgSourcePlugin(
    pluginDescription = PluginDescription()
        .mainType(PluginType.BGSOURCE)
        .composeContent {
            BgSourceComposeContent(
                title = rh.gs(R.string.source_glucodata_minute)
            )
        }
        .icon(IcGenericCgm)
        .pluginName(TextRef.AndroidRes(R.string.source_glucodata_minute))
        .preferencesVisibleInSimpleMode(false)
        .description(TextRef.AndroidRes(R.string.description_source_glucodata_minute)),
    ownPreferences = emptyList(),
    aapsLogger = aapsLogger,
    rh = rh,
    preferences = preferences,
    config = config,
    notificationManager = notificationManager
), BgSource {

    private val processMutex = Mutex()
    internal val deduplicator = Deduplicator()

    /**
     * Entry point called from `DataReceiver` on `Intents.GLUCODATA_MINUTE`.
     * Extracts an immutable snapshot synchronously before dispatching DB persistence on IO.
     */
    fun processBroadcast(bundle: Bundle) {
        if (!isEnabled()) {
            aapsLogger.debug(LTag.BGSOURCE, "GlucodataMinute: ignored broadcast because plugin is disabled")
            return
        }
        val payload = extractPayload(bundle)
        pluginScope.launch(Dispatchers.IO) {
            handlePayload(payload, dateUtil.now())
        }
    }

    internal suspend fun handlePayload(payload: GlucodataPayload, now: Long): Boolean = processMutex.withLock {
        if (!isEnabled()) {
            aapsLogger.debug(LTag.BGSOURCE, "GlucodataMinute: ignored payload because plugin is disabled")
            return@withLock false
        }

        val rejection = validate(payload, now)
        if (rejection != null) {
            aapsLogger.debug(LTag.BGSOURCE, "GlucodataMinute: dropped reading - $rejection")
            return@withLock false
        }

        val mgdl = payload.mgdl!!
        val timeMillis = payload.timeMillis!!
        val serial = payload.serialNumber

        val dedupRejection = deduplicator.check(serial, timeMillis)
        if (dedupRejection != null) {
            aapsLogger.debug(LTag.BGSOURCE, "GlucodataMinute: dropped reading - $dedupRejection")
            return@withLock false
        }

        val trendArrow = resolveTrendArrow(payload.trendName, payload.trendIndex, payload.rate)
        val gv = GV(
            timestamp = timeMillis,
            value = mgdl.toDouble(),
            raw = null,
            noise = null,
            trendArrow = trendArrow,
            sourceSensor = SourceSensor.GLUCODATA_MINUTE
        )

        try {
            persistenceLayer.insertCgmSourceData(Sources.GlucodataMinute, listOf(gv), emptyList(), null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.error(LTag.BGSOURCE, "GlucodataMinute: failed to insert SGV $mgdl at $timeMillis (serial=$serial)", e)
            return@withLock false
        }

        deduplicator.recordAccepted(serial, timeMillis)
        logOptionalIobCob(payload)
        aapsLogger.info(
            LTag.BGSOURCE,
            "GlucodataMinute: accepted SGV=$mgdl mg/dL ts=$timeMillis serial=${serial ?: ""} " +
                "trend=$trendArrow rate=${payload.rate} alarm=${payload.alarm}"
        )

        try {
            rxBus.send(EventNewBG(gv.timestamp))
            rxBus.send(EventRefreshOverview("GlucodataMinutePlugin", now = true))
        } catch (e: Exception) {
            aapsLogger.error(LTag.BGSOURCE, "GlucodataMinute: error sending EventNewBG/EventRefreshOverview", e)
        }
        true
    }

    private fun logOptionalIobCob(payload: GlucodataPayload) {
        if (payload.iob != null || payload.eIob != null || payload.cob != null) {
            aapsLogger.debug(
                LTag.BGSOURCE,
                "GlucodataMinute metadata: IOB=${payload.iob} eIOB=${payload.eIob} COB=${payload.cob} " +
                    "iobCobTime=${payload.iobCobTime}"
            )
        }
    }

    /**
     * Immutable representation of `tk.glucodata.JugglucoSend.mkGlucosebundle`.
     * `glucodata.Minute.glucose` is intentionally ignored so parsing never depends on Glucy's display unit.
     */
    data class GlucodataPayload(
        val serialNumber: String?,
        val mgdl: Int?,
        val timeMillis: Long?,
        val rate: Float?,
        val trendIndex: Int?,
        val trendName: String?,
        val alarm: Int?,
        val iob: Float? = null,
        val eIob: Float? = null,
        val cob: Float? = null,
        val iobCobTime: Long? = null
    )

    /**
     * Deduplicates readings per `(serialNumber, timestamp)` pair:
     * - a serial change is accepted immediately (supports hot-swapping 1-min and 5-min sensors);
     * - for the same serial, accepts only strictly newer timestamps at least [MIN_INTERVAL_MS] apart
     *   (passes 1-min ticks with BLE jitter; drops IOB/COB rebroadcasts and rapid duplicates).
     */
    class Deduplicator(private val minIntervalMs: Long = MIN_INTERVAL_MS) {
        private var hasLast = false
        private var lastSerial: String = ""
        private var lastTimestamp: Long = 0L

        fun check(serialNumber: String?, timestamp: Long): String? {
            val normalizedSerial = serialNumber?.trim().orEmpty()
            if (!hasLast || normalizedSerial != lastSerial) return null
            if (timestamp <= lastTimestamp) {
                return "duplicate/older timestamp (ts=$timestamp <= last=$lastTimestamp, serial=$normalizedSerial)"
            }
            val delta = timestamp - lastTimestamp
            if (delta < minIntervalMs) {
                return "interval too short (${delta}ms < ${minIntervalMs}ms, serial=$normalizedSerial)"
            }
            return null
        }

        fun recordAccepted(serialNumber: String?, timestamp: Long) {
            hasLast = true
            lastSerial = serialNumber?.trim().orEmpty()
            lastTimestamp = timestamp
        }
    }

    companion object {
        const val ACTION_GLUCODATA_MINUTE = "glucodata.Minute"

        const val EXTRA_SERIAL = "glucodata.Minute.SerialNumber"
        const val EXTRA_MGDL = "glucodata.Minute.mgdl"
        const val EXTRA_RATE = "glucodata.Minute.Rate"
        const val EXTRA_TREND = "glucodata.Minute.Trend"
        const val EXTRA_TREND_NAME = "glucodata.Minute.TrendName"
        const val EXTRA_ALARM = "glucodata.Minute.Alarm"
        const val EXTRA_TIME = "glucodata.Minute.Time"

        // Optional GDH/GlucyNG extras (metadata only)
        const val EXTRA_IOB = "glucodata.Minute.IOB"
        const val EXTRA_E_IOB = "glucodata.Minute.eIOB"
        const val EXTRA_COB = "glucodata.Minute.COB"
        const val EXTRA_IOB_COB_TIME = "gdh.IOB_COB_time"

        const val MIN_MGDL = 39
        const val MAX_MGDL = 500
        const val MAX_FUTURE_SKEW_MS = 60_000L
        const val MIN_INTERVAL_MS = 45_000L

        fun extractPayload(bundle: Bundle): GlucodataPayload = GlucodataPayload(
            serialNumber = bundle.getString(EXTRA_SERIAL),
            mgdl = if (bundle.containsKey(EXTRA_MGDL)) bundle.getInt(EXTRA_MGDL) else null,
            timeMillis = if (bundle.containsKey(EXTRA_TIME)) bundle.getLong(EXTRA_TIME) else null,
            rate = if (bundle.containsKey(EXTRA_RATE)) bundle.getFloat(EXTRA_RATE) else null,
            trendIndex = if (bundle.containsKey(EXTRA_TREND)) bundle.getInt(EXTRA_TREND) else null,
            trendName = bundle.getString(EXTRA_TREND_NAME),
            alarm = if (bundle.containsKey(EXTRA_ALARM)) bundle.getInt(EXTRA_ALARM) else null,
            iob = if (bundle.containsKey(EXTRA_IOB)) bundle.getFloat(EXTRA_IOB) else null,
            eIob = if (bundle.containsKey(EXTRA_E_IOB)) bundle.getFloat(EXTRA_E_IOB) else null,
            cob = if (bundle.containsKey(EXTRA_COB)) bundle.getFloat(EXTRA_COB) else null,
            iobCobTime = if (bundle.containsKey(EXTRA_IOB_COB_TIME)) bundle.getLong(EXTRA_IOB_COB_TIME) else null
        )

        fun validate(payload: GlucodataPayload, now: Long): String? {
            val mgdl = payload.mgdl ?: return "missing $EXTRA_MGDL"
            if (mgdl !in MIN_MGDL..MAX_MGDL) {
                return "mgdl out of range ($mgdl not in $MIN_MGDL..$MAX_MGDL)"
            }
            val timeMillis = payload.timeMillis ?: return "missing $EXTRA_TIME"
            if (timeMillis <= 0L) {
                return "invalid timestamp ($timeMillis <= 0)"
            }
            if (timeMillis > now + MAX_FUTURE_SKEW_MS) {
                return "future timestamp ($timeMillis > now+$MAX_FUTURE_SKEW_MS [$now])"
            }
            return null
        }

        /**
         * Resolves a Glucy/JugglucoNG trend following `tk.glucodata.ExchangeTrend`:
         * 1. `TrendName` string when recognized;
         * 2. `Trend` int index (1..7);
         * 3. Finite `Rate` (mg/dL/min) using `ExchangeTrend.fromRate` thresholds (`±3.0`, `±2.0`, `±1.0`);
         * 4. `TrendArrow.NONE` when absent, zero/unknown, or non-finite (`NaN`/`Infinity`).
         */
        fun resolveTrendArrow(trendName: String?, trendIndex: Int?, rate: Float?): TrendArrow {
            if (!trendName.isNullOrBlank()) {
                val fromName = TrendArrow.fromString(trendName.trim())
                if (fromName != TrendArrow.NONE) return fromName
            }
            when (trendIndex) {
                1 -> return TrendArrow.DOUBLE_UP
                2 -> return TrendArrow.SINGLE_UP
                3 -> return TrendArrow.FORTY_FIVE_UP
                4 -> return TrendArrow.FLAT
                5 -> return TrendArrow.FORTY_FIVE_DOWN
                6 -> return TrendArrow.SINGLE_DOWN
                7 -> return TrendArrow.DOUBLE_DOWN
            }
            if (rate != null && rate.isFinite()) {
                return when {
                    rate >= 3.0f  -> TrendArrow.DOUBLE_UP
                    rate >= 2.0f  -> TrendArrow.SINGLE_UP
                    rate >= 1.0f  -> TrendArrow.FORTY_FIVE_UP
                    rate > -1.0f  -> TrendArrow.FLAT
                    rate > -2.0f  -> TrendArrow.FORTY_FIVE_DOWN
                    rate > -3.0f  -> TrendArrow.SINGLE_DOWN
                    else          -> TrendArrow.DOUBLE_DOWN
                }
            }
            return TrendArrow.NONE
        }
    }
}
