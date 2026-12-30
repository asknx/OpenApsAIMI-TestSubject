package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.GlucoseStatus
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.pump.PumpRate
import app.aaps.core.interfaces.pump.PumpWithConcentration
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.Event
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.HardLimits
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.CoreUiStrings
import app.aaps.plugins.aps.R
import app.aaps.plugins.aps.events.EventResetOpenAPSGui
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class OpenAPSAIMIPluginPumpInitGuardTest {

    @Test
    fun invokeStopsWithoutBasalHardLimitAlarmWhenPumpIsNotInitialized() = runTest {
        val sentEvents = mutableListOf<Event>()
        val rxBus: RxBus = mock()
        whenever(rxBus.send(any())).thenAnswer { inv ->
            sentEvents += inv.getArgument<Event>(0)
        }

        val rh: ResourceHelper = mock()
        whenever(rh.gs(R.string.pump_not_initialized)).thenReturn("Pump not initialized")

        val glucoseStatus: GlucoseStatus = mock {
            on { glucose } doReturn 120.0
            on { delta } doReturn 0.0
            on { shortAvgDelta } doReturn 0.0
            on { longAvgDelta } doReturn 0.0
            on { date } doReturn 1000L
        }
        val glucoseStatusProvider: GlucoseStatusProvider = mock()
        whenever(glucoseStatusProvider.glucoseStatusData).thenReturn(glucoseStatus)

        val iCfg = mock<app.aaps.core.data.model.ICfg>()
        whenever(iCfg.dia).thenReturn(6.0)
        val profile: EffectiveProfile = mock()
        whenever(profile.iCfg).thenReturn(iCfg)
        whenever(profile.getIcTimeFromMidnight(any())).thenReturn(10.0)
        whenever(profile.getIsfMgdl(any())).thenReturn(40.0)
        whenever(profile.getMaxDailyBasal()).thenReturn(1.0)
        val profileFunction: ProfileFunction = mock()
        whenever(profileFunction.getProfile()).thenReturn(profile)

        val pump: PumpWithConcentration = mock()
        whenever(pump.isInitialized()).thenReturn(false)
        whenever(pump.baseBasalRate).thenReturn(PumpRate(0.0))
        val activePlugin: ActivePlugin = mock()
        whenever(activePlugin.activePump).thenReturn(pump)

        val hardLimits: HardLimits = mock()
        whenever(hardLimits.diaRange()).thenReturn(5.0..9.0)
        whenever(hardLimits.icRange()).thenReturn(2.0..100.0)
        whenever(hardLimits.maxBasal()).thenReturn(10.0)
        whenever(hardLimits.checkHardLimits(any(), any<TextRef>(), any<ClosedFloatingPointRange<Double>>())).thenReturn(true)
        whenever(hardLimits.checkHardLimits(any(), any<TextRef>(), any(), any())).thenReturn(true)

        val dateUtil: DateUtil = mock()
        whenever(dateUtil.now()).thenReturn(1000L)

        val plugin = spy(
            OpenAPSAIMIPlugin(
                aapsLogger = mock<AAPSLogger>(),
                rxBus = rxBus,
                constraintsChecker = mock(),
                rh = rh,
                profileFunction = profileFunction,
                profileUtil = mock<ProfileUtil>(),
                config = mock(),
                activePlugin = activePlugin,
                iobCobCalculator = mock(),
                hardLimits = hardLimits,
                preferences = mock(),
                dateUtil = dateUtil,
                processedTbrEbData = mock(),
                persistenceLayer = mock(),
                glucoseStatusProvider = glucoseStatusProvider,
                glucoseStatusCalculatorAimi = mock(),
                tddCalculator = mock(),
                bgQualityCheck = mock(),
                notificationManager = mock(),
                ch = mock(),
                uiInteraction = mock(),
                determineBasalaimiSMB2 = mock(),
                profiler = mock(),
                context = mock(),
                apsResultProvider = { mock<APSResult>() },
                unifiedReactivityLearner = mock(),
                stepsManager = mock(),
                physioManager = mock(),
                physioAdapter = mock(),
                auditorOrchestrator = mock(),
                auditorAIService = mock(),
                contextManager = mock(),
                aimiBackupManager = mock(),
                geminiOAuthManager = mock(),
                logcatExporter = mock(),
                nightAlarmEngine = mock(),
                healthConnectBgExporter = mock()
            )
        )
        doReturn(true).whenever(plugin).isEnabled()
        doReturn(glucoseStatus).whenever(plugin).getGlucoseStatusData(false)

        plugin.invoke(initiator = "test", tempBasalFallback = false)

        // Basal hard-limit check (which posts TOAST_ALARM) must NOT run before pump initialization.
        verify(hardLimits, never()).checkHardLimits(any(), eq(CoreUiStrings.current_basal_value), any(), any())
        assertThat(sentEvents.any { it is EventResetOpenAPSGui }).isTrue()
        assertThat(plugin.lastAPSResult).isNull()
    }
}
