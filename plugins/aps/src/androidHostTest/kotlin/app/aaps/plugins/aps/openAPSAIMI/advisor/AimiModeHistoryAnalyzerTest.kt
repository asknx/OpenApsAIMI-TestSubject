package app.aaps.plugins.aps.openAPSAIMI.advisor

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.plugins.aps.openAPSAIMI.advisor.AimiModeHistoryAnalyzer.AnalysisResult
import app.aaps.plugins.aps.openAPSAIMI.advisor.AimiModeHistoryAnalyzer.ModeCategory
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class AimiModeHistoryAnalyzerTest {

    private val utc = TimeZone.getTimeZone("UTC")
    private val defaultICfg = ICfg("Rapid", TimeUnit.HOURS.toMillis(5), TimeUnit.MINUTES.toMillis(55), 1.0)

    private fun atUtc(dayOffsetFromNow: Int, hour: Int, minute: Int = 0, nowMs: Long): Long {
        val cal = Calendar.getInstance(utc)
        cal.timeInMillis = nowMs
        cal.add(Calendar.DAY_OF_YEAR, -dayOffsetFromNow)
        cal.set(Calendar.HOUR_OF_DAY, hour)
        cal.set(Calendar.MINUTE, minute)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    private fun fixedNow(): Long {
        val cal = Calendar.getInstance(utc)
        cal.set(2026, Calendar.DECEMBER, 20, 23, 0, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    @Test
    fun `returns InsufficientData when fewer than 3 meals exist in window`() {
        val now = fixedNow()
        val carbs = listOf(
            CA(timestamp = atUtc(1, 8, 0, now), duration = 0, amount = 40.0),
            CA(timestamp = atUtc(2, 8, 30, now), duration = 0, amount = 45.0),
            // The virtual portion has its own matching bolus but is not a third meal.
            CA(timestamp = atUtc(3, 8, 0, now), duration = 10_800_000L, amount = 18.0, notes = "[AIMI_ECARBS]"),
            // Outside 14d window
            CA(timestamp = atUtc(20, 8, 0, now), duration = 0, amount = 50.0)
        )

        val result = AimiModeHistoryAnalyzer.analyze(
            mode = ModeCategory.BFAST,
            carbs = carbs,
            boluses = carbs.map { BS(timestamp = it.timestamp, amount = 2.0, type = BS.Type.NORMAL, iCfg = defaultICfg) },
            bgReadings = emptyList(),
            profileIc = 10.0,
            profileIsfMgDl = 50.0,
            maxBolus = 5.0,
            lookbackDays = 14,
            nowMs = now,
            timeZone = utc
        )

        assertThat(result).isInstanceOf(AnalysisResult.InsufficientData::class.java)
        val insufficient = result as AnalysisResult.InsufficientData
        assertThat(insufficient.foundMeals).isEqualTo(2)
        assertThat(insufficient.lookbackDays).isEqualTo(14)
    }

    @Test
    fun `clusters breakfast meals calculates medians and enforces 70 percent safety clamp`() {
        val now = fixedNow()
        val bfastTimes = listOf(
            atUtc(1, 7, 30, now),
            atUtc(2, 8, 0, now),
            atUtc(3, 8, 30, now),
            atUtc(4, 9, 0, now)
        )
        // Lunch meal should NOT be included in BFAST cluster
        val lunchTime = atUtc(1, 13, 0, now)

        val carbs = bfastTimes.mapIndexed { idx, ts ->
            CA(timestamp = ts, duration = 0, amount = listOf(40.0, 50.0, 50.0, 60.0)[idx])
        } + CA(timestamp = lunchTime, duration = 0, amount = 100.0)

        // Intentionally large boluses so 70% * medianCarbs(50) / IC(10) = 3.5U cap engages
        val boluses = bfastTimes.map { ts ->
            BS(timestamp = ts - 10 * 60_000L, amount = 6.0, type = BS.Type.NORMAL, iCfg = defaultICfg)
        }

        val bgReadings = bfastTimes.flatMap { ts ->
            listOf(
                GV(timestamp = ts, raw = null, value = 110.0, trendArrow = TrendArrow.FLAT, noise = null, sourceSensor = SourceSensor.UNKNOWN),
                GV(timestamp = ts + 120 * 60_000L, raw = null, value = 140.0, trendArrow = TrendArrow.FLAT, noise = null, sourceSensor = SourceSensor.UNKNOWN)
            )
        }

        val result = AimiModeHistoryAnalyzer.analyze(
            mode = ModeCategory.BFAST,
            carbs = carbs,
            boluses = boluses,
            bgReadings = bgReadings,
            profileIc = 10.0,
            profileIsfMgDl = 50.0,
            maxBolus = 8.0,
            lookbackDays = 14,
            nowMs = now,
            timeZone = utc
        )

        assertThat(result).isInstanceOf(AnalysisResult.Suggestion::class.java)
        val s = result as AnalysisResult.Suggestion
        assertThat(s.mealCount).isEqualTo(4)
        assertThat(s.medianCarbsGrams).isWithin(1e-6).of(50.0)
        assertThat(s.medianBolusUnits).isWithin(1e-6).of(6.0)
        assertThat(s.avg2hBgDeltaMgDl).isWithin(1e-6).of(30.0)
        assertThat(s.wasSafetyClamped).isTrue()
        assertThat(s.suggestedPrebolus1Units + s.suggestedPrebolus2Units).isAtMost(3.5 + 1e-9)
    }

    @Test
    fun `respects maxBolus limit when smaller than carb safety fraction`() {
        val now = fixedNow()
        val times = listOf(atUtc(1, 19, 0, now), atUtc(2, 19, 30, now), atUtc(3, 20, 0, now))
        val carbs = times.map { CA(timestamp = it, duration = 0, amount = 100.0) }
        val boluses = times.map { BS(timestamp = it, amount = 9.0, type = BS.Type.NORMAL, iCfg = defaultICfg) }

        val result = AimiModeHistoryAnalyzer.analyze(
            mode = ModeCategory.DINNER,
            carbs = carbs,
            boluses = boluses,
            bgReadings = emptyList(),
            profileIc = 10.0,
            profileIsfMgDl = 40.0,
            maxBolus = 2.0,
            lookbackDays = 14,
            nowMs = now,
            timeZone = utc
        ) as AnalysisResult.Suggestion

        assertThat(result.wasSafetyClamped).isTrue()
        assertThat(result.suggestedPrebolus1Units + result.suggestedPrebolus2Units).isAtMost(2.0 + 1e-9)
    }

    @Test
    fun `HIGHCARB clusters meals with carbs at or above threshold`() {
        val now = fixedNow()
        val carbs = listOf(
            CA(timestamp = atUtc(1, 13, 0, now), duration = 0, amount = 75.0),
            CA(timestamp = atUtc(3, 20, 0, now), duration = 0, amount = 90.0),
            CA(timestamp = atUtc(5, 18, 0, now), duration = 0, amount = 80.0),
            CA(timestamp = atUtc(2, 8, 0, now), duration = 0, amount = 25.0) // below threshold
        )

        val result = AimiModeHistoryAnalyzer.analyze(
            mode = ModeCategory.HIGHCARB,
            carbs = carbs,
            boluses = carbs.map { BS(timestamp = it.timestamp, amount = 2.0, type = BS.Type.NORMAL, iCfg = defaultICfg) },
            bgReadings = emptyList(),
            profileIc = 10.0,
            profileIsfMgDl = 50.0,
            maxBolus = 10.0,
            lookbackDays = 14,
            nowMs = now,
            timeZone = utc
        ) as AnalysisResult.Suggestion

        assertThat(result.mealCount).isEqualTo(3)
        assertThat(result.medianCarbsGrams).isWithin(1e-6).of(80.0)
        assertThat(result.suggestedDurationMin).isEqualTo(90)
    }
    @Test
    fun rejectsMissingConstraintsAndInvalidProfiles() {
        for (v in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThat(AimiModeHistoryAnalyzer.validProfile(v, 50.0, 1.0)).isFalse()
            assertThat(AimiModeHistoryAnalyzer.validProfile(10.0, v, 1.0)).isFalse()
            assertThat(AimiModeHistoryAnalyzer.validProfile(10.0, 50.0, v)).isFalse()
        }
    }
    @Test
    fun splitMealsAndMissingBolusesCannotCreateEvidence() {
        val now = fixedNow()
        val entries = (1..3).map {
            CA(timestamp = atUtc(it, 8, 0, now), duration = 0, amount = 40.0)
        }
        fun runAnalysis(meals: List<CA>, boluses: List<BS>, limit: Double) =
            AimiModeHistoryAnalyzer.analyze(AimiModeHistoryAnalyzer.ModeCategory.BFAST,
                meals, boluses, emptyList(), 10.0, 50.0, limit, nowMs = now,
                timeZone = java.util.TimeZone.getTimeZone("UTC"))
        val doses = entries.map { BS(timestamp = it.timestamp, amount = 2.0, type = BS.Type.NORMAL, iCfg = defaultICfg) }
        val split = (0..2).map { entries.first().copy(timestamp = entries.first().timestamp + it * 60_000L) }
        assertThat(runAnalysis(split, doses, 1.0)).isInstanceOf(AnalysisResult.InsufficientData::class.java)
        assertThat(runAnalysis(entries, emptyList(), 1.0)).isInstanceOf(AnalysisResult.InsufficientData::class.java)
        val suggestion = runAnalysis(entries, doses, 0.04) as AnalysisResult.Suggestion
        assertThat(suggestion.suggestedPrebolus1Units + suggestion.suggestedPrebolus2Units).isAtMost(0.04)
        assertThat(suggestion.typicalStartHour).isEqualTo(8)
        assertThat(suggestion.typicalEndHour).isEqualTo(9)
        val regular = runAnalysis(entries, doses, 2.0) as AnalysisResult.Suggestion
        assertThat(AimiModeHistoryAnalyzer.canApply(regular, 10.0, 50.0, 2.0)).isTrue()
        assertThat(AimiModeHistoryAnalyzer.canApply(regular, 10.0, 50.0, 0.04)).isFalse()
        assertThat(AimiModeHistoryAnalyzer.canApply(regular, 11.0, 50.0, 2.0)).isFalse()
        assertThat(AimiModeHistoryAnalyzer.canApply(regular, 10.0, Double.NaN, 2.0)).isFalse()
    }
}
