package app.aaps

import android.content.Context
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate
import java.util.Properties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel

internal const val GAME_TIR_PERCENT = 75
internal const val MONTHLY_PASSES = 2
internal data class TirRun(val current: Int = 0, val best: Int = 0, val remaining: Int = MONTHLY_PASSES)

// Balance credits are dated the morning after the measured day. Use the actual
// glucose date for monthly passes, including at the December/January boundary.
internal fun tirRun(credits: Set<Long>, through: Long): TirRun {
    val first = credits.minOrNull() ?: return TirRun()
    var current = 0
    var best = 0
    var passes = MONTHLY_PASSES
    for (credit in first..through) {
        if (LocalDate.ofEpochDay(credit - 1).dayOfMonth == 1) passes = MONTHLY_PASSES
        if (credit in credits) {
            current++
            best = maxOf(best, current)
        } else if (current > 0) {
            if (passes > 0) passes-- else current = 0
        }
    }
    return TirRun(current, best, passes)
}

internal data class PlayGoals(val steps: Int = 6000)

internal val ranks = listOf(1, 3, 7, 14, 28, 50, 75, 100, 150, 200, 300, 365, 500, 750, 1000)
internal enum class Pathway(val id: String, val title: String, val hint: String, val stages: List<Int> = ranks) {
    BALANCE("balance", "Хранитель равновесия", "Лучшая серия с TIR от $GAME_TIR_PERCENT%"),
    JOURNAL("journal", "Летописец", "Дни с записью углеводов"),
    TRAIL("trail", "Странник", "Дни с личной целью шагов"),
    DREAM("dream", "Ловец снов", "Дни с записью сна"),
    VISIT("visit", "Добрый сосед", "Дни в гостях у Глюцифера"),
    PLAY("play", "Звездолов", "Дни с собранным созвездием"),
    MAGIC("magic", "Ученик мага", "Дни с фокусом Глюцифера"),
    FRIEND("friend", "Верный друг", "Дни с касанием рожек"),
    SCENES("scenes", "Режиссёр", "Разные мирные сцены", listOf(1, 2, 4, 6, 8, 10, 11)),
    DUO("duo", "Двойное заклинание", "Дни с двумя разными занятиями"),
    TRIO("trio", "Созвездие", "Дни с тремя разными занятиями")
}

internal val peacefulScenes = setOf(Clip.INTRO, Clip.HEART, Clip.IDLE, Clip.STAR, Clip.BOOK, Clip.SLEEP,
    Clip.WALK, Clip.CUP, Clip.TAP, Clip.MAD, Clip.SUPPORT)

// Only credited dates, cosmetic choices and game settings. No glucose readings, meal amounts or doses.
internal data class RewardBook(
    val rules: Map<Long, PlayGoals> = emptyMap(),
    val days: Map<String, Set<Long>> = emptyMap(),
    val scenes: Set<String> = emptySet(),
    val badges: Set<String> = emptySet(),
    val sky: Int = 3,
    val pet: Int = 0,
    val aura: Int = 0,
    val starDay: Long = -1,
    val starMask: Int = 0,
    val lastScan: Long = -1,
    val bestRun: Int = 0,
    val legacyBalance: Int = 0,
    val trackSteps: Boolean = false,
    val trackSleep: Boolean = false
) {
    val run by lazy {
        val calculated = tirRun(days[Pathway.BALANCE.id].orEmpty(), lastScan)
        calculated.copy(best = maxOf(bestRun, calculated.best))
    }

    fun progress(path: Pathway) = if (path == Pathway.BALANCE) run.best else count(path)
    fun unlockedTir(target: Int) = maxOf(run.best, legacyBalance) >= target

    fun goal(day: Long) = rules.keys.filter { it <= day }.maxOrNull()?.let { rules[it] } ?: PlayGoals()
    fun credited(path: Pathway, day: Long) = day in days[path.id].orEmpty()
    fun count(path: Pathway) = if (path == Pathway.SCENES) scenes.size else days[path.id].orEmpty().size
    fun earned(path: Pathway, rank: Int) = "${path.id}.$rank" in badges
    val stars: Int get() = badges.size * 3 + days.values.sumOf { it.size } + scenes.size
    fun withGoals(day: Long, goals: PlayGoals) = copy(rules = rules + (day to goals))

    private fun award(add: Map<Pathway, Set<Long>>): RewardBook {
        val updated = days.toMutableMap()
        val touched = mutableSetOf<Long>()
        for ((path, dates) in add) {
            val old = updated[path.id].orEmpty()
            val fresh = dates - old
            if (fresh.isNotEmpty()) {
                updated[path.id] = old + fresh
                touched += fresh
            }
        }
        for (day in touched) {
            val activities = listOf(Pathway.BALANCE, Pathway.JOURNAL, Pathway.TRAIL, Pathway.DREAM,
                Pathway.PLAY, Pathway.MAGIC, Pathway.FRIEND).count { day in updated[it.id].orEmpty() }
            if (activities >= 2) updated["duo"] = updated["duo"].orEmpty() + day
            if (activities >= 3) updated["trio"] = updated["trio"].orEmpty() + day
        }
        val next = copy(days = updated)
        val unlocked = badges.toMutableSet()
        for (path in Pathway.entries) {
            val total = next.progress(path)
            path.stages.filter { it <= total }.forEach { unlocked += "${path.id}.$it" }
        }
        return next.copy(badges = unlocked)
    }

    fun visit(date: Long) = award(mapOf(Pathway.VISIT to setOf(date)))
    fun touch(date: Long) = award(mapOf(Pathway.FRIEND to setOf(date)))
    fun watch(date: Long, clip: Clip): RewardBook {
        if (clip !in peacefulScenes) return this
        return copy(scenes = scenes + clip.name).award(
            if (clip == Clip.STAR) mapOf(Pathway.MAGIC to setOf(date)) else emptyMap()
        )
    }

    fun catchStar(date: Long, index: Int): RewardBook {
        require(index in 0..4)
        val mask = (if (starDay == date) starMask else 0) or (1 shl index)
        val next = copy(starDay = date, starMask = mask)
        return if (mask == 31) next.award(mapOf(Pathway.PLAY to setOf(date))) else next
    }

    fun collect(journal: Journal): RewardBook {
        val today = journal.today.toEpochDay()
        // A completed TIR day is credited the following morning, as in the daily card.
        val balanced = journal.tir.mapNotNull { (date, fraction) ->
            val day = date.toEpochDay() + 1
            day.takeIf { day <= today && fraction * 100 >= GAME_TIR_PERCENT }
        }.toSet()
        val walks = journal.steps.takeIf { trackSteps }.orEmpty().filter { (date, steps) -> steps >= goal(date.toEpochDay()).steps }
        val next = copy(lastScan = maxOf(lastScan, today)).award(mapOf(
            Pathway.BALANCE to balanced,
            Pathway.TRAIL to walks.keys.map(LocalDate::toEpochDay).toSet(),
            Pathway.JOURNAL to journal.meals.orEmpty().map(LocalDate::toEpochDay).toSet(),
            Pathway.DREAM to journal.sleep.takeIf { trackSleep }.orEmpty().map(LocalDate::toEpochDay).toSet()
        ))
        return next.copy(bestRun = next.run.best)
    }
}

