package app.aaps.plugins.aps.openAPSAIMI.nightalarm

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventMuteAllAlarms
import app.aaps.core.interfaces.rx.events.EventNewBG
import app.aaps.core.interfaces.rx.events.EventPumpStatusChanged
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.R
import app.aaps.plugins.aps.nightalarm.AlarmLevel
import app.aaps.plugins.aps.nightalarm.DeliveryHealthSnapshot
import app.aaps.plugins.aps.nightalarm.DeliveryHealthTracker
import app.aaps.plugins.aps.nightalarm.EventDeliveryAttempt
import app.aaps.plugins.aps.nightalarm.NightAlarmConfig
import app.aaps.plugins.aps.nightalarm.NightAlarmDecision
import app.aaps.plugins.aps.nightalarm.NightAlarmEvaluationInput
import app.aaps.plugins.aps.nightalarm.NightAlarmPolicy
import app.aaps.plugins.aps.nightalarm.NightAlarmReason
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiNightAlarmKeys
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale

data class NightAlarmRuntimeState(
    val running: Boolean = false,
    val testPlaying: Boolean = false,
    val activeLevel: AlarmLevel = AlarmLevel.NONE,
    val reasons: List<NightAlarmReason> = emptyList(),
    val isAcked: Boolean = false,
    val snoozedUntilMs: Long? = null,
    val consecutiveFailures: Int = 0,
    val minutesSinceLastResponse: Double? = null,
    val reservoirUnits: Double? = null,
    val reservoirInitialized: Boolean = false,
    val reservoirAgeMinutes: Double? = null,
    val estimatedReservoirHoursLeft: Double? = null,
    val lastRoutedDevice: String = "idle",
    val lastEvaluatedMs: Long = 0L
)

/**
 * Orchestrates software-level Night Alarm Policy & Escalation Engine:
 * - Listens to [EventDeliveryAttempt] from `LoopPlugin` (SMB + TBR + partial delivery blind spot).
 * - Listens to [EventPumpStatusChanged] for disconnect/timeout tracking (phone wall-clock time).
 * - Re-evaluates periodically every 60s and on every [EventNewBG].
 * - Drives [NightAlarmNotificationHelper] and [SpeakerAlarmPlayer] without touching `:pump:apex`.
 */
