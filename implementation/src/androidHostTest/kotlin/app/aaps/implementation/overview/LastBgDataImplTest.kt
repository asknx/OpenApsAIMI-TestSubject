package app.aaps.implementation.overview

import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.aps.AutosensDataStore
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.whenever

class LastBgDataImplTest : TestBaseWithProfile() {

    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var autosensDataStore: AutosensDataStore

    private lateinit var sut: LastBgDataImpl
    private val time = 1000000L

    private val glucoseValue =
        GV(raw = 200.0, noise = 0.0, value = 200.0, timestamp = time, sourceSensor = SourceSensor.UNKNOWN, trendArrow = TrendArrow.FLAT)

    @BeforeEach
    fun setup() {
        whenever(iobCobCalculator.ads).thenReturn(autosensDataStore)
        sut = LastBgDataImpl(rh, dateUtil, persistenceLayer, profileFunction, preferences, iobCobCalculator)
        whenever(preferences.get(UnitDoubleKey.OverviewLowMark)).thenReturn(80.0)
        whenever(preferences.get(UnitDoubleKey.OverviewHighMark)).thenReturn(180.0)
        whenever(profileFunction.getUnits()).thenReturn(GlucoseUnit.MGDL)
    }

    @Test
    fun lastBg() = runTest {
        val bucketedData: MutableList<InMemoryGlucoseValue> = mutableListOf()
        bucketedData.add(InMemoryGlucoseValue(time, 70.0, sourceSensor = SourceSensor.UNKNOWN))
        // no data
        whenever(autosensDataStore.latestBg()).thenReturn(null)
        whenever(persistenceLayer.getLastGlucoseValue()).thenReturn(null)
        assertThat(sut.lastBg()).isNull()
        assertThat(sut.isLow()).isFalse()
        assertThat(sut.isHigh()).isFalse()

        // no bucketed but in db
        whenever(autosensDataStore.latestBg()).thenReturn(null)
        whenever(persistenceLayer.getLastGlucoseValue()).thenReturn(glucoseValue)
        assertThat(sut.lastBg()?.value).isEqualTo(200.0)
        assertThat(sut.isLow()).isFalse()
        assertThat(sut.isHigh()).isTrue()

        // in bucketed with same timestamp (5-minute sensor): keeps bucketed value
        whenever(autosensDataStore.latestBg()).thenReturn(bucketedData.first())
        whenever(persistenceLayer.getLastGlucoseValue()).thenReturn(glucoseValue)
        assertThat(sut.lastBg()?.value).isEqualTo(70.0)
        assertThat(sut.isLow()).isTrue()
        assertThat(sut.isHigh()).isFalse()

        // strictly newer valid DB reading (1-minute sensor before debounce): overrides bucketed
        val newerDb = glucoseValue.copy(timestamp = time + T.mins(1).msecs(), value = 112.0)
        whenever(persistenceLayer.getLastGlucoseValue()).thenReturn(newerDb)
        assertThat(sut.lastBg()?.value).isEqualTo(112.0)
        assertThat(sut.lastBg()?.timestamp).isEqualTo(time + T.mins(1).msecs())

        // strictly newer invalid DB reading (<= 39 mg/dL): keeps valid bucketed
        val invalidNewerDb = glucoseValue.copy(timestamp = time + T.mins(2).msecs(), value = 35.0)
        whenever(persistenceLayer.getLastGlucoseValue()).thenReturn(invalidNewerDb)
        assertThat(sut.lastBg()?.value).isEqualTo(70.0)
        assertThat(sut.lastBg()?.timestamp).isEqualTo(time)
    }

    @Test
    fun isActualBg() = runTest {
        // no bucketed but in db
        whenever(autosensDataStore.bucketedData).thenReturn(null)
        whenever(persistenceLayer.getLastGlucoseValue()).thenReturn(glucoseValue)
        whenever(dateUtil.now()).thenReturn(time + T.mins(1).msecs())
        assertThat(sut.isActualBg()).isTrue()
        whenever(dateUtil.now()).thenReturn(time + T.mins(9).msecs() + 1)
        assertThat(sut.isActualBg()).isFalse()

        // no data
        whenever(autosensDataStore.bucketedData).thenReturn(null)
        whenever(persistenceLayer.getLastGlucoseValue()).thenReturn(null)
        assertThat(sut.isActualBg()).isFalse()
    }
}
