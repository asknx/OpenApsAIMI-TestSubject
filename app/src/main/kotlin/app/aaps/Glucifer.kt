package app.aaps

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.aaps.plugins.aps.openAPSAIMI.advisor.CoachTirSnapshot
import app.aaps.core.interfaces.notifications.AapsNotification
import app.aaps.core.interfaces.notifications.NotificationCategory
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.plugins.aps.openAPSAIMI.nightalarm.NightAlarmNotificationHelper
import androidx.compose.foundation.horizontalScroll
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.ui.compose.navigation.NavigationRequest
import app.aaps.plugins.aps.openAPSAIMI.ui.AimiOverviewCard
import app.aaps.ui.compose.overview.LocalOverviewCompanion
import app.aaps.ui.compose.overview.OverviewCompanion
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

internal const val GLUCIFER_ROUTE = "glucifer"

internal enum class Clip(val image: Int, val title: String, val frames: Int = 24, val ms: Long = 125) {
    INTRO(R.drawable.glucifer_intro, "Появление", 82, 80),
    SIT(R.drawable.glucifer_sit, "Посадка", 24, 70),
    HEART(R.drawable.glucifer_heart, "Сердечко", 32),
    IDLE(R.drawable.glucifer_idle, "Передышка"),
    STAR(R.drawable.glucifer_magic, "Магия"),
    ORACLE(R.drawable.glucifer_oracle, "Хрустальный шар", 72, 90),
    RELIC(R.drawable.glucifer_relic, "Живой сундук", 72, 90),
    BOOK(R.drawable.glucifer_book, "Гримуар"),
    SLEEP(R.drawable.glucifer_sleep, "Сон"),
    WALK(R.drawable.glucifer_walk, "Прогулка"),
    CUP(R.drawable.glucifer_cup, "Кубок"),
    TAP(R.drawable.glucifer_tap, "За рожки"),
    MAD(R.drawable.glucifer_mad, "Обида"),
    CAKE(R.drawable.glucifer_cake, "Тортик"),
    FLASK(R.drawable.glucifer_flask, "Зелье"),
    BELL(R.drawable.glucifer_bell, "Внимание"),
    SUPPORT(R.drawable.glucifer_support, "Поддержка")
}

// Only a visual event leaves this adapter. No amounts, commands or write handles enter the UI.
internal fun reactionFor(record: Any, now: Long): Clip? {
    val recent = (now - 120_000)..now
    return when (record) {
        is CA -> Clip.CAKE.takeIf {
            record.isValid && record.referenceId == null && record.version == 0 && record.amount > 0 &&
                record.dateCreated in recent && record.timestamp in recent
        }
        is BS -> Clip.FLASK.takeIf {
            record.isValid && record.referenceId == null && record.version == 0 && record.amount > 0 &&
                record.dateCreated in recent && record.timestamp in recent &&
                record.type == BS.Type.NORMAL && !record.isBasalInsulin
        }
        else -> null
    }
}

// A record may be saved while a different destination covers the overview.
// Keep only short-lived visual events in RAM. Never replay a treatment or dismiss an alarm.
@Composable
internal fun rememberMascotEvents(enabled: Boolean, progress: StateFlow<app.aaps.core.interfaces.pump.BolusProgressState?>, source: Flow<Clip>): Flow<Clip> {
    if (!enabled) return emptyFlow()
    val owner = LocalLifecycleOwner.current
    val queue = remember { Channel<Pair<Long, Clip>>(4, kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST) }
    LaunchedEffect(owner, source, progress) {
        val lifetime = this
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            source.collect { event ->
                lifetime.launch {
                    // Same visibility predicate as BolusProgressOverlay. Start the queue TTL after dismissal.
                    if (event == Clip.FLASK) awaitBolusDismissal(progress.map { it?.isSMB == false })
                    queue.trySend(android.os.SystemClock.elapsedRealtime() to event)
                }
            }
        }
    }
    return remember(queue) {
        queue.receiveAsFlow().mapNotNull { (time, event) ->
            event.takeIf { android.os.SystemClock.elapsedRealtime() - time < if (event == Clip.BELL) 10_000L else 60_000L }
        }
    }
}

