package app.aaps

import kotlinx.coroutines.async

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.plugins.aps.openAPSAIMI.advisor.coachTirSnapshot
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class GluciferTest {
    @Test fun bolusAnimationWaitsForDismissal() = kotlinx.coroutines.runBlocking {
        val visible = kotlinx.coroutines.flow.MutableStateFlow(true)
        val waiting = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { awaitBolusDismissal(visible) }
        assertThat(waiting.isCompleted).isFalse()
        visible.value = false
        waiting.await()
        awaitBolusDismissal(visible)
    }

    private val now = 1_800_000_000_000L
    private val meal = CA(timestamp = now, dateCreated = now, duration = 0, amount = 20.0)
    private val bolus = BS(timestamp = now, dateCreated = now, amount = 1.0, type = BS.Type.NORMAL, iCfg = ICfg("test", 0, 0))

    private fun reading(value: Double) = GV(
        timestamp = now, raw = null, value = value, trendArrow = TrendArrow.NONE,
        noise = null, sourceSensor = SourceSensor.UNKNOWN
    )

    @Test fun coachBoundariesAndDailyPercentages() {
        val readings = listOf(53.0, 54.0, 70.0, 180.0, 181.0, 250.0, 251.0).map(::reading)
        val snapshot = checkNotNull(coachTirSnapshot(readings, now))
        assertThat(snapshot.inRange).isEqualTo(2.0 / 7)
        assertThat(snapshot.high).isEqualTo(2.0 / 7)
        assertThat(snapshot.veryHigh).isEqualTo(1.0 / 7)
        assertThat(snapshot.low).isEqualTo(1.0 / 7)
        assertThat(snapshot.veryLow).isEqualTo(1.0 / 7)
        assertThat(snapshot.daily.single().second).isEqualTo(snapshot.inRange)
    }

    @Test fun noExampleDataForMissingOrInvalidReadings() {
        val invalid = listOf(reading(20.0), reading(Double.NaN), reading(100.0).copy(isValid = false),
            reading(90.0).copy(timestamp = now + 1))
        assertThat(coachTirSnapshot(invalid, now)).isNull()
        assertThat(coachTirSnapshot(emptyList(), now)).isNull()
    }

    @Test fun onlyNewRecordsProduceVisualEvents() {
        assertThat(reactionFor(meal, now)).isEqualTo(Clip.CAKE)
        assertThat(reactionFor(bolus, now)).isEqualTo(Clip.FLASK)
        assertThat(reactionFor(bolus.copy(amount = 2.0), now)).isEqualTo(Clip.FLASK)
        assertThat(reactionFor(meal.copy(duration = 3600000), now)).isEqualTo(Clip.CAKE)
    }

    @Test fun ignoreAutomationPrimingAndBasal() {
        assertThat(reactionFor(bolus.copy(type = BS.Type.SMB), now)).isNull()
        assertThat(reactionFor(bolus.copy(type = BS.Type.PRIMING), now)).isNull()
        assertThat(reactionFor(bolus.copy(isBasalInsulin = true), now)).isNull()
        assertThat(reactionFor(bolus.copy(amount = 0.0), now)).isNull()
    }

    @Test fun ignoreHistoryEditsAndInvalidations() {
        assertThat(reactionFor(meal.copy(timestamp = now + 1), now)).isNull()
        assertThat(reactionFor(meal.copy(timestamp = now - 121000), now)).isNull()
        assertThat(reactionFor(meal.copy(version = 1), now)).isNull()
        assertThat(reactionFor(meal.copy(isValid = false), now)).isNull()
        assertThat(reactionFor(bolus.copy(referenceId = 1), now)).isNull()
        assertThat(reactionFor(bolus.copy(dateCreated = now - 121000), now)).isNull()
    }
}
