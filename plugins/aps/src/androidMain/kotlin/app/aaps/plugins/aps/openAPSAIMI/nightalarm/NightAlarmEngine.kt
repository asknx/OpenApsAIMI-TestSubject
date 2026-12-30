package app.aaps.plugins.aps.openAPSAIMI.nightalarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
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
import app.aaps.plugins.aps.nightalarm.AlarmDeliveryMode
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
    val deliveryMode: AlarmDeliveryMode = AlarmDeliveryMode.NONE,
    val sirenWindowActive: Boolean = false,
    val reasons: List<NightAlarmReason> = emptyList(),
    val isAcked: Boolean = false,
    val isMuted: Boolean = false,
    val snoozedUntilMs: Long? = null,
    val mutedUntilMs: Long? = null,
    val consecutiveFailures: Int = 0,
    val minutesSinceLastResponse: Double? = null,
    val reservoirUnits: Double? = null,
    val reservoirInitialized: Boolean = false,
    val reservoirAgeMinutes: Double? = null,
    val estimatedReservoirHoursLeft: Double? = null,
    val lastRoutedDevice: String = "idle",
    val lastEvaluatedMs: Long = 0L
)

private data class NotificationSignature(
    val deliveryMode: AlarmDeliveryMode,
    val level: AlarmLevel,
    val reasons: List<NightAlarmReason>,
    val isMuted: Boolean,
    val body: String
)