internal suspend fun awaitBolusDismissal(visible: Flow<Boolean>) {
    visible.first { !it }
}

internal fun gluciferReactions(
    db: PersistenceLayer,
    notifications: StateFlow<List<AapsNotification>>,
    system: android.app.NotificationManager
): Flow<Clip> = merge(
    db.observeChanges(CA::class).mapNotNull { rows -> rows.firstNotNullOfOrNull { reactionFor(it, System.currentTimeMillis()) } },
    db.observeChanges(BS::class).mapNotNull { rows -> rows.firstNotNullOfOrNull { reactionFor(it, System.currentTimeMillis()) } },
    notifications.map { rows ->
        rows.filter { it.id == NotificationId.AIMI_HYPO_RISK || it.id == NotificationId.CARBS_REQUIRED ||
            it.id.category == NotificationCategory.PUMP && it.level == NotificationLevel.URGENT }
            .map { it.instanceKey }.toSet()
    }.distinctUntilChanged().filter { it.isNotEmpty() }.map { Clip.BELL },
    flow {
        val channels = setOf(NightAlarmNotificationHelper.CHANNEL_CRITICAL, NightAlarmNotificationHelper.CHANNEL_SOFT,
            NightAlarmNotificationHelper.CHANNEL_SILENT)
        while (true) {
            val active = system.activeNotifications.filter {
                it.id != NightAlarmNotificationHelper.NOTIFICATION_ID_TEST && it.notification.channelId in channels
            }
            emit(active.map { it.id }.toSet())
            delay(30_000)
        }
    }.flowOn(kotlinx.coroutines.Dispatchers.IO).catch { }.distinctUntilChanged().filter { it.isNotEmpty() }.map { Clip.BELL }
).catch { /* The visual companion can run without events. */ }

@Composable
private fun MiniSprite(reactions: Flow<Clip>) {
    val owner = LocalLifecycleOwner.current
    var clip by remember { mutableStateOf(Clip.HEART) }
    val frame = remember { mutableIntStateOf(10) }
    LaunchedEffect(owner, reactions) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            reactions.buffer(4).collect { event ->
                clip = event
                for (i in 0 until event.frames) {
                    frame.intValue = i
                    delay(event.ms)
                }
                clip = Clip.HEART
                frame.intValue = 10
            }
        }
    }
    Sprite(clip, { frame.intValue }, Modifier.fillMaxSize())
}

@Composable
internal fun GluciferOverview(
    enabled: Boolean,
    reactions: Flow<Clip>,
    onOpen: () -> Unit,
    onNavigate: (NavigationRequest) -> Unit,
    content: @Composable () -> Unit
) {
    if (!enabled) {
        content()
        return
    }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var introduced by rememberSaveable { mutableStateOf(false) }
    val companion = OverviewCompanion(
        open = onOpen,
        card = {
            val mini: @Composable () -> Unit = {
                Box(Modifier.fillMaxWidth().height(48.dp).clickable(onClickLabel = "Развернуть Глюцифера") {
                    expanded = true
                }, contentAlignment = Alignment.Center) {
                    MiniSprite(reactions)
                    Text("⌄", Modifier.align(Alignment.CenterEnd), color = MaterialTheme.colorScheme.primary)
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val inline = maxWidth >= 350.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    AimiOverviewCard(onNavigate = onNavigate, companionButton = if (expanded || !inline) null else mini)
                    if (!expanded && !inline) Box(Modifier.width(88.dp)) { mini() }
                }
            }
        },
        panel = if (!expanded) null else ({
            Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp).height(148.dp)) {
                Stage(if (introduced) Clip.HEART else Clip.INTRO, reactions, Modifier.fillMaxSize())
                LaunchedEffect(Unit) { introduced = true }
                TextButton(onClick = onOpen, modifier = Modifier.align(Alignment.TopStart)) {
                    Text("Глюцифер", color = Color.White)
                }
                TextButton(onClick = { expanded = false }, modifier = Modifier.align(Alignment.TopEnd)) {
                    Text("Свернуть", color = Color.White)
                }
            }
        })
    )
    CompositionLocalProvider(LocalOverviewCompanion provides companion, content = content)
}