@SingleIn(AppScope::class)
class NightAlarmEngine @Inject constructor(
    private val context: Context,
    private val rxBus: RxBus,
    private val preferences: Preferences,
    private val activePlugin: ActivePlugin,
    private val profileFunction: ProfileFunction,
    private val glucoseStatusProvider: () -> GlucoseStatusProvider,
    private val speakerPlayer: SpeakerAlarmPlayer,
    private val notificationHelper: NightAlarmNotificationHelper,
    private val aapsLogger: AAPSLogger
) {
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tracker = DeliveryHealthTracker()
    private val policy = NightAlarmPolicy()

    private val _state = MutableStateFlow(NightAlarmRuntimeState())
    val state: StateFlow<NightAlarmRuntimeState> = _state.asStateFlow()

    private var lastEvaluationOrder = 0L
    private val evaluationOrder = java.util.concurrent.atomic.AtomicLong()
    private var generation = 0L
    private var running = false
    private var jobs = mutableListOf<Job>()
    private var receiverRegistered = false

    private val actionReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                NightAlarmNotificationHelper.ACTION_ACK -> acknowledgeNow()
                NightAlarmNotificationHelper.ACTION_SNOOZE -> snoozeNow()
                NightAlarmNotificationHelper.ACTION_STOP_TEST -> stopTestAlarm()
            }
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun start() {
        synchronized(lock) {
            if (running) return
            running = true
            tracker.ensureStarted(System.currentTimeMillis())
        }

        registerActionReceiver()

        jobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            rxBus.toFlow(EventDeliveryAttempt::class).collect { event ->
                synchronized(lock) {
                    tracker.recordDeliveryAttempt(event)
                }
                evaluateSuspend()
            }
        }

        jobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            rxBus.toFlow(EventPumpStatusChanged::class).collect { event ->
                val now = System.currentTimeMillis()
                synchronized(lock) {
                    when (event.status) {
                        EventPumpStatusChanged.Status.CONNECTED,
                        EventPumpStatusChanged.Status.HANDSHAKING,
                        EventPumpStatusChanged.Status.PERFORMING -> {
                            tracker.recordPumpConnected(now)
                            sampleReservoirLocked(now, connected = true)
                        }
                        EventPumpStatusChanged.Status.DISCONNECTED -> {
                            tracker.recordPumpDisconnected(now, event.error)
                        }
                        else -> Unit
                    }
                }
                evaluateSuspend()
            }
        }

        jobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            rxBus.toFlow(EventNewBG::class).collect {
                evaluateSuspend()
            }
        }

        jobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            rxBus.toFlow(EventMuteAllAlarms::class).collect {
                val shouldAck = synchronized(lock) {
                    (_state.value.activeLevel == AlarmLevel.CRITICAL_SIREN && !_state.value.isAcked) ||
                        (speakerPlayer.isPlaying() && !speakerPlayer.isTestPlaying())
                }
                if (shouldAck) acknowledgeNow()
                if (speakerPlayer.isTestPlaying()) stopTestAlarm()
            }
        }

        jobs += scope.launch {
            while (isActive) {
                evaluateSuspend()
                delay(EVALUATION_INTERVAL_MS)
            }
        }

        aapsLogger.info(LTag.NOTIFICATION, "NightAlarmEngine started")
    }

    fun stop() {
        synchronized(lock) {
            if (!running) return
            running = false
            generation++
        }
        jobs.forEach { it.cancel() }
        jobs.clear()
        unregisterActionReceiver()
        speakerPlayer.stop()
        notificationHelper.cancelAll()
        _state.value = NightAlarmRuntimeState(running = false)
        aapsLogger.info(LTag.NOTIFICATION, "NightAlarmEngine stopped")
    }

    fun evaluateNow() {
        val token = synchronized(lock) { generation }
        scope.launch { evaluateSuspend(token) }
    }

    private suspend fun evaluateSuspend(token: Long = synchronized(lock) { generation }) {
        val order = evaluationOrder.incrementAndGet()
        val now = System.currentTimeMillis()
        val config = AimiNightAlarmKeys.loadConfig(preferences)
        val pump = try { activePlugin.activePump } catch (_: Exception) { null }
        val connected = try { pump?.isConnected() == true } catch (_: Exception) { false }
        val hourlyBasal = estimateHourlyBasalUnits()
        val gs = try { glucoseStatusProvider().glucoseStatusData } catch (_: Exception) { null }

        val snapshot: DeliveryHealthSnapshot
        val decision: NightAlarmDecision
        synchronized(lock) {
            if (!running || token != generation || order < lastEvaluationOrder) return
            lastEvaluationOrder = order
            sampleReservoirLocked(now, connected = connected)
            snapshot = tracker.snapshot(now)

            val cal = Calendar.getInstance().apply { timeInMillis = now }
            val minuteOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)

            decision = policy.evaluate(
                config = config,
                input = NightAlarmEvaluationInput(
                    nowMs = now,
                    localMinuteOfDay = minuteOfDay,
                    health = snapshot,
                    bgMgdl = gs?.glucose,
                    delta5mMgdl = gs?.delta,
                    bgTimestampMs = gs?.date?.takeIf { it > 0L },
                    expectedHourlyInsulinUnits = hourlyBasal
                )
            )
            applyDecisionLocked(now, config, decision, snapshot)
            publishState(now, decision, snapshot)
        }
    }

    fun acknowledgeNow() {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            policy.acknowledge(now)
            speakerPlayer.stop()
            notificationHelper.cancelCritical()
        }
        aapsLogger.info(LTag.NOTIFICATION, "NightAlarmEngine: user ACK received")
        evaluateNow()
    }

    fun snoozeNow() {
        val now = System.currentTimeMillis()
        val config = AimiNightAlarmKeys.loadConfig(preferences)
        synchronized(lock) {
            policy.snooze(now, config)
            speakerPlayer.stop()
            notificationHelper.cancelCritical()
        }
        aapsLogger.info(LTag.NOTIFICATION, "NightAlarmEngine: snoozed for ${config.snoozeDurationMinutes} min")
        evaluateNow()
    }

    fun testAlarm(durationMs: Long = SpeakerAlarmPlayer.DEFAULT_TEST_DURATION_MS) {
        val config = AimiNightAlarmKeys.loadConfig(preferences)
        notificationHelper.showTestNotification()
        speakerPlayer.startTest(config, durationMs) {
            notificationHelper.cancelTest()
            _state.value = _state.value.copy(
                testPlaying = false,
                lastRoutedDevice = speakerPlayer.lastRoutedDevice()
            )
        }
        _state.value = _state.value.copy(
            testPlaying = true,
            lastRoutedDevice = speakerPlayer.lastRoutedDevice()
        )
    }

    fun stopTestAlarm() {
        speakerPlayer.stopTest()
        notificationHelper.cancelTest()
        _state.value = _state.value.copy(
            testPlaying = false,
            lastRoutedDevice = speakerPlayer.lastRoutedDevice()
        )
    }

    private fun sampleReservoirLocked(nowMs: Long, connected: Boolean) {
        val units = try {
            activePlugin.activePump.reservoirLevel.value.cU
        } catch (_: Exception) {
            return
        }
        tracker.recordReservoirReading(
            units = units,
            nowMs = nowMs,
            fromFreshConnectedPump = connected
        )
    }

    private suspend fun estimateHourlyBasalUnits(): Double? {
        return try {
            val profile = profileFunction.getProfile() ?: return null
            val totalBasal24h = (0 until 24).sumOf { hour -> profile.getBasalTimeFromMidnight(hour * 3600) }
            val avg = totalBasal24h / 24.0
            if (avg > 0.0) avg else profile.getBasal().takeIf { it > 0.0 }
        } catch (_: Exception) {
            null
        }
    }

    private fun applyDecisionLocked(
        nowMs: Long,
        config: NightAlarmConfig,
        decision: NightAlarmDecision,
        snapshot: DeliveryHealthSnapshot
    ) {
        when (decision.level) {
            AlarmLevel.NONE -> {
                speakerPlayer.stopReal()
                notificationHelper.cancelCritical()
                notificationHelper.cancelSoft()
            }
            AlarmLevel.SOFT_PUSH -> {
                speakerPlayer.stopReal()
                notificationHelper.cancelCritical()
                notificationHelper.showSoftNotification(
                    title = context.getString(R.string.night_alarm_soft_title),
                    body = formatReasonBody(decision, snapshot)
                )
            }
            AlarmLevel.CRITICAL_SIREN -> {
                notificationHelper.cancelSoft()
                if (decision.shouldRingNow) {
                    val token = generation
                    notificationHelper.showCriticalNotification(
                        title = context.getString(R.string.night_alarm_critical_title),
                        body = formatReasonBody(decision, snapshot)
                    )
                    speakerPlayer.start(config) {
                        synchronized(lock) {
                            if (running && generation == token) policy.markRang(System.currentTimeMillis())
                        }
                    }
                } else if (decision.isAcked || decision.snoozedUntilMs != null) {
                    speakerPlayer.stopReal()
                    notificationHelper.cancelCritical()
                }
            }
        }
    }

    private fun formatReasonBody(decision: NightAlarmDecision, snapshot: DeliveryHealthSnapshot): String {
        val parts = mutableListOf<String>()
        decision.allReasons.forEach { reason ->
            val label = when (reason) {
                NightAlarmReason.CONSECUTIVE_DELIVERY_FAILURES ->
                    context.getString(R.string.night_alarm_reason_failures, snapshot.consecutiveFailures)
                NightAlarmReason.PARTIAL_DELIVERY ->
                    context.getString(R.string.night_alarm_reason_partial, snapshot.lastFailureReason)
                NightAlarmReason.PUMP_TIMEOUT ->
                    context.getString(R.string.night_alarm_reason_timeout, (snapshot.minutesSinceLastResponse ?: 0.0).toInt())
                NightAlarmReason.RESERVOIR_BELOW_FLOOR ->
                    context.getString(R.string.night_alarm_reason_res_floor, formatDouble(snapshot.reservoirUnits ?: 0.0))
                NightAlarmReason.RESERVOIR_LOW_FORECAST ->
                    context.getString(
                        R.string.night_alarm_reason_res_forecast,
                        formatDouble(snapshot.reservoirUnits ?: 0.0),
                        formatDouble(decision.requiredReservoirUnits ?: 0.0)
                    )
                NightAlarmReason.STALE_CGM_WITH_FAULT ->
                    context.getString(R.string.night_alarm_reason_stale_cgm, (decision.cgmAgeMinutes ?: 0.0).toInt())
                NightAlarmReason.BG_HIGH_RISING ->
                    context.getString(R.string.night_alarm_reason_bg_rising)
                NightAlarmReason.BG_ABOVE_CEILING ->
                    context.getString(R.string.night_alarm_reason_bg_ceiling)
            }
            parts += label
        }
        return parts.joinToString("\n")
    }

    private fun formatDouble(v: Double): String = String.format(Locale.US, "%.1f", v)

    private fun publishState(nowMs: Long, decision: NightAlarmDecision, snapshot: DeliveryHealthSnapshot) {
        _state.value = NightAlarmRuntimeState(
            running = running,
            testPlaying = speakerPlayer.isTestPlaying(),
            activeLevel = decision.level,
            reasons = decision.allReasons,
            isAcked = decision.isAcked,
            snoozedUntilMs = decision.snoozedUntilMs,
            consecutiveFailures = snapshot.consecutiveFailures,
            minutesSinceLastResponse = snapshot.minutesSinceLastResponse,
            reservoirUnits = snapshot.reservoirUnits,
            reservoirInitialized = snapshot.reservoirInitialized,
            reservoirAgeMinutes = snapshot.reservoirAgeMinutes,
            estimatedReservoirHoursLeft = decision.estimatedReservoirHoursLeft,
            lastRoutedDevice = speakerPlayer.lastRoutedDevice(),
            lastEvaluatedMs = nowMs
        )
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerActionReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(NightAlarmNotificationHelper.ACTION_ACK)
            addAction(NightAlarmNotificationHelper.ACTION_SNOOZE)
            addAction(NightAlarmNotificationHelper.ACTION_STOP_TEST)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(actionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(actionReceiver, filter)
        }
        receiverRegistered = true
    }

    private fun unregisterActionReceiver() {
        if (!receiverRegistered) return
        try {
            context.unregisterReceiver(actionReceiver)
        } catch (_: Exception) {
        }
        receiverRegistered = false
    }

    companion object {
        private const val EVALUATION_INTERVAL_MS = 60_000L
    }
}
