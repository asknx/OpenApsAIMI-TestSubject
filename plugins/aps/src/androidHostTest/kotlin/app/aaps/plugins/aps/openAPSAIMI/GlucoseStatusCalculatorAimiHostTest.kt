package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.interfaces.aps.AutosensDataStore
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPS.DeltaCalculator
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class GlucoseStatusCalculatorAimiHostTest {

    private lateinit var log: AAPSLogger
    private lateinit var iobCobCalculator: IobCobCalculator
    private lateinit var ads: AutosensDataStore
    private lateinit var dateUtil: DateUtil
    private lateinit var fmt: DecimalFormatter
    private lateinit var deltaCalculator: DeltaCalculator
    private lateinit var preferences: Preferences
    private lateinit var calculator: GlucoseStatusCalculatorAimi

    @BeforeEach
    fun setUp() {
        log = mock()
        iobCobCalculator = mock()
        ads = mock()
        dateUtil = mock()
        fmt = mock()
        deltaCalculator = DeltaCalculator(log)
        preferences = mock()
        whenever(iobCobCalculator.ads).thenReturn(ads)
        whenever(fmt.to1Decimal(any())).thenReturn("0.0")
        whenever(fmt.to2Decimal(any())).thenReturn("0.00")
        whenever(preferences.get(DoubleKey.OApsAIMIAutodriveAcceleration)).thenReturn(1.0)
        whenever(preferences.get(DoubleKey.OApsAIMIcombinedDelta)).thenReturn(1.0)
        whenever(preferences.get(IntKey.OApsAIMINightGrowthAgeYears)).thenReturn(12)
        calculator = GlucoseStatusCalculatorAimi(log, iobCobCalculator, dateUtil, fmt, deltaCalculator, preferences)
    }

    @Test
    fun `1-minute latest reading is prepended without mutating bucketedData and keeps real-time deltas and quadratic fit`() {
        val bucketHeadTs = 10_000_000L
        val oneMinTs = bucketHeadTs + 60_000L
        // Linear +1 mg/dL per min (+5 mg/dL per 5 min)
        val bucketed = mutableListOf(
            gv(bucketHeadTs, 110.0),
            gv(bucketHeadTs - 5 * 60_000L, 105.0),
            gv(bucketHeadTs - 10 * 60_000L, 100.0),
            gv(bucketHeadTs - 15 * 60_000L, 95.0),
            gv(bucketHeadTs - 20 * 60_000L, 90.0)
        )
        val freshOneMin = gv(oneMinTs, 111.0, SourceSensor.GLUCODATA_MINUTE)

        whenever(dateUtil.now()).thenReturn(oneMinTs + 10_000L)
        whenever(ads.getBucketedDataTableCopy()).thenReturn(bucketed)
        whenever(ads.latestBg()).thenReturn(freshOneMin)

        val result = calculator.compute(allowOldData = false)

        val gs = result.gs!!
        val features = result.features!!
        assertThat(gs.glucose).isWithin(0.001).of(111.0)
        assertThat(gs.date).isEqualTo(oneMinTs)
        // Real-time DeltaCalculator normalizes to mg/dL per 5 min and skips 1-min gap (< 2.5 min)
        assertThat(gs.delta).isWithin(0.05).of(5.0)
        // Real-time QuadraticFit uses real timestamps in 5-min units: linear +5/5min -> deltaPl/deltaPn ~ 5.0, a2 ~ 0.0
        assertThat(features.delta5Prev).isWithin(0.05).of(5.0)
        assertThat(features.delta5Next).isWithin(0.05).of(5.0)
        assertThat(features.a2).isWithin(0.05).of(0.0)
        // Underlying bucketedData must NOT be mutated
        assertThat(bucketed).hasSize(5)
        assertThat(bucketed[0].timestamp).isEqualTo(bucketHeadTs)
    }

    @Test
    fun `quadratic fit handles accelerating 1-minute reactive rise accurately with real timestamps`() {
        val t0 = 20_000_000L
        // Exact parabola: y(t_5min) = 100 + 4*t + 2*t^2 (rising & accelerating)
        fun parabola(minutesOffset: Double): Double {
            val t = minutesOffset / 5.0
            return 100.0 + 4.0 * t + 2.0 * t * t
        }
        val bucketed = mutableListOf(
            gv(t0 - 1 * 60_000L, parabola(-1.0)),
            gv(t0 - 6 * 60_000L, parabola(-6.0)),
            gv(t0 - 11 * 60_000L, parabola(-11.0)),
            gv(t0 - 16 * 60_000L, parabola(-16.0)),
            gv(t0 - 21 * 60_000L, parabola(-21.0))
        )
        val freshOneMin = gv(t0, parabola(0.0), SourceSensor.GLUCODATA_MINUTE)

        whenever(dateUtil.now()).thenReturn(t0 + 5_000L)
        whenever(ads.getBucketedDataTableCopy()).thenReturn(bucketed)
        whenever(ads.latestBg()).thenReturn(freshOneMin)

        val result = calculator.compute(allowOldData = false)
        val features = result.features!!
        // At t=0: a0 = 100, a1 = 4 (mg/dL/5m), a2 = 2 (mg/dL/5m^2)
        // deltaPn = y(1) - y(0) = 4 + 2 = 6.0; deltaPl = y(0) - y(-1) = 4 - 2 = 2.0
        assertThat(features.a0).isWithin(0.1).of(100.0)
        assertThat(features.a1).isWithin(0.1).of(4.0)
        assertThat(features.a2).isWithin(0.1).of(2.0)
        assertThat(features.delta5Next).isWithin(0.1).of(6.0)
        assertThat(features.delta5Prev).isWithin(0.1).of(2.0)
    }

    @Test
    fun `5-minute sensor with matching timestamp keeps calibrated smoothed bucketed reading`() {
        val ts = 10_000_000L
        val bucketed = mutableListOf(
            InMemoryGlucoseValue(ts, 115.0, smoothed = 108.0, sourceSensor = SourceSensor.SYAI_TAG),
            gv(ts - 5 * 60_000L, 106.0, SourceSensor.SYAI_TAG),
            gv(ts - 10 * 60_000L, 104.0, SourceSensor.SYAI_TAG),
            gv(ts - 15 * 60_000L, 102.0, SourceSensor.SYAI_TAG)
        )
        val rawSameTs = gv(ts, 120.0, SourceSensor.SYAI_TAG)

        whenever(dateUtil.now()).thenReturn(ts + 10_000L)
        whenever(ads.getBucketedDataTableCopy()).thenReturn(bucketed)
        whenever(ads.latestBg()).thenReturn(rawSameTs)

        val result = calculator.compute(allowOldData = false)

        assertThat(result.gs).isNotNull()
        assertThat(result.gs!!.glucose).isWithin(0.001).of(108.0)
        assertThat(result.gs!!.date).isEqualTo(ts)
    }

    @Test
    fun `allowOldData cache is immediately invalidated when a new 1-minute reading arrives within TTL`() {
        val bucketHeadTs = 10_000_000L
        val min1Ts = bucketHeadTs + 60_000L
        val min2Ts = bucketHeadTs + 120_000L
        val bucketed = mutableListOf(
            gv(bucketHeadTs, 108.0),
            gv(bucketHeadTs - 5 * 60_000L, 106.0),
            gv(bucketHeadTs - 10 * 60_000L, 104.0),
            gv(bucketHeadTs - 15 * 60_000L, 102.0)
        )
        var currentLatest = gv(min1Ts, 112.0, SourceSensor.GLUCODATA_MINUTE)
        whenever(dateUtil.now()).thenReturn(min1Ts + 5_000L)
        whenever(ads.getBucketedDataTableCopy()).thenReturn(bucketed)
        whenever(ads.latestBg()).thenAnswer { currentLatest }

        val first = calculator.getGlucoseStatusData(allowOldData = true)
        assertThat(first!!.glucose).isWithin(0.001).of(112.0)
        assertThat(first.date).isEqualTo(min1Ts)

        // Only 10s later (< 30s CACHE_TTL_MS), a new 1-min reading arrives
        currentLatest = gv(min2Ts, 118.0, SourceSensor.GLUCODATA_MINUTE)
        whenever(dateUtil.now()).thenReturn(min1Ts + 15_000L)

        val second = calculator.getGlucoseStatusData(allowOldData = true)
        assertThat(second!!.glucose).isWithin(0.001).of(118.0)
        assertThat(second.date).isEqualTo(min2Ts)
    }

    @Test
    fun `invalid fresh reading below 40 mgdl is ignored`() {
        val bucketHeadTs = 10_000_000L
        val bucketed = mutableListOf(
            gv(bucketHeadTs, 108.0),
            gv(bucketHeadTs - 5 * 60_000L, 106.0),
            gv(bucketHeadTs - 10 * 60_000L, 104.0),
            gv(bucketHeadTs - 15 * 60_000L, 102.0)
        )
        val invalidFresh = gv(bucketHeadTs + 60_000L, 35.0, SourceSensor.GLUCODATA_MINUTE)

        whenever(dateUtil.now()).thenReturn(bucketHeadTs + 70_000L)
        whenever(ads.getBucketedDataTableCopy()).thenReturn(bucketed)
        whenever(ads.latestBg()).thenReturn(invalidFresh)

        val result = calculator.compute(allowOldData = false)
        assertThat(result.gs!!.glucose).isWithin(0.001).of(108.0)
        assertThat(result.gs!!.date).isEqualTo(bucketHeadTs)
    }

    private fun gv(
        timestamp: Long,
        value: Double,
        sensor: SourceSensor = SourceSensor.GLUCODATA_MINUTE
    ) = InMemoryGlucoseValue(
        timestamp = timestamp,
        value = value,
        filledGap = false,
        sourceSensor = sensor
    )
}