private fun percentage(value: Double) = "${(value * 100).toInt()}%"

@Composable
private fun CoachCard(data: CoachTirSnapshot?) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("AI Coach · последние 7 суток", style = MaterialTheme.typography.labelLarge)
            if (data == null) {
                Text("Нет данных")
                return@Column
            }
            Text("В диапазоне  ${percentage(data.inRange)}", style = MaterialTheme.typography.headlineSmall)
            val zones = listOf(
                Triple("Очень низко", data.veryLow, Color(0xFFB71C1C)),
                Triple("Низко", data.low, Color(0xFFE53935)),
                Triple("В диапазоне", data.inRange, Color(0xFF43A047)),
                Triple("Высоко", data.high, Color(0xFFFB8C00)),
                Triple("Очень высоко", data.veryHigh, Color(0xFFD32F2F))
            )
            Row(Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(6.dp))) {
                zones.forEach { (_, fraction, color) ->
                    if (fraction > 0) Box(Modifier.weight(fraction.toFloat()).fillMaxHeight().background(color))
                }
            }
            zones.forEach { (name, fraction, color) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).background(color, RoundedCornerShape(3.dp)))
                    Text(name, Modifier.weight(1f).padding(start = 8.dp))
                    Text(percentage(fraction))
                }
            }
            HorizontalDivider()
            Text("TIR по дням", style = MaterialTheme.typography.titleSmall)
            data.daily.chunked(4).forEach { group ->
                Row {
                    group.forEach { (date, fraction) ->
                        Column(Modifier.weight(1f)) {
                            Text(date, style = MaterialTheme.typography.labelMedium)
                            Text(percentage(fraction))
                        }
                    }
                    if (group.size < 4) Spacer(Modifier.weight((4 - group.size).toFloat()))
                }
            }
        }
    }
}