/**
 * Orchestrates software-level AIMI Backup Alerts (formerly Night Alarm Policy & Escalation Engine):
 * - Listens to [EventDeliveryAttempt] from `LoopPlugin` (SMB + TBR + partial delivery blind spot).
 * - Listens to [EventPumpStatusChanged] for disconnect/timeout tracking (phone wall-clock time).
 * - Re-evaluates periodically every 60s, on every [EventNewBG], on time/timezone changes, and on settings save.
 * - Evaluates detection 24/7 when enabled; routes audio via [SpeakerAlarmPlayer] only inside the
 *   siren window (or when `ignoreWindow24x7` is enabled) and posts strictly silent local notifications
 *   outside the window without touching `:pump:apex` or standard app alarm channels.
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

    internal var clockMs: () -> Long = { System.currentTimeMillis() }
    internal var localMinuteOfDayProvider: (Long) -> Int = { now ->
        Calendar.getInstance().apply { timeInMillis = now }.let {
            it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE)
        }
    }

    private val _state = MutableStateFlow(NightAlarmRuntimeState())
    val state: StateFlow<NightAlarmRuntimeState> = _state.asStateFlow()

    private var lastEvaluationOrder = 0L
    private val evaluationOrder = java.util.concurrent.atomic.AtomicLong()
    private var generation = 0L
    private var running = false
    private var jobs = mutableListOf<Job>()
    private var receiverRegistered = false
    private var timeReceiverRegistered = false
    private var lastPostedNotifSignature: NotificationSignature? = null

    private val actionReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                NightAlarmNotificationHelper.ACTION_ACK -> acknowledgeNow()
                NightAlarmNotificationHelper.ACTION_SNOOZE -> snoozeNow()
                NightAlarmNotificationHelper.ACTION_STOP_TEST -> stopTestAlarm()
            }
        }
    }

    private val timeChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                Intent.ACTION_DATE_CHANGED -> evaluateNow()
            }
        }
    }

    fun start() {
        synchronized(lock) {
            if (running) return
            running = true
            generation++
            lastEvaluationOrder = 0L
            lastPostedNotifSignature = null
            tracker.ensureStarted(clockMs())
        }

        registerActionReceiver()
        registerTimeChangeReceiver()

        jobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            rxBus.toFlow(EventDeliveryAttempt::class).collect { event ->
                handleDeliveryAttempt(event)
                evaluateSuspend()
            }
        }

        jobs += scope.launch(start = CoroutineStart.UNDISPATCHED) {
            rxBus.toFlow(EventPumpStatusChanged::class).collect { event ->
                handlePumpStatus(event.status, event.error, clockMs())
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
                handleMuteAllAlarms(clockMs())
                evaluateSuspend()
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
            lastPostedNotifSignature = null
        }
        jobs.forEach { it.cancel() }
        jobs.clear()
        unregisterActionReceiver()
        unregisterTimeChangeReceiver()
        speakerPlayer.stop()
        notificationHelper.cancelAll()
        _state.value = NightAlarmRuntimeState(running = false)
        aapsLogger.info(LTag.NOTIFICATION, "NightAlarmEngine stopped")
    }

    fun evaluateNow() {
        val token = synchronized(lock) { generation }
        scope.launch { evaluateSuspend(token) }
    }

    internal suspend fun evaluateOnce() {
        evaluateSuspend()
    }

    internal fun handleDeliveryAttempt(event: EventDeliveryAttempt) {
        synchronized(lock) {
            tracker.recordDeliveryAttempt(event)
        }
    }

    internal fun handlePumpStatus(
        status: EventPumpStatusChanged.Status,
        error: String,
        nowMs: Long
    ) {
        synchronized(lock) {
            when (status) {
                EventPumpStatusChanged.Status.CONNECTED,
                EventPumpStatusChanged.Status.HANDSHAKING,
                EventPumpStatusChanged.Status.PERFORMING -> {
                    tracker.recordPumpConnected(nowMs)
                    sampleReservoirLocked(nowMs, connected = true)
                }
                EventPumpStatusChanged.Status.DISCONNECTED -> {
                    tracker.recordPumpDisconnected(nowMs, error)
                }
                else -> Unit
            }
        }
    }

    /**
     * Handles global Mute (`EventMuteAllAlarms`) as temporary silence — NEVER as explicit ACK.
     */
    internal fun handleMuteAllAlarms(nowMs: Long) {
        val config = AimiNightAlarmKeys.loadConfig(preferences)
        var shouldStopTest = false
        synchronized(lock) {
            val activeUnacked = _state.value.activeLevel != AlarmLevel.NONE && !_state.value.isAcked
            val realPlaying = speakerPlayer.isPlaying() && !speakerPlayer.isTestPlaying()
            if (activeUnacked || realPlaying) {
                policy.mute(nowMs, config)
                speakerPlayer.stopReal()
            }
            if (speakerPlayer.isTestPlaying()) {
                shouldStopTest = true
            }
        }
        if (shouldStopTest) stopTestAlarm()
        aapsLogger.info(LTag.NOTIFICATION, "NightAlarmEngine: global Mute received (temporary silence, not ACK)")
    }

    private suspend fun evaluateSuspend(token: Long = synchronized(lock) { generation }) {
        val order = evaluationOrder.incrementAndGet()
        val now = clockMs()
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

            val minuteOfDay = localMinuteOfDayProvider(now)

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
            applyDecisionLocked(config, decision, snapshot)
            publishState(now, decision, snapshot)
        }
    }

    fun acknowledgeNow() {
        val now = clockMs()
        synchronized(lock) {
            policy.acknowledge(now)
            speakerPlayer.stopReal()
            cancelAlertNotificationsLocked()
        }
        aapsLogger.info(LTag.NOTIFICATION, "NightAlarmEngine: user ACK received")
        evaluateNow()
    }

    fun snoozeNow() {
        val now = clockMs()
        val config = AimiNightAlarmKeys.loadConfig(preferences)
        synchronized(lock) {
            policy.snooze(now, config)
            speakerPlayer.stopReal()
            cancelAlertNotificationsLocked()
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
        config: NightAlarmConfig,
        decision: NightAlarmDecision,
        snapshot: DeliveryHealthSnapshot
    ) {
        when (decision.deliveryMode) {
            AlarmDeliveryMode.NONE -> {
                speakerPlayer.stopReal()
                cancelAlertNotificationsLocked()
            }
            AlarmDeliveryMode.SILENT_BACKUP_PUSH -> {
                // Outside siren window (and ignoreWindow24x7 == false):
                // ALWAYS stop only our real siren (restoring volume) and NEVER call start() or markRang().
                speakerPlayer.stopReal()
                notificationHelper.cancelCritical()
                notificationHelper.cancelSoft()
                if (decision.shouldShowNotification) {
                    val isCritical = decision.level == AlarmLevel.CRITICAL_SIREN
                    val title = context.getString(
                        if (isCritical) R.string.night_alarm_silent_critical_title
                        else R.string.night_alarm_silent_soft_title
                    )
                    val body = buildNotificationBody(decision, snapshot)
                    postIfChangedLocked(
                        NotificationSignature(decision.deliveryMode, decision.level, decision.allReasons, decision.isMuted, body)
                    ) {
                        notificationHelper.showSilentBackupNotification(
                            title = title,
                            body = body,
                            showActions = isCritical
                        )
                    }
                } else {
                    notificationHelper.cancelSilent()
                    lastPostedNotifSignature = null
                }
            }
            AlarmDeliveryMode.SOFT_PUSH -> {
                speakerPlayer.stopReal()
                notificationHelper.cancelCritical()
                notificationHelper.cancelSilent()
                if (decision.shouldShowNotification) {
                    val body = buildNotificationBody(decision, snapshot)
                    postIfChangedLocked(
                        NotificationSignature(decision.deliveryMode, decision.level, decision.allReasons, decision.isMuted, body)
                    ) {
                        notificationHelper.showSoftNotification(
                            title = context.getString(R.string.night_alarm_soft_title),
                            body = body
                        )
                    }
                } else {
                    notificationHelper.cancelSoft()
                    lastPostedNotifSignature = null
                }
            }
            AlarmDeliveryMode.CRITICAL_SIREN -> {
                notificationHelper.cancelSoft()
                notificationHelper.cancelSilent()
                if (decision.shouldRingNow) {
                    val token = generation
                    val body = buildNotificationBody(decision, snapshot)
                    notificationHelper.showCriticalNotification(
                        title = context.getString(R.string.night_alarm_critical_title),
                        body = body
                    )
                    lastPostedNotifSignature = NotificationSignature(
                        decision.deliveryMode, decision.level, decision.allReasons, decision.isMuted, body
                    )
                    speakerPlayer.start(config) {
                        synchronized(lock) {
                            if (
                                running &&
                                generation == token &&
                                _state.value.deliveryMode == AlarmDeliveryMode.CRITICAL_SIREN
                            ) {
                                policy.markRang(clockMs())
                            }
                        }
                    }
                } else if (decision.isAcked || decision.snoozedUntilMs != null) {
                    speakerPlayer.stopReal()
                    notificationHelper.cancelCritical()
                    lastPostedNotifSignature = null
                } else {
                    if (decision.isMuted) {
                        speakerPlayer.stopReal()
                    }
                    val body = buildNotificationBody(decision, snapshot)
                    postIfChangedLocked(
                        NotificationSignature(decision.deliveryMode, decision.level, decision.allReasons, decision.isMuted, body)
                    ) {
                        notificationHelper.showCriticalNotification(
                            title = context.getString(R.string.night_alarm_critical_title),
                            body = body
                        )
                    }
                }
            }
        }
    }

    private fun cancelAlertNotificationsLocked() {
        notificationHelper.cancelCritical()
        notificationHelper.cancelSoft()
        notificationHelper.cancelSilent()
        lastPostedNotifSignature = null
    }

    private fun postIfChangedLocked(signature: NotificationSignature, post: () -> Unit) {
        if (lastPostedNotifSignature == signature) return
        lastPostedNotifSignature = signature
        post()
    }

    private fun buildNotificationBody(decision: NightAlarmDecision, snapshot: DeliveryHealthSnapshot): String {
        val base = formatReasonBody(decision, snapshot)
        return if (decision.isMuted) {
            val mutedNote = context.getString(R.string.night_alarm_status_muted)
            if (base.isBlank()) mutedNote else "$base\n$mutedNote"
        } else {
            base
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
            deliveryMode = decision.deliveryMode,
            sirenWindowActive = decision.sirenWindowActive,
            reasons = decision.allReasons,
            isAcked = decision.isAcked,
            isMuted = decision.isMuted,
            snoozedUntilMs = decision.snoozedUntilMs,
            mutedUntilMs = decision.mutedUntilMs,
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

    private fun registerActionReceiver() {
        val shouldRegister = synchronized(lock) {
            if (receiverRegistered) false else {
                receiverRegistered = true
                true
            }
        }
        if (!shouldRegister) return
        val filter = IntentFilter().apply {
            addAction(NightAlarmNotificationHelper.ACTION_ACK)
            addAction(NightAlarmNotificationHelper.ACTION_SNOOZE)
            addAction(NightAlarmNotificationHelper.ACTION_STOP_TEST)
        }
        try {
            ContextCompat.registerReceiver(context, actionReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (e: Exception) {
            synchronized(lock) { receiverRegistered = false }
            aapsLogger.warn(LTag.NOTIFICATION, "NightAlarmEngine: failed to register actionReceiver: ${e.message}")
        }
    }

    private fun unregisterActionReceiver() {
        val shouldUnregister = synchronized(lock) {
            if (!receiverRegistered) false else {
                receiverRegistered = false
                true
            }
        }
        if (!shouldUnregister) return
        try {
            context.unregisterReceiver(actionReceiver)
        } catch (_: Exception) {
        }
    }

    private fun registerTimeChangeReceiver() {
        val shouldRegister = synchronized(lock) {
            if (timeReceiverRegistered) false else {
                timeReceiverRegistered = true
                true
            }
        }
        if (!shouldRegister) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
        }
        try {
            ContextCompat.registerReceiver(context, timeChangeReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (e: Exception) {
            synchronized(lock) { timeReceiverRegistered = false }
            aapsLogger.warn(LTag.NOTIFICATION, "NightAlarmEngine: failed to register timeChangeReceiver: ${e.message}")
        }
    }

    private fun unregisterTimeChangeReceiver() {
        val shouldUnregister = synchronized(lock) {
            if (!timeReceiverRegistered) false else {
                timeReceiverRegistered = false
                true
            }
        }
        if (!shouldUnregister) return
        try {
            context.unregisterReceiver(timeChangeReceiver)
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val EVALUATION_INTERVAL_MS = 60_000L
    }
}
