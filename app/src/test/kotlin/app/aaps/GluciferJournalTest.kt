package app.aaps

import app.aaps.core.data.model.CA
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SC
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import com.google.common.truth.Truth.assertThat
import java.time.LocalDate
import java.time.ZoneId
import org.junit.jupiter.api.Test

class GluciferJournalTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val today = LocalDate.of(2026, 3, 30)
    private fun start(daysBack: Long) = today.minusDays(daysBack).atStartOfDay(zone).toInstant().toEpochMilli()
    private val now = start(0) + 3600000L

    private fun steps(device: String, delta: Int, age: Long = 0) = SC(
        timestamp = now - age, duration = 300000L, device = device, steps5min = delta,
        steps10min = 99, steps15min = 99, steps30min = 99, steps60min = 99, steps180min = 99
    )

    @Test fun oneSourceAndNoOverlappingWindows() {
        val records = listOf(steps("Wear", 52), steps("Wear", 50, 1000), steps("Wear", 41, 300000),
            steps("PhoneSensor", 110), steps("HealthConnect", 90))
        assertThat(dailySteps(records, "auto", zone, now)?.get(today)).isEqualTo(93L)
        assertThat(dailySteps(records, "hc_only", zone, now)?.get(today)).isEqualTo(90L)
        assertThat(dailySteps(records, "disabled", zone, now)).isNull()
        assertThat(dailySteps(records.takeLast(2), "prefer_wear", zone, now)).isNull()
        assertThat(dailySteps(records.takeLast(2), "auto", zone, now)?.get(today)).isEqualTo(90L)
    }

    @Test fun invalidFutureAndHistoricalStepsIgnored() {
        val s = steps("Wear", 40)
        assertThat(dailySteps(listOf(s.copy(isValid = false), s.copy(referenceId = 3),
            s.copy(timestamp = now + 1)), "auto", zone, now)).isNull()
    }

    @Test fun extendedCarbsCountOnceOnOriginalDayAndGapsDoNotReset() {
        val meal = CA(timestamp = start(0) - 1800000L, duration = 7200000L, amount = 30.0)
        val rows = listOf(meal, meal.copy(amount = 50.0), meal.copy(timestamp = start(27)),
            meal.copy(timestamp = start(28)), meal.copy(timestamp = now + 1),
            meal.copy(timestamp = now, isValid = false), meal.copy(timestamp = now, amount = -1.0))
        val data = journalAt(now, zone, emptyList(), rows, null, null)
        assertThat(data.meals).containsExactly(today.minusDays(1), today.minusDays(27))
        val quest = data.quests(6000)[1]
        assertThat(quest.done).isFalse()
        assertThat(quest.days).isEqualTo(2)
    }

    @Test fun coachUsesCompletedLocalDaysAtDstBoundary() {
        fun bg(ts: Long, v: Double) = GV(timestamp = ts, value = v, raw = null, noise = null,
            trendArrow = TrendArrow.NONE, sourceSensor = SourceSensor.UNKNOWN)
        val rows = listOf(bg(start(1), 70.0), bg(start(0) - 1, 180.0), bg(start(0), 200.0),
            bg(start(28), 100.0), bg(start(29), 100.0), bg(now + 1, 100.0))
        val data = journalAt(now, zone, rows, emptyList(), null, null)
        assertThat(data.tir[today.minusDays(1)]).isEqualTo(1.0)
        assertThat(data.tir[today]).isEqualTo(0.0)
        val quest = data.quests(6000)[0]
        assertThat(quest.done).isTrue()
        assertThat(quest.days).isEqualTo(2)
    }

    @Test fun noProgressForUnavailableInputs() {
        val data = journalAt(now, zone, emptyList(), null, null, null)
        assertThat(data.quests(6000).all { it.done == null && it.days == null }).isTrue()
    }

    @Test fun noDoseQuestAndNoStreakPenalty() {
        val data = journalAt(now, zone, emptyList(), emptyList(), mapOf(today to 6000L),
            setOf(today, today.minusDays(4), today.minusDays(14), today.minusDays(28)))
        val quests = data.quests(6000)
        assertThat(quests.map { it.clip }).containsExactly(Clip.STAR, Clip.WALK, Clip.BOOK, Clip.SLEEP)
        assertThat(quests[2].done).isTrue()
        assertThat(quests[3].days).isEqualTo(3)
        assertThat(quests[3].done).isTrue()
        assertThat(data.quests(6500)[2].done).isFalse()
    }
}