@Composable
internal fun GluciferGallery(journal: Flow<Journal>, reactions: Flow<Clip>, back: () -> Unit) {
    val progress by journal.collectAsStateWithLifecycle(initialValue = null)
    val profile by Rewards.book.collectAsStateWithLifecycle()
    val failed by Rewards.failed.collectAsStateWithLifecycle()
    val book = profile ?: RewardBook()
    val date = progress?.today?.toEpochDay() ?: java.time.LocalDate.now().toEpochDay()
    val savedGoal = book.goal(date)
    var stepGoal by remember(date, savedGoal) { mutableIntStateOf(savedGoal.steps) }
    var selected by rememberSaveable { mutableStateOf(Clip.HEART) }
    var replay by remember { mutableIntStateOf(0) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val scroll = rememberScrollState()
    fun show(clip: Clip) {
        selected = clip
        replay++
    }
    LaunchedEffect(replay) { if (replay > 0) scroll.scrollTo(0) }
    val quests = progress?.quests(savedGoal.steps).orEmpty()
    val paths = Pathway.entries.filter { (it != Pathway.TRAIL || book.trackSteps) && (it != Pathway.DREAM || book.trackSleep) }
    val previews = remember { Channel<Clip>(capacity = 8) }
    val scenes = remember(reactions) { merge(reactions, previews.receiveAsFlow()) }
    var previous by remember { mutableStateOf<RewardBook?>(null) }
    LaunchedEffect(date, profile != null) {
        if (profile != null) Rewards.change { it.visit(date) }
    }
    LaunchedEffect(progress?.today) {
        if ((progress?.week?.inRange ?: 1.0) < .65) previews.trySend(Clip.SUPPORT)
    }
    LaunchedEffect(profile) {
        val old = previous
        previous = profile
        if (old != null && profile != null) {
            if (book.badges.size > old.badges.size) previews.trySend(Clip.RELIC)
            if (book.credited(Pathway.TRAIL, date) && !old.credited(Pathway.TRAIL, date)) previews.trySend(Clip.WALK)
            if (book.credited(Pathway.DREAM, date) && !old.credited(Pathway.DREAM, date)) previews.trySend(Clip.SLEEP)
        }
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().verticalScroll(scroll).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = back) { Text("‹  На главную") }
                Text("Глюцифер", style = MaterialTheme.typography.headlineSmall)
            }
            if (tab != 2) key(replay) { Stage(selected, scenes, Modifier.fillMaxWidth().height(204.dp)) }
            if (failed) {
                Text("Не удалось открыть или сохранить коллекцию.", color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { Rewards.change { it } }) { Text("Повторить") }
            }
            if (profile == null) {
                if (!failed) LinearProgressIndicator(Modifier.fillMaxWidth())
                return@Column
            }
            val level = book.stars / 30 + 1
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Уровень $level", style = MaterialTheme.typography.titleMedium)
                Text("★ ${book.stars}    ✦ ${paths.sumOf { p -> p.stages.count { book.earned(p, it) } }} / ${paths.sumOf { it.stages.size }}")
            }
            LinearProgressIndicator(progress = { book.stars % 30 / 30f }, modifier = Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Сегодня", "Достижения", "Примерочная", "AI Coach", "Сцены").forEachIndexed { index, name ->
                    FilterChip(tab == index, onClick = { tab = index; if (index == 3) show(Clip.ORACLE) }, label = { Text(name) })
                }
            }
            when (tab) {
                0 -> {
                    val mask = if (book.starDay == date) book.starMask else 0
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp)) {
                            Text(if (mask == 31) "Созвездие собрано!" else "Собери пять звёзд", style = MaterialTheme.typography.titleMedium)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                                repeat(5) { n ->
                                    val caught = mask and (1 shl n) != 0
                                    TextButton(enabled = !caught, onClick = {
                                        Rewards.change { it.catchStar(date, n) }
                                        previews.trySend(if (mask.countOneBits() == 4) Clip.CUP else Clip.STAR)
                                    }, modifier = Modifier.weight(1f).padding(top = ((date + n * 3) % 5 * 5).toInt().dp),
                                        contentPadding = PaddingValues(0.dp)) {
                                        Text(if (caught) "★" else "☆", color = if (caught) Color(0xFFFFB740) else MaterialTheme.colorScheme.primary,
                                            style = MaterialTheme.typography.headlineMedium)
                                    }
                                }
                            }
                            Text("Потрогай рожки или открой фокус в сценах. Каждый день можно собрать новое созвездие.",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text("Ежедневные задания", style = MaterialTheme.typography.titleLarge)
                    if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    quests.forEachIndexed { index, quest ->
                        if (Pathway.entries[index] !in paths) return@forEachIndexed
                        val credited = book.credited(Pathway.entries[index], date)
                        Card(onClick = { show(quest.clip) }, modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(quest.title, style = MaterialTheme.typography.titleMedium)
                                    Text(quest.detail, style = MaterialTheme.typography.bodySmall)
                                }
                                Text(when {
                                    credited -> "✓ Готово"
                                    quest.done == null -> "Нет данных"
                                    else -> "○"
                                }, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                    Text("Серия TIR · ${book.run.current}  /  Рекорд · ${book.run.best}", style = MaterialTheme.typography.titleMedium)
                    Text("На вчера осталось пропусков: ${book.run.remaining} из $MONTHLY_PASSES. " +
                        "День ниже $GAME_TIR_PERCENT% или без данных тратит пропуск и не увеличивает серию. " +
                        "Когда запас исчерпан, следующий пропуск прерывает серию. Первого числа запас обновляется.",
                        style = MaterialTheme.typography.bodySmall)
                    Text("Health · дополнительные задания", style = MaterialTheme.typography.titleMedium)
                    Text("При отключении данные не читаются, награды сохраняются.", style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Шаги", Modifier.weight(1f))
                        Switch(book.trackSteps, { on -> Rewards.change { it.copy(trackSteps = on) } })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Сон", Modifier.weight(1f))
                        Switch(book.trackSleep, { on -> Rewards.change { it.copy(trackSleep = on) } })
                    }
                    if (book.trackSteps) Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp)) {
                            Text("Цель шагов · $stepGoal", style = MaterialTheme.typography.titleMedium)
                            Slider(stepGoal.toFloat(), { stepGoal = (it / 500).roundToInt() * 500 },
                                valueRange = 500f..20000f, steps = 38,
                                onValueChangeFinished = {
                                    val goal = PlayGoals(stepGoal)
                                    val snapshot = progress
                                    Rewards.change { old ->
                                        val next = old.withGoals(date, goal)
                                        if (snapshot == null) next else next.collect(snapshot)
                                    }
                                })
                            Text("Сохраняется на устройстве. Действует с сегодняшнего дня.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                1 -> {
                    Text("Коллекция", style = MaterialTheme.typography.titleLarge)
                    Text("Каждая отметка даёт звезду, новый значок — ещё три. Только для TIR важна серия. Открытые значки остаются с тобой.")
                    paths.forEach { path ->
                        val total = book.progress(path)
                        var expanded by rememberSaveable(path.id) { mutableStateOf(false) }
                        Card(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row {
                                    Text(path.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                    Text("✦ ${path.stages.count { book.earned(path, it) }} / ${path.stages.size}")
                                }
                                Text("${path.hint} · $total")
                                val next = path.stages.firstOrNull { !book.earned(path, it) }
                                if (next != null) {
                                    LinearProgressIndicator(progress = { (total.toFloat() / next).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                                    Text(if (path == Pathway.BALANCE) "Текущая серия · ${book.run.current} / $next" else "До следующего значка — ${next-total}", style = MaterialTheme.typography.bodySmall)
                                } else Text("Все значки открыты")
                                if (expanded) path.stages.chunked(5).forEach { group ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                        group.forEach { rank ->
                                            val earned = book.earned(path, rank)
                                            Surface(onClick = { show(Clip.RELIC) }, enabled = earned, modifier = Modifier.weight(1f),
                                                shape = RoundedCornerShape(10.dp),
                                                color = if (earned) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface) {
                                                Column(Modifier.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                                    Text(if (earned) "★" else "☆")
                                                    Text("$rank", style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                2 -> Atelier(book)
                3 -> CoachCard(progress?.week)
                else -> {
                    Text("Сцены · ${book.scenes.size} / ${peacefulScenes.size} для значка", style = MaterialTheme.typography.titleMedium)
                    Clip.entries.filter { it != Clip.SIT }.chunked(2).forEach { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            pair.forEach { clip ->
                                FilterChip(selected == clip, onClick = {
                                    Rewards.change { it.watch(date, clip) }
                                    show(clip)
                                }, label = { Text((if (clip.name in book.scenes) "✓ " else "") + clip.title) }, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Stage(initial: Clip, reactions: Flow<Clip>, modifier: Modifier) {
    val owner = LocalLifecycleOwner.current
    val book by Rewards.book.collectAsStateWithLifecycle()
    val requests = remember { Channel<Clip>(capacity = 4) }
    var clip by remember { mutableStateOf(initial) }
    val frame = remember { mutableIntStateOf(0) }
    var lastTap by remember { mutableLongStateOf(-5000L) }
    LaunchedEffect(owner, reactions) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch { reactions.collect { requests.trySend(it) } }
            var pending: Clip? = null
            suspend fun play(next: Clip, reverse: Boolean = false) {
                clip = next
                for (i in 0 until next.frames) {
                    frame.intValue = if (reverse) next.frames - 1 - i else i
                    delay(if (next == Clip.INTRO && (i == 18 || i == 46 || i == 81)) 320 else next.ms)
                    if (next == Clip.HEART) {
                        pending = requests.tryReceive().getOrNull()
                        if (pending != null) break
                    }
                }
            }
            var seated = clip == Clip.HEART || clip == Clip.SLEEP || clip == Clip.SUPPORT
            var next = if (clip == Clip.SIT) Clip.HEART else clip
            var rests = 0
            val idleScenes = listOf(Clip.SLEEP, Clip.BOOK, Clip.STAR, Clip.IDLE, Clip.WALK)
            while (true) {
                val sit = next == Clip.HEART || next == Clip.SLEEP || next == Clip.SUPPORT
                if (next != Clip.INTRO && seated != sit) play(Clip.SIT, reverse = seated)
                play(next)
                seated = sit
                val requested = pending ?: requests.tryReceive().getOrNull()
                next = when {
                    requested != null -> requested
                    next == Clip.HEART && ++rests % 4 == 0 -> idleScenes[(rests / 4 - 1) % idleScenes.size]
                    else -> Clip.HEART
                }
                pending = null
            }
        }
    }
    Scenery(book, clip, modifier.clickable(onClickLabel = "Потрогать рожки") {
        val now = android.os.SystemClock.elapsedRealtime()
        requests.trySend(if (now - lastTap < 1200) Clip.MAD else Clip.TAP)
        lastTap = now
        val date = java.time.LocalDate.now().toEpochDay()
        if (book != null) Rewards.change { it.touch(date) }
    }) { frame.intValue }
}

@Composable
private fun Scenery(book: RewardBook?, clip: Clip, modifier: Modifier, frame: () -> Int) {
    val palette = palettes.getOrElse(book?.sky ?: 3) { palettes[3] }
    Box(modifier.clip(RoundedCornerShape(18.dp)).background(Brush.verticalGradient(palette.map { Color(it) }))) {
        Canvas(Modifier.fillMaxSize()) {
            val p = size.width / 240
            fun block(x: Int, y: Int, w: Int, h: Int, color: Long) =
                drawRect(Color(color), Offset(x*p, size.height-y*p), Size(w*p,h*p))
            for (i in 0..53) block(i*71%240, 24+i*31%105, 1, 1, 0xFFEAC0FA)
            drawCircle(Color(0xFFFFE3FA), 9*p, Offset(38*p, size.height*.48f))
            drawCircle(Color(0xFF39224E), 8*p, Offset(42*p, size.height*.48f-3*p))
            for (i in 0..24) {
                val h = 12 + i*37%17
                block(i*10, h, 11, h, 0xFF21162F)
                for (k in 1..4) if ((k+i)%3 != 0) block(i*10+3, h-k*4, 2, 2, 0xFF975399)
            }
            block(0, 9, 240, 9, 0xFF161222)
        }
        Actors(book, clip, frame)
    }
}

@Composable
private fun Actors(book: RewardBook?, clip: Clip, frame: () -> Int) {
    Enchantment(book, clip == Clip.RELIC, frame)
    if (book?.pet == 7) Sprite(clip, { frame() % 24 }, Modifier.fillMaxSize(), true)
    Sprite(clip, frame, Modifier.fillMaxSize())
}

@Composable
private fun Sprite(clip: Clip, frame: () -> Int, modifier: Modifier, pet: Boolean = false) {
    val bitmap = ImageBitmap.imageResource(if (pet) R.drawable.glucifer_cthulhu else clip.image)
    val width = if (pet || clip == Clip.STAR || clip == Clip.ORACLE || clip == Clip.RELIC) 240 else 160
    Canvas(modifier) {
        val i = frame().coerceIn(0, if (pet) 23 else clip.frames - 1)
        val scale = minOf(size.width / width, size.height / 128)
        val w = (width * scale).toInt()
        val h = (128 * scale).toInt()
        if (w > 0 && h > 0) drawImage(
            bitmap, IntOffset(i % 8 * width, i / 8 * 128), IntSize(width, 128),
            IntOffset((size.width.toInt() - w) / 2, (size.height.toInt() - h) / 2),
            IntSize(w, h), filterQuality = FilterQuality.None
        )
    }
}

@Composable
private fun Atelier(book: RewardBook) {
    var sky by rememberSaveable { mutableIntStateOf(book.sky) }
    var pet by rememberSaveable { mutableIntStateOf(book.pet) }
    var aura by rememberSaveable { mutableIntStateOf(book.aura) }
    var action by rememberSaveable { mutableStateOf(Clip.STAR) }
    var paused by rememberSaveable { mutableStateOf(false) }
    val frame = remember(action) { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(action, paused, owner) {
        if (!paused) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(action.ms)
                frame.intValue = (frame.intValue + 1) % action.frames
            }
        }
    }
    val outfit = remember(book, sky, pet, aura) { book.copy(sky = sky, pet = pet, aura = aura) }
    Scenery(outfit, action, Modifier.fillMaxWidth().aspectRatio(1.875f)) { frame.intValue }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { paused = !paused }) { Text(if (paused) "Продолжить" else "Пауза") }
        TextButton(onClick = { paused = true; frame.intValue = (frame.intValue + 1) % action.frames }) { Text("Кадр +1") }
        if (paused) Text("${frame.intValue + 1} / ${action.frames}")
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(0, 5, 6, 4, 2, 1, 3, 7).forEach { id ->
            FilterChip(selected = pet == id, onClick = {
                pet = id
                sky = listOf(0,2,1,0,3,4,5,3)[id]
                aura = listOf(0,3,1,2,2,3,4,0)[id]
                action = listOf(Clip.HEART, Clip.HEART, Clip.WALK, Clip.TAP, Clip.BOOK, Clip.STAR, Clip.CUP, Clip.ORACLE)[id]
                paused = false
            }, label = { Text(if (id == 0) "Без украшений" else pets[id].name) })
        }
    }
    val options = listOf(skies, pets, auras, Clip.entries.map { Prize(it.title) })
    val chosen = listOf(sky, pet, aura, action.ordinal)
    options.forEachIndexed { index, items ->
        var open by remember { mutableStateOf(false) }
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                Text(listOf("Небо", "Спутник", "Эффект", "Сцена")[index], Modifier.weight(1f))
                Text(items[chosen[index]].name + "  ▾")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                items.forEachIndexed { i, item ->
                    DropdownMenuItem(text = { Text(item.name + when {
                        item.available(book) -> ""
                        item.tirDays > 0 -> " · серия TIR ${item.tirDays}"
                        else -> " · ★ ${item.stars}"
                    }) }, onClick = {
                        when (index) {
                            0 -> sky = i
                            1 -> pet = i
                            2 -> aura = i
                            else -> action = Clip.entries[i]
                        }
                        open = false
                        paused = false
                    })
                }
            }
        }
    }
    val allowed = skies[sky].available(book) && pets[pet].available(book) && auras[aura].available(book)
    Button(enabled = allowed, onClick = { Rewards.change { it.copy(sky = sky, pet = pet, aura = aura) } },
        modifier = Modifier.fillMaxWidth()) {
        Text(if (!allowed) "Только примерка" else if (book == outfit) "Образ сохранён" else "Сохранить образ")
    }
    TextButton(onClick = { sky = book.sky; pet = book.pet; aura = book.aura }) { Text("Вернуть сохранённый образ") }
    Text("★ ${book.stars} · Серия TIR ${book.run.current} · Рекорд ${book.run.best}")
}
