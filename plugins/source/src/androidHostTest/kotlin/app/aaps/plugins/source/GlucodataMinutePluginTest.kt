package app.aaps.plugins.source

import android.os.Bundle
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.model.advancedFilteringSupported
import app.aaps.core.data.model.needsFlatBgCheck
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventNewBG
import app.aaps.core.interfaces.rx.events.EventRefreshOverview
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.plugins.source.GlucodataMinutePlugin.GlucodataPayload
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class GlucodataMinutePluginTest : TestBaseWithProfile() {

    private lateinit var testNotificationManager: NotificationManager
    private lateinit var persistenceLayer: PersistenceLayer
    private lateinit var testDateUtil: DateUtil
    private lateinit var testRxBus: RxBus
    private lateinit var plugin: GlucodataMinutePlugin

    private val baseNow = 1_700_000_000_000L

    @BeforeEach
    fun setUp() {
        testNotificationManager = mock()
        persistenceLayer = mock()
        testDateUtil = mock()
        testRxBus = mock()
        whenever(testDateUtil.now()).thenReturn(baseNow)
        whenever(rh.gs(R.string.source_glucodata_minute)).thenReturn("Glucodata (Glucy)")
        plugin = GlucodataMinutePlugin(
            rh = rh,
            aapsLogger = aapsLogger,
            preferences = preferences,
            config = config,
            notificationManager = testNotificationManager,
            persistenceLayer = persistenceLayer,
            dateUtil = testDateUtil,
            rxBus = testRxBus
        )
        plugin.setPluginEnabled(PluginType.BGSOURCE, true)
    }

    @Test
    fun `extractPayload reads exact JugglucoSend contract and ignores display glucose`() {
        val bundle = mock<Bundle>()
        whenever(bundle.getString(GlucodataMinutePlugin.EXTRA_SERIAL)).thenReturn("3MH00012345")
        whenever(bundle.containsKey(GlucodataMinutePlugin.EXTRA_MGDL)).thenReturn(true)
        whenever(bundle.getInt(GlucodataMinutePlugin.EXTRA_MGDL)).thenReturn(126)
        whenever(bundle.containsKey(GlucodataMinutePlugin.EXTRA_TIME)).thenReturn(true)
        whenever(bundle.getLong(GlucodataMinutePlugin.EXTRA_TIME)).thenReturn(baseNow - 10_000L)
        whenever(bundle.containsKey(GlucodataMinutePlugin.EXTRA_RATE)).thenReturn(true)
        whenever(bundle.getFloat(GlucodataMinutePlugin.EXTRA_RATE)).thenReturn(1.4f)
        whenever(bundle.containsKey(GlucodataMinutePlugin.EXTRA_TREND)).thenReturn(true)
        whenever(bundle.getInt(GlucodataMinutePlugin.EXTRA_TREND)).thenReturn(3)
        whenever(bundle.getString(GlucodataMinutePlugin.EXTRA_TREND_NAME)).thenReturn("FortyFiveUp")
        whenever(bundle.containsKey(GlucodataMinutePlugin.EXTRA_ALARM)).thenReturn(true)
        whenever(bundle.getInt(GlucodataMinutePlugin.EXTRA_ALARM)).thenReturn(0)
        whenever(bundle.containsKey(GlucodataMinutePlugin.EXTRA_IOB)).thenReturn(true)
        whenever(bundle.getFloat(GlucodataMinutePlugin.EXTRA_IOB)).thenReturn(2.15f)
        whenever(bundle.containsKey(GlucodataMinutePlugin.EXTRA_E_IOB)).thenReturn(true)
        whenever(bundle.getFloat(GlucodataMinutePlugin.EXTRA_E_IOB)).thenReturn(1.80f)
        whenever(bundle.containsKey(GlucodataMinutePlugin.EXTRA_COB)).thenReturn(true)
        whenever(bundle.getFloat(GlucodataMinutePlugin.EXTRA_COB)).thenReturn(24.0f)
        whenever(bundle.containsKey(GlucodataMinutePlugin.EXTRA_IOB_COB_TIME)).thenReturn(true)
        whenever(bundle.getLong(GlucodataMinutePlugin.EXTRA_IOB_COB_TIME)).thenReturn(baseNow - 5_000L)

        val payload = GlucodataMinutePlugin.extractPayload(bundle)

        assertThat(payload.serialNumber).isEqualTo("3MH00012345")
        assertThat(payload.mgdl).isEqualTo(126)
        assertThat(payload.timeMillis).isEqualTo(baseNow - 10_000L)
        assertThat(payload.rate).isEqualTo(1.4f)
        assertThat(payload.trendIndex).isEqualTo(3)
        assertThat(payload.trendName).isEqualTo("FortyFiveUp")
        assertThat(payload.alarm).isEqualTo(0)
        assertThat(payload.iob).isEqualTo(2.15f)
        assertThat(payload.eIob).isEqualTo(1.80f)
        assertThat(payload.cob).isEqualTo(24.0f)
        assertThat(payload.iobCobTime).isEqualTo(baseNow - 5_000L)
        verify(bundle, never()).getFloat(eq("glucodata.Minute.glucose"))
        verify(bundle, never()).getFloat(eq("glucodata.Minute.glucose"), any())
    }

    @Test
    fun `extractPayload leaves mgdl null when missing even if glucose key exists`() {
        val bundle = mock<Bundle>()
        whenever(bundle.containsKey(GlucodataMinutePlugin.EXTRA_MGDL)).thenReturn(false)
        whenever(bundle.containsKey(GlucodataMinutePlugin.EXTRA_TIME)).thenReturn(true)
        whenever(bundle.getLong(GlucodataMinutePlugin.EXTRA_TIME)).thenReturn(baseNow)

        val payload = GlucodataMinutePlugin.extractPayload(bundle)

        assertThat(payload.mgdl).isNull()
        assertThat(GlucodataMinutePlugin.validate(payload, baseNow)).isNotNull()
    }

    @Test
    fun `valid payload inserts trusted GLUCODATA_MINUTE reading and triggers events`() = runTest {
        val ts = baseNow - 5_000L
        val payload = payload(serial = "LIBRE3-001", mgdl = 135, time = ts, rate = 2.2f, trend = 2, trendName = "SingleUp")

        val accepted = plugin.handlePayload(payload, baseNow)

        assertThat(accepted).isTrue()
        val gvCaptor = argumentCaptor<List<GV>>()
        verify(persistenceLayer).insertCgmSourceData(eq(Sources.GlucodataMinute), gvCaptor.capture(), eq(emptyList()), eq(null))
        val gv = gvCaptor.firstValue.single()
        assertThat(gv.value).isEqualTo(135.0)
        assertThat(gv.timestamp).isEqualTo(ts)
        assertThat(gv.raw).isNull()
        assertThat(gv.noise).isNull()
        assertThat(gv.trendArrow).isEqualTo(TrendArrow.SINGLE_UP)
        assertThat(gv.sourceSensor).isEqualTo(SourceSensor.GLUCODATA_MINUTE)
        assertThat(gv.sourceSensor.advancedFilteringSupported()).isTrue()
        assertThat(gv.sourceSensor.needsFlatBgCheck()).isFalse()

        verify(testRxBus).send(any<EventNewBG>())
        verify(testRxBus).send(eq(EventRefreshOverview("GlucodataMinutePlugin", now = true)))
    }

    @Test
    fun `disabled plugin ignores payload and does not write to DB`() = runTest {
        plugin.setPluginEnabled(PluginType.BGSOURCE, false)

        val accepted = plugin.handlePayload(payload(mgdl = 120, time = baseNow), baseNow)

        assertThat(accepted).isFalse()
        verify(persistenceLayer, never()).insertCgmSourceData(any(), any(), any(), any())
        verify(testRxBus, never()).send(any())
    }

    @Test
    fun `boundary validation enforces mgdl range 39 to 500`() = runTest {
        assertThat(GlucodataMinutePlugin.validate(payload(mgdl = 38, time = baseNow), baseNow)).isNotNull()
        assertThat(GlucodataMinutePlugin.validate(payload(mgdl = 39, time = baseNow), baseNow)).isNull()
        assertThat(GlucodataMinutePlugin.validate(payload(mgdl = 500, time = baseNow), baseNow)).isNull()
        assertThat(GlucodataMinutePlugin.validate(payload(mgdl = 501, time = baseNow), baseNow)).isNotNull()
        assertThat(GlucodataMinutePlugin.validate(payload(mgdl = 0, time = baseNow), baseNow)).isNotNull()
        assertThat(GlucodataMinutePlugin.validate(payload(mgdl = null, time = baseNow), baseNow)).isNotNull()
    }

    @Test
    fun `boundary validation enforces positive timestamp and max 60s future skew`() = runTest {
        assertThat(GlucodataMinutePlugin.validate(payload(mgdl = 100, time = null), baseNow)).isNotNull()
        assertThat(GlucodataMinutePlugin.validate(payload(mgdl = 100, time = 0L), baseNow)).isNotNull()
        assertThat(GlucodataMinutePlugin.validate(payload(mgdl = 100, time = baseNow - 600_001L), baseNow)).isNotNull()
        assertThat(GlucodataMinutePlugin.validate(payload(mgdl = 100, time = -1_000L), baseNow)).isNotNull()
        assertThat(GlucodataMinutePlugin.validate(payload(mgdl = 100, time = baseNow + 60_000L), baseNow)).isNull()
        assertThat(GlucodataMinutePlugin.validate(payload(mgdl = 100, time = baseNow + 60_001L), baseNow)).isNotNull()
    }

    @Test
    fun `NaN infinity and missing rate never crash or produce DoubleDown`() = runTest {
        assertThat(GlucodataMinutePlugin.resolveTrendArrow(null, null, Float.NaN)).isEqualTo(TrendArrow.NONE)
        assertThat(GlucodataMinutePlugin.resolveTrendArrow("", 0, Float.NaN)).isEqualTo(TrendArrow.NONE)
        assertThat(GlucodataMinutePlugin.resolveTrendArrow(null, null, Float.POSITIVE_INFINITY)).isEqualTo(TrendArrow.NONE)
        assertThat(GlucodataMinutePlugin.resolveTrendArrow(null, null, Float.NEGATIVE_INFINITY)).isEqualTo(TrendArrow.NONE)
        assertThat(GlucodataMinutePlugin.resolveTrendArrow(null, null, null)).isEqualTo(TrendArrow.NONE)

        // Fallback to Trend int when TrendName is blank and Rate is NaN
        assertThat(GlucodataMinutePlugin.resolveTrendArrow("", 5, Float.NaN)).isEqualTo(TrendArrow.FORTY_FIVE_DOWN)

        // Fallback to finite Rate matching ExchangeTrend thresholds (±3.0, ±2.0, ±1.0)
        assertThat(GlucodataMinutePlugin.resolveTrendArrow("", 0, 3.0f)).isEqualTo(TrendArrow.DOUBLE_UP)
        assertThat(GlucodataMinutePlugin.resolveTrendArrow("", 0, 2.0f)).isEqualTo(TrendArrow.SINGLE_UP)
        assertThat(GlucodataMinutePlugin.resolveTrendArrow("", 0, 1.0f)).isEqualTo(TrendArrow.FORTY_FIVE_UP)
        assertThat(GlucodataMinutePlugin.resolveTrendArrow("", 0, 0.0f)).isEqualTo(TrendArrow.FLAT)
        assertThat(GlucodataMinutePlugin.resolveTrendArrow("", 0, -1.5f)).isEqualTo(TrendArrow.FORTY_FIVE_DOWN)
        assertThat(GlucodataMinutePlugin.resolveTrendArrow("", 0, -2.5f)).isEqualTo(TrendArrow.SINGLE_DOWN)
        assertThat(GlucodataMinutePlugin.resolveTrendArrow("", 0, -3.0f)).isEqualTo(TrendArrow.DOUBLE_DOWN)

        val accepted = plugin.handlePayload(
            payload(serial = "SIB-1", mgdl = 110, time = baseNow, rate = Float.NaN, trend = 0, trendName = ""),
            baseNow
        )
        assertThat(accepted).isTrue()
        val gvCaptor = argumentCaptor<List<GV>>()
        verify(persistenceLayer).insertCgmSourceData(eq(Sources.GlucodataMinute), gvCaptor.capture(), eq(emptyList()), eq(null))
        assertThat(gvCaptor.firstValue.single().trendArrow).isEqualTo(TrendArrow.NONE)
    }

    @Test
    fun `deduplication rejects under 45s and duplicates while accepting 45s or more`() = runTest {
        val t0 = baseNow - 300_000L
        assertThat(plugin.handlePayload(payload(serial = "SN-A", mgdl = 100, time = t0), baseNow)).isTrue()

        // Same timestamp (e.g. IOB/COB rebroadcast) -> rejected
        assertThat(plugin.handlePayload(payload(serial = "SN-A", mgdl = 100, time = t0), baseNow)).isFalse()
        // Older timestamp -> rejected
        assertThat(plugin.handlePayload(payload(serial = "SN-A", mgdl = 101, time = t0 - 60_000L), baseNow)).isFalse()
        // 44_999 ms later -> rejected
        assertThat(plugin.handlePayload(payload(serial = "SN-A", mgdl = 102, time = t0 + 44_999L), baseNow)).isFalse()
        // 45_000 ms later -> accepted (1-min sensor with BLE jitter)
        assertThat(plugin.handlePayload(payload(serial = "SN-A", mgdl = 103, time = t0 + 45_000L), baseNow)).isTrue()
        // 60_000 ms after that -> accepted
        assertThat(plugin.handlePayload(payload(serial = "SN-A", mgdl = 104, time = t0 + 105_000L), baseNow)).isTrue()

        verify(persistenceLayer, times(3)).insertCgmSourceData(eq(Sources.GlucodataMinute), any(), eq(emptyList()), eq(null))
    }

    @Test
    fun `serial number change accepts immediately even within 45s or earlier timestamp`() = runTest {
        val t0 = baseNow - 120_000L
        assertThat(plugin.handlePayload(payload(serial = "LIBRE-OLD", mgdl = 110, time = t0), baseNow)).isTrue()
        // Different sensor arrives 5 seconds later -> accepted immediately
        assertThat(plugin.handlePayload(payload(serial = "SYAI-NEW", mgdl = 118, time = t0 + 5_000L), baseNow)).isTrue()
        // Another sensor arrives with an older timestamp -> accepted immediately
        assertThat(plugin.handlePayload(payload(serial = "OTTAI-3", mgdl = 122, time = t0 - 10_000L), baseNow)).isTrue()

        verify(persistenceLayer, times(3)).insertCgmSourceData(eq(Sources.GlucodataMinute), any(), eq(emptyList()), eq(null))
    }

    @Test
    fun `transient DB failure does not advance deduplication watermark`() = runTest {
        val t0 = baseNow - 60_000L
        whenever(persistenceLayer.insertCgmSourceData(eq(Sources.GlucodataMinute), any(), eq(emptyList()), eq(null)))
            .thenThrow(RuntimeException("db busy"))
            .thenReturn(PersistenceLayer.TransactionResult())

        assertThat(plugin.handlePayload(payload(serial = "SN-A", mgdl = 115, time = t0), baseNow)).isFalse()
        assertThat(plugin.handlePayload(payload(serial = "SN-A", mgdl = 115, time = t0), baseNow)).isTrue()
        verify(persistenceLayer, times(2)).insertCgmSourceData(eq(Sources.GlucodataMinute), any(), eq(emptyList()), eq(null))
    }

    private fun payload(
        serial: String? = "SN-DEFAULT",
        mgdl: Int? = 120,
        time: Long? = baseNow,
        rate: Float? = 0.0f,
        trend: Int? = 4,
        trendName: String? = "Flat",
        alarm: Int? = 0
    ) = GlucodataPayload(
        serialNumber = serial,
        mgdl = mgdl,
        timeMillis = time,
        rate = rate,
        trendIndex = trend,
        trendName = trendName,
        alarm = alarm
    )
}
