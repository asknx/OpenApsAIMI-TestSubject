package app.aaps.plugins.aps.openAPSAIMI.advisor

import app.aaps.core.data.model.GV
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Read-only projection. Does not create an advisor, run coaching, or request treatment statistics. */
data class CoachTirSnapshot(
    val veryLow: Double,
    val low: Double,
    val inRange: Double,
    val high: Double,
    val veryHigh: Double,
    val daily: List<Pair<String, Double>>
)

fun coachTirSnapshot(readings: List<GV>, now: Long): CoachTirSnapshot? {
    val valid = readings.filter { it.isValid && it.value.isFinite() && it.value > 20.0 && it.timestamp <= now }
    // Never use the advisor's empty-input example values for the companion.
    if (valid.isEmpty()) return null
    val metrics = AimiAdvisorService.calculateJugglucoMetrics(valid.map { it.value })
    val date = SimpleDateFormat("dd.MM", Locale.getDefault())
    val daily = valid.sortedBy { it.timestamp }.groupBy { date.format(Date(it.timestamp)) }.map { (day, rows) ->
        day to AimiAdvisorService.calculateJugglucoMetrics(rows.map { it.value }).tirInRange
    }
    return CoachTirSnapshot(
        metrics.tirVeryLow, metrics.tirLow, metrics.tirInRange, metrics.tirHigh, metrics.tirVeryHigh, daily
    )
}
