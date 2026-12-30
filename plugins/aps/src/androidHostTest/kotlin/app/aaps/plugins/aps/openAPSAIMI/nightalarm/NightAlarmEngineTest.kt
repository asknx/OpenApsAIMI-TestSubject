package app.aaps.plugins.aps.openAPSAIMI.nightalarm

import android.content.Context
import app.aaps.core.interfaces.aps.GlucoseStatus
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.pump.PumpWithConcentration
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.Event
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.DoublePreferenceKey
import app.aaps.core.keys.interfaces.IntPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.nightalarm.AlarmDeliveryMode
import app.aaps.plugins.aps.nightalarm.AlarmLevel
import app.aaps.plugins.aps.nightalarm.DeliveryAttemptKind
import app.aaps.plugins.aps.nightalarm.EventDeliveryAttempt
import app.aaps.plugins.aps.nightalarm.NightAlarmConfig
import app.aaps.plugins.aps.openAPSAIMI.keys.AimiNightAlarmKeys
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import kotlin.reflect.KClass
import kotlin.time.Duration.Companion.seconds

class NightAlarmEngineTest {

    private val minMs = 60_000L

    private class Harness(initialConfig: NightAlarmConfig = NightAlarmConfig()) {
        val store = mutableMapOf<String, Any>()
        val preferences: Preferences = mock()
        val context: Context = mock()
        val rxBus: RxBus = mock()
        val activePlugin: ActivePlugin = mock()
        val pump: PumpWithConcentration = mock()
        val profileFunction: ProfileFunction = mock()
        val glucoseStatusProvider: GlucoseStatusProvider = mock()
        val speakerPlayer: SpeakerAlarmPlayer = mock()
        val notificationHelper: NightAlarmNotificationHelper = mock()
        val logger: AAPSLogger = mock()

        var nowMs: Long = 1_700_000_000_000L
        var minuteOfDay: Int = 14 * 60 // 14:00 (outside default 23:00..11:00 window)
        var bgMgdl: Double = 200.0
        var delta5mMgdl: Double = 3.0
        var bgDateMs: Long = nowMs - 60_000L
        private val glucoseStatus: GlucoseStatus = mock()
        val reservoirFlow = MutableStateFlow(PumpInsulin(0.0))
        var engine: NightAlarmEngine

        init {
            whenever(preferences.get(any<BooleanPreferenceKey>())).thenAnswer { inv ->
                val k = inv.getArgument<BooleanPreferenceKey>(0)
                (store[k.key] as? Boolean) ?: k.defaultValue
            }
            whenever(preferences.get(any<IntPreferenceKey>())).thenAnswer { inv ->
                val k = inv.getArgument<IntPreferenceKey>(0)
                (store[k.key] as? Int) ?: k.defaultValue
            }
            whenever(preferences.get(any<DoublePreferenceKey>())).thenAnswer { inv ->
                val k = inv.getArgument<DoublePreferenceKey>(0)
                (store[k.key] as? Double) ?: k.defaultValue
            }
            whenever(preferences.put(any<BooleanPreferenceKey>(), any())).thenAnswer { inv ->
                store[inv.getArgument<BooleanPreferenceKey>(0).key] = inv.getArgument<Boolean>(1)
            }
            whenever(preferences.put(any<IntPreferenceKey>(), any())).thenAnswer { inv ->
                store[inv.getArgument<IntPreferenceKey>(0).key] = inv.getArgument<Int>(1)
            }
            whenever(preferences.put(any<DoublePreferenceKey>(), any())).thenAnswer { inv ->
                store[inv.getArgument<DoublePreferenceKey>(0).key] = inv.getArgument<Double>(1)
            }
            AimiNightAlarmKeys.saveConfig(preferences, initialConfig)

            whenever(context.getString(any())).thenAnswer { inv -> "str_${inv.getArgument<Int>(0)}" }
            whenever(context.getString(any(), any())).thenAnswer { inv ->
                "str_${inv.getArgument<Int>(0)}_${inv.getArgument<Any>(1)}"
            }
            whenever(context.getString(any(), any(), any())).thenAnswer { inv ->
                "str_${inv.getArgument<Int>(0)}_${inv.getArgument<Any>(1)}_${inv.getArgument<Any>(2)}"
            }
            whenever(rxBus.toFlow(any<KClass<out Event>>())).thenReturn(emptyFlow())
            whenever(activePlugin.activePump).thenReturn(pump)
            whenever(pump.isConnected()).thenReturn(true)
            whenever(pump.reservoirLevel).thenReturn(reservoirFlow)

            whenever(glucoseStatus.glucose).thenAnswer { bgMgdl }
            whenever(glucoseStatus.delta).thenAnswer { delta5mMgdl }
            whenever(glucoseStatus.date).thenAnswer { bgDateMs }
            whenever(glucoseStatusProvider.glucoseStatusData).thenReturn(glucoseStatus)
            whenever(speakerPlayer.lastRoutedDevice()).thenReturn("idle")

            engine = NightAlarmEngine(
                context = context,
                rxBus = rxBus,
                preferences = preferences,
                activePlugin = activePlugin,
                profileFunction = profileFunction,
                glucoseStatusProvider = { glucoseStatusProvider },
                speakerPlayer = speakerPlayer,
                notificationHelper = notificationHelper,
                aapsLogger = logger
            ).apply {
                clockMs = { nowMs }
                localMinuteOfDayProvider = { minuteOfDay }
            }
            startAndAwaitInitialEvaluation()
            clearInvocations(speakerPlayer, notificationHelper)
        }