internal object RewardFormat : Serializer<RewardBook> {
    override val defaultValue = RewardBook()

    override suspend fun writeTo(t: RewardBook, output: OutputStream) {
        Properties().apply {
            setProperty("version", "3")
            setProperty("stepsEnabled", t.trackSteps.toString())
            setProperty("sleepEnabled", t.trackSleep.toString())
            setProperty("bestRun", t.bestRun.toString())
            setProperty("legacyBalance", t.legacyBalance.toString())
            t.days.forEach { (key, dates) -> setProperty("days.$key", dates.joinToString(",")) }
            t.rules.forEach { (day, goal) -> setProperty("goal.$day", "${goal.steps}") }
            setProperty("scenes", t.scenes.joinToString(","))
            setProperty("badges", t.badges.joinToString(","))
            setProperty("sky", t.sky.toString())
            setProperty("pet", t.pet.toString())
            setProperty("aura", t.aura.toString())
            setProperty("starDay", t.starDay.toString())
            setProperty("starMask", t.starMask.toString())
            setProperty("lastScan", t.lastScan.toString())
        }.store(output, null)
    }

    override suspend fun readFrom(input: InputStream): RewardBook {
        val props = Properties().apply { load(input) }
        val version = props.getProperty("version")
        require(version == "1" || version == "2" || version == "3")
        fun items(key: String) = props.getProperty(key, "").split(",").filter(String::isNotEmpty)
        val dates = props.stringPropertyNames().filter { it.startsWith("days.") }
            .associate { it.removePrefix("days.") to items(it).map(String::toLong).toSet() }
        val goals = props.stringPropertyNames().filter { it.startsWith("goal.") }.associate {
            val steps = items(it).first().toInt()
            it.removePrefix("goal.").toLong() to PlayGoals(steps.coerceIn(500, 20000))
        }
        return RewardBook(goals, dates, items("scenes").toSet(), items("badges").toSet(),
            props.getProperty("sky").toInt().let { if (version != "3" && it == 0) 3 else it }, props.getProperty("pet").toInt(), props.getProperty("aura", "0").toInt(),
            props.getProperty("starDay").toLong(), props.getProperty("starMask").toInt(),
            props.getProperty("lastScan").toLong(),
            props.getProperty("bestRun", "0").toInt(),
            if (version == "1") dates[Pathway.BALANCE.id].orEmpty().size else props.getProperty("legacyBalance").toInt(),
            props.getProperty("stepsEnabled").toBoolean(), props.getProperty("sleepEnabled").toBoolean())
    }
}

// One app-private DataStore for every activity recreation. Never enters the AAPS settings pipeline.
internal object Rewards {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val current = MutableStateFlow<RewardBook?>(null)
    val book = current.asStateFlow()
    val failed = MutableStateFlow(false)
    private val writes = Channel<(RewardBook) -> RewardBook>(Channel.UNLIMITED)
    private lateinit var file: java.io.File
    private val store by lazy { DataStoreFactory.create(RewardFormat, scope = scope) { file } }

    @Synchronized fun open(context: Context) {
        if (!::file.isInitialized) file = context.applicationContext.noBackupFilesDir.resolve("glucifer-v1.game")
        if (current.value == null) change { it }
    }

    init {
        scope.launch {
            for (update in writes) {
                try {
                    current.value = store.updateData { update(it) }
                    failed.value = false
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    failed.value = true
                }
            }
        }
    }

    fun change(update: (RewardBook) -> RewardBook) {
        writes.trySend(update)
    }
}
