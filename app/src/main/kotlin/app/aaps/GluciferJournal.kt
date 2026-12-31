package app.aaps

import app.aaps.core.data.model.CA
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SC
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.advisor.CoachTirSnapshot
import app.aaps.plugins.aps.openAPSAIMI.advisor.coachTirSnapshot
import app.aaps.plugins.aps.openAPSAIMI.physio.AIMIPhysioManagerMTR
import app.aaps.plugins.aps.openAPSAIMI.steps.UnifiedActivityProviderMTR
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest

internal data class Journal(
    val today: LocalDate,
    val week: CoachTirSnapshot?,
    val tir: Map<LocalDate, Double>,
    val meals: Set<LocalDate>?,
    val steps: Map<LocalDate, Long>?,
    val sleep: Set<LocalDate>?
)

internal data class Quest(
    val title: String, val detail: String, val done: Boolean?, val days: Int?, val clip: Clip
)

internal fun Journal.quests(stepGoal: Int): List<Quest> {
    val yesterday = today.minusDays(1)
    val pct = tir[yesterday]?.let { (it * 100).toInt() }
    val count = steps?.get(today)
    return listOf(
        Quest("Время в диапазоне", "Вчера · ${pct?.let { "$it%" } ?: "—"} / $GAME_TIR_PERCENT%", pct?.let { it >= GAME_TIR_PERCENT },
            tir.takeIf { it.isNotEmpty() }?.count { (date, fraction) -> date < today && fraction * 100 >= GAME_TIR_PERCENT }, Clip.STAR),
        Quest("Дневник", "День с записью углеводов", meals?.contains(today), meals?.size, Clip.BOOK),
        Quest("Прогулка", "${count ?: "—"} / $stepGoal шагов", count?.let { it >= stepGoal },
            steps?.values?.count { it >= stepGoal }, Clip.WALK),
        Quest("Сон", "Запись по дате пробуждения", sleep?.contains(today), sleep?.size, Clip.SLEEP)
    )
}

private fun Long.day(zone: ZoneId) = Instant.ofEpochMilli(this).atZone(zone).toLocalDate()

// Same source priority as Health. Never sum rolling snapshots from different devices.
internal fun dailySteps(rows: List<SC>, mode: String, zone: ZoneId, now: Long): Map<LocalDate, Long>? {
    if (mode == UnifiedActivityProviderMTR.MODE_DISABLED) return null
    val totals = mutableMapOf<LocalDate, Long>()
    var end = now
    val groups = rows.filter { it.isValid && it.referenceId == null && it.timestamp <= now && it.steps5min >= 0 }
        .groupBy { it.timestamp.day(zone) }
    for (date in groups.keys.sortedDescending()) {
        val samples = groups.getValue(date)
        val hc = samples.filter { it.device == "HealthConnect" }
        val wear = samples.filter { it.device != "HealthConnect" && it.device != "PhoneSensor" }
        val selected = when (mode) {
            UnifiedActivityProviderMTR.MODE_PREFER_WEAR -> wear
            UnifiedActivityProviderMTR.MODE_HEALTH_CONNECT_ONLY -> hc
            UnifiedActivityProviderMTR.MODE_AUTO_FALLBACK -> wear.ifEmpty { hc.ifEmpty { samples } }
            else -> return null
        }
        for (row in selected.sortedByDescending { it.timestamp }) {
            if (row.timestamp > end) continue
            totals[date] = (totals[date] ?: 0L) + row.steps5min
            end = row.timestamp - 300_000L
        }
    }
    return totals.ifEmpty { null }
}

internal fun journalAt(
    now: Long, zone: ZoneId, bg: List<GV>, carbs: List<CA>?,
    steps: Map<LocalDate, Long>?, sleep: Set<LocalDate>?
): Journal {
    val today = now.day(zone)
    val start = today.minusDays(27)
    val week = coachTirSnapshot(bg.filter { it.timestamp >= now - 7 * 86_400_000L }, now)
    val tir = bg.groupBy { it.timestamp.day(zone) }.mapNotNull { (date, rows) ->
        if (date !in today.minusDays(28)..today) null
        else coachTirSnapshot(rows, now)?.let { date to it.inRange }
    }.toMap()
    // Original, unexpanded records only. One day counts once regardless of portions or amounts.
    val meals = carbs?.filter { it.isValid && it.referenceId == null && it.amount > 0 && it.timestamp <= now }
        ?.map { it.timestamp.day(zone) }?.filter { it in start..today }?.toSet()
    return Journal(today, week, tir, meals, steps?.filterKeys { it in start..today },
        sleep?.filter { it in start..today }?.toSet())
}

private suspend fun <T> optionalRead(read: suspend () -> T): T? = try {
    read()
} catch (cancel: CancellationException) {
    throw cancel
} catch (_: Exception) {
    null
}

// Bounded reads keep a long absence from turning into one large database query.
private suspend fun readWindow(db: PersistenceLayer, preferences: Preferences, now: Long, zone: ZoneId): Journal {
    val today = now.day(zone)
    val start = today.minusDays(27).atStartOfDay(zone).toInstant()
    val from = start.toEpochMilli()
    val bg = optionalRead { db.getBgReadingsDataFromTimeToTime(today.minusDays(28).atStartOfDay(zone).toInstant().toEpochMilli(), now, true) }
    val meals = optionalRead { db.getCarbsFromTimeNotExpanded(from, true) }
    val options = Rewards.book.value
    val steps = if (options?.trackSteps != true) null else optionalRead {
        val mode = preferences.get(StringNonKey.AimiActivitySource)
        if (mode == UnifiedActivityProviderMTR.MODE_DISABLED) null
        else dailySteps(db.getStepsCountFromTimeToTime(from, now), mode, zone, now)
    }
    val sleep = if (options?.trackSleep != true) null else optionalRead {
        AIMIPhysioManagerMTR.instance?.dataRepository?.recordedWakeDays(start, Instant.ofEpochMilli(now), zone)
    }
    return journalAt(now, zone, bg.orEmpty(), meals, steps, sleep)
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun journalFlow(db: PersistenceLayer, preferences: Preferences): Flow<Journal> =
    Rewards.book.filterNotNull().map { it.trackSteps to it.trackSleep }.distinctUntilChanged()
        .flatMapLatest { readJournal(db, preferences) }

private fun readJournal(db: PersistenceLayer, preferences: Preferences): Flow<Journal> = flow {
    val saved = Rewards.book.filterNotNull().first()
    var cursor = saved.lastScan
    while (true) {
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = now.day(zone)
        while (cursor > 0 && today.toEpochDay() - cursor > 28) {
            cursor += 28
            val end = LocalDate.ofEpochDay(cursor + 1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
            val missed = readWindow(db, preferences, end, zone)
            Rewards.change { it.collect(missed) }
        }
        val journal = readWindow(db, preferences, now, zone)
        Rewards.change { it.collect(journal) }
        cursor = today.toEpochDay()
        emit(journal)
        val midnight = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        delay((midnight - System.currentTimeMillis()).coerceIn(1000L, 300_000L))
    }
}.flowOn(Dispatchers.IO)