        fun startAndAwaitInitialEvaluation() {
            engine.start()
            runBlocking {
                withTimeout(5.seconds) {
                    engine.state.first { it.running && it.lastEvaluatedMs > 0L }
                }
            }
        }

        fun failSmb(atMs: Long = nowMs) {
            engine.handleDeliveryAttempt(
                EventDeliveryAttempt(
                    kind = DeliveryAttemptKind.SMB,
                    requested = 0.30,
                    delivered = 0.0,
                    success = false,
                    enacted = false,
                    cancelled = false,
                    timestampMs = atMs,
                    comment = "fail"
                )
            )
        }

        fun succeedSmb(atMs: Long = nowMs) {
            engine.handleDeliveryAttempt(
                EventDeliveryAttempt(
                    kind = DeliveryAttemptKind.SMB,
                    requested = 0.30,
                    delivered = 0.30,
                    success = true,
                    enacted = true,
                    cancelled = false,
                    timestampMs = atMs,
                    comment = ""
                )
            )
        }

        fun advanceMinutes(minutes: Int) {
            nowMs += minutes * 60_000L
            bgDateMs = nowMs - 60_000L
        }

        fun setConfig(config: NightAlarmConfig) {
            AimiNightAlarmKeys.saveConfig(preferences, config)
        }
    }

    @Test
    fun disabledEngine_neverPostsNotificationOrStartsSiren() = runTest {
        val h = Harness(NightAlarmConfig(enabled = false, ignoreWindow24x7 = true))
        h.minuteOfDay = 2 * 60
        h.failSmb()
        h.failSmb()

        h.engine.evaluateOnce()

        assertEquals(AlarmLevel.NONE, h.engine.state.value.activeLevel)
        assertEquals(AlarmDeliveryMode.NONE, h.engine.state.value.deliveryMode)
        verify(h.speakerPlayer, never()).start(any(), any())
        verify(h.notificationHelper, never()).showCriticalNotification(any(), any())
        verify(h.notificationHelper, never()).showSoftNotification(any(), any())
        verify(h.notificationHelper, never()).showSilentBackupNotification(any(), any(), any())
        h.engine.stop()
    }

    @Test
    fun daytimeCriticalEpisode_postsSilentBackupOnly_withZeroAudioCalls() = runTest {
        val h = Harness(NightAlarmConfig(enabled = true, ignoreWindow24x7 = false))
        h.minuteOfDay = 14 * 60
        h.failSmb()
        h.failSmb()

        h.engine.evaluateOnce()

        val state = h.engine.state.value
        assertEquals(AlarmLevel.CRITICAL_SIREN, state.activeLevel)
        assertEquals(AlarmDeliveryMode.SILENT_BACKUP_PUSH, state.deliveryMode)
        assertFalse(state.sirenWindowActive)
        verify(h.speakerPlayer, never()).start(any(), any())
        verify(h.notificationHelper, never()).showCriticalNotification(any(), any())
        verify(h.notificationHelper).showSilentBackupNotification(any(), any(), eq(true))
        h.engine.stop()
    }

    @Test
    fun enteringAndExitingWindow_transitionsCleanlyAndStopsOnlyRealSiren() = runTest {
        val h = Harness(NightAlarmConfig(enabled = true, ignoreWindow24x7 = false, repeatIntervalMinutes = 2))
        // Start outside window (22:55) with critical fault
        h.minuteOfDay = 22 * 60 + 55
        h.failSmb()
        h.failSmb()
        h.engine.evaluateOnce()
        verify(h.speakerPlayer, never()).start(any(), any())
        verify(h.notificationHelper).showSilentBackupNotification(any(), any(), eq(true))

        // Enter window (23:00) with NO new pump failure -> daytime push did NOT count as rung!
        clearInvocations(h.speakerPlayer, h.notificationHelper)
        h.advanceMinutes(5)
        h.minuteOfDay = 23 * 60
        val callbackCaptor = argumentCaptor<() -> Unit>()
        h.engine.evaluateOnce()

        assertEquals(AlarmDeliveryMode.CRITICAL_SIREN, h.engine.state.value.deliveryMode)
        verify(h.notificationHelper).cancelSilent()
        verify(h.notificationHelper).showCriticalNotification(any(), any())
        verify(h.speakerPlayer).start(any(), callbackCaptor.capture())
        callbackCaptor.firstValue.invoke()

        // Exit window (11:00) -> stop ONLY real siren (never stop() or stopTest()), keep silent notification
        clearInvocations(h.speakerPlayer, h.notificationHelper)
        h.advanceMinutes(1)
        h.minuteOfDay = 11 * 60
        h.engine.evaluateOnce()

        assertEquals(AlarmLevel.CRITICAL_SIREN, h.engine.state.value.activeLevel)
        assertEquals(AlarmDeliveryMode.SILENT_BACKUP_PUSH, h.engine.state.value.deliveryMode)
        verify(h.speakerPlayer).stopReal()
        verify(h.speakerPlayer, never()).stop()
        verify(h.speakerPlayer, never()).stopTest()
        verify(h.speakerPlayer, never()).start(any(), any())
        verify(h.notificationHelper).cancelCritical()
        verify(h.notificationHelper).showSilentBackupNotification(any(), any(), eq(true))
        h.engine.stop()
    }

    @Test
    fun dedup_unchangedTicksDoNotSpam_newFailureCountUpdatesNotification() = runTest {
        val h = Harness(NightAlarmConfig(enabled = true, ignoreWindow24x7 = false))
        h.minuteOfDay = 14 * 60
        h.failSmb()
        h.failSmb()

        h.engine.evaluateOnce()
        // Same state on next minute -> suppressed
        h.advanceMinutes(1)
        h.engine.evaluateOnce()
        verify(h.notificationHelper, times(1)).showSilentBackupNotification(any(), any(), eq(true))

        // Failure count changes 2 -> 3 -> notification updates
        h.advanceMinutes(1)
        h.failSmb()
        h.engine.evaluateOnce()
        verify(h.notificationHelper, times(2)).showSilentBackupNotification(any(), any(), eq(true))
        h.engine.stop()
    }

    @Test
    fun globalMute_stopsRealSirenWithoutAck_andRearmsAfterDuration() = runTest {
        val h = Harness(NightAlarmConfig(enabled = true, ignoreWindow24x7 = false, snoozeDurationMinutes = 15))
        h.minuteOfDay = 2 * 60
        h.failSmb()
        h.failSmb()
        h.engine.evaluateOnce()
        verify(h.speakerPlayer).start(any(), any())

        clearInvocations(h.speakerPlayer, h.notificationHelper)
        h.engine.handleMuteAllAlarms(h.nowMs)
        h.engine.evaluateOnce()

        val mutedState = h.engine.state.value
        assertFalse(mutedState.isAcked)
        assertTrue(mutedState.isMuted)
        verify(h.speakerPlayer, atLeastOnce()).stopReal()
        verify(h.speakerPlayer, never()).start(any(), any())
        verify(h.notificationHelper, never()).cancelCritical()
        val mutedBodyCaptor = argumentCaptor<String>()
        verify(h.notificationHelper).showCriticalNotification(any(), mutedBodyCaptor.capture())
        assertTrue(mutedBodyCaptor.lastValue.contains("str_${app.aaps.plugins.aps.R.string.night_alarm_status_muted}"))

        // After snoozeDurationMinutes -> Mute clears, notification updates without Mute text, siren starts
        clearInvocations(h.speakerPlayer, h.notificationHelper)
        h.advanceMinutes(16)
        h.engine.evaluateOnce()
        assertFalse(h.engine.state.value.isMuted)
        val unmutedBodyCaptor = argumentCaptor<String>()
        verify(h.notificationHelper).showCriticalNotification(any(), unmutedBodyCaptor.capture())
        assertFalse(unmutedBodyCaptor.lastValue.contains("str_${app.aaps.plugins.aps.R.string.night_alarm_status_muted}"))
        verify(h.speakerPlayer).start(any(), any())
        h.engine.stop()
    }

    @Test
    fun swipedDaytimeSilent_enteringWindowPostsCriticalAndStartsSiren() = runTest {
        val h = Harness(NightAlarmConfig(enabled = true, ignoreWindow24x7 = false))
        h.minuteOfDay = 22 * 60 + 55
        h.failSmb()
        h.failSmb()
        h.engine.evaluateOnce()
        verify(h.notificationHelper).showSilentBackupNotification(any(), any(), eq(true))
        verify(h.speakerPlayer, never()).start(any(), any())

        // Simulate user swiping away the daytime silent notification (no deleteIntent -> no ACK)
        clearInvocations(h.speakerPlayer, h.notificationHelper)
        h.advanceMinutes(5)
        h.minuteOfDay = 23 * 60
        h.engine.evaluateOnce()

        assertEquals(AlarmDeliveryMode.CRITICAL_SIREN, h.engine.state.value.deliveryMode)
        verify(h.notificationHelper).cancelSilent()
        verify(h.notificationHelper).showCriticalNotification(any(), any())
        verify(h.speakerPlayer).start(any(), any())
        h.engine.stop()
    }

    @Test
    fun daytimeAck_preventsSirenOnWindowEntry() = runTest {
        val h = Harness(NightAlarmConfig(enabled = true, ignoreWindow24x7 = false))
        h.minuteOfDay = 22 * 60 + 55
        h.failSmb()
        h.failSmb()
        h.engine.evaluateOnce()

        clearInvocations(h.speakerPlayer, h.notificationHelper)
        h.engine.acknowledgeNow()
        h.engine.evaluateOnce()
        verify(h.notificationHelper, atLeastOnce()).cancelSilent()
        assertTrue(h.engine.state.value.isAcked)

        // Enter window 5 min later -> explicit ACK is respected, siren stays off
        clearInvocations(h.speakerPlayer, h.notificationHelper)
        h.advanceMinutes(5)
        h.minuteOfDay = 23 * 60
        h.engine.evaluateOnce()
        verify(h.speakerPlayer, never()).start(any(), any())
        verify(h.notificationHelper, never()).showCriticalNotification(any(), any())
        h.engine.stop()
    }

    @Test
    fun settingsToggleIgnoreWindow24x7_recovery_andRestart_workCleanly() = runTest {
        val h = Harness(NightAlarmConfig(enabled = true, ignoreWindow24x7 = false))
        h.minuteOfDay = 14 * 60
        h.failSmb()
        h.failSmb()
        h.engine.evaluateOnce()
        assertEquals(AlarmDeliveryMode.SILENT_BACKUP_PUSH, h.engine.state.value.deliveryMode)

        // Toggle "Siren outside schedule too" ON -> upgrades to siren immediately
        clearInvocations(h.speakerPlayer, h.notificationHelper)
        h.setConfig(NightAlarmConfig(enabled = true, ignoreWindow24x7 = true))
        h.engine.evaluateOnce()
        assertEquals(AlarmDeliveryMode.CRITICAL_SIREN, h.engine.state.value.deliveryMode)
        verify(h.speakerPlayer).start(any(), any())

        // Recover with clean delivery -> stops real siren & cancels all alert notifications
        clearInvocations(h.speakerPlayer, h.notificationHelper)
        h.advanceMinutes(1)
        h.succeedSmb()
        h.engine.evaluateOnce()
        assertEquals(AlarmLevel.NONE, h.engine.state.value.activeLevel)
        assertEquals(AlarmDeliveryMode.NONE, h.engine.state.value.deliveryMode)
        verify(h.speakerPlayer).stopReal()
        verify(h.notificationHelper).cancelCritical()
        verify(h.notificationHelper).cancelSoft()
        verify(h.notificationHelper).cancelSilent()

        // Restart engine -> re-evaluates cleanly
        h.engine.stop()
        assertFalse(h.engine.state.value.running)
        clearInvocations(h.speakerPlayer, h.notificationHelper)
        h.startAndAwaitInitialEvaluation()
        clearInvocations(h.speakerPlayer, h.notificationHelper)
        h.failSmb(h.nowMs + minMs)
        h.failSmb(h.nowMs + minMs)
        h.advanceMinutes(1)
        h.engine.evaluateOnce()
        assertTrue(h.engine.state.value.running)
        assertEquals(AlarmDeliveryMode.CRITICAL_SIREN, h.engine.state.value.deliveryMode)
        verify(h.speakerPlayer).start(any(), any())
        h.engine.stop()
    }
}
