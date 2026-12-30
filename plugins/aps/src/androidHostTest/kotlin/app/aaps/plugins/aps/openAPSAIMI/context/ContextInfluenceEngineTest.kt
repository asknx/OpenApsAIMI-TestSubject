package app.aaps.plugins.aps.openAPSAIMI.context

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent.Activity
import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent.Alcohol
import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent.Custom
import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent.Illness
import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent.Intensity
import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent.MenstrualCycle
import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent.Travel
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

class ContextInfluenceEngineTest {

    private val engine = ContextInfluenceEngine(mock<AAPSLogger>())
    private val now = 1_700_000_000_000L

    private fun snapshotOf(vararg intents: ContextIntent): ContextSnapshot {
        val list = intents.toList()
        return ContextSnapshot(
            timestampMs = now,
            activeIntents = list,
            hasActivity = list.any { it is Activity },
            hasIllness = list.any { it is Illness },
            hasMealRisk = list.any { it is ContextIntent.UnannouncedMealRisk },
            hasStress = list.any { it is ContextIntent.Stress },
            hasAlcohol = list.any { it is Alcohol },
            activityIntensity = list.filterIsInstance<Activity>().maxByOrNull { it.intensity }?.intensity,
            illnessIntensity = list.filterIsInstance<Illness>().maxByOrNull { it.intensity }?.intensity,
            stressIntensity = list.filterIsInstance<ContextIntent.Stress>().maxByOrNull { it.intensity }?.intensity,
            alcoholIntensity = list.filterIsInstance<Alcohol>().maxByOrNull { it.intensity }?.intensity
        )
    }

    @Test
    fun `empty snapshot returns neutral non-informational influence`() {
        val result = engine.computeInfluence(
            snapshot = snapshotOf(),
            currentBG = 120.0,
            iob = 1.0,
            cob = 0.0
        )

        assertThat(result.smbFactorClamp).isWithin(1e-5f).of(1.0f)
        assertThat(result.extraIntervalMin).isEqualTo(0)
        assertThat(result.preferBasal).isFalse()
        assertThat(result.targetOverrideMgDl).isNull()
        assertThat(result.informationalOnly).isFalse()
    }

    @Test
    fun `Travel MenstrualCycle and Custom are strictly informational with zero dose impact`() {
        val result = engine.computeInfluence(
            snapshot = snapshotOf(
                Travel(now, 3_600_000L, Intensity.HIGH, 0.9f, timezoneShiftHours = 5),
                MenstrualCycle(now, 3_600_000L, Intensity.HIGH, 0.9f, MenstrualCycle.CyclePhase.LUTEAL),
                Custom(now, 3_600_000L, Intensity.EXTREME, 0.9f, "Dentist", "Increase insulin")
            ),
            currentBG = 180.0,
            iob = 2.0,
            cob = 30.0,
            mode = ContextMode.AGGRESSIVE
        )

        assertThat(result.informationalOnly).isTrue()
        assertThat(result.smbFactorClamp).isWithin(1e-5f).of(1.0f)
        assertThat(result.smbDeltaPercent).isEqualTo(0)
        assertThat(result.extraIntervalMin).isEqualTo(0)
        assertThat(result.preferBasal).isFalse()
        assertThat(result.targetOverrideMgDl).isNull()
    }

    @Test
    fun `activity honors configured target override and ContextMode ordering`() {
        val snapshot = snapshotOf(
            Activity(now, 3_600_000L, Intensity.HIGH, 1.0f, Activity.ActivityType.CARDIO)
        )

        val conservative = engine.computeInfluence(
            snapshot, currentBG = 130.0, iob = 1.0, cob = 0.0,
            mode = ContextMode.CONSERVATIVE,
            configuredActivityTargetMgDl = 165.0
        )
        val balanced = engine.computeInfluence(
            snapshot, currentBG = 130.0, iob = 1.0, cob = 0.0,
            mode = ContextMode.BALANCED,
            configuredActivityTargetMgDl = 165.0
        )
        val aggressive = engine.computeInfluence(
            snapshot, currentBG = 130.0, iob = 1.0, cob = 0.0,
            mode = ContextMode.AGGRESSIVE,
            configuredActivityTargetMgDl = 165.0
        )

        assertThat(balanced.informationalOnly).isFalse()
        assertThat(balanced.targetOverrideMgDl).isWithin(1e-5).of(165.0)
        assertThat(conservative.smbFactorClamp).isAtMost(balanced.smbFactorClamp)
        assertThat(balanced.smbFactorClamp).isAtMost(aggressive.smbFactorClamp)
        assertThat(conservative.extraIntervalMin).isAtLeast(balanced.extraIntervalMin)
        assertThat(balanced.extraIntervalMin).isAtLeast(aggressive.extraIntervalMin)
    }

    @Test
    fun `stacked alcohol and extreme activity stay within hard safety clamps`() {
        val result = engine.computeInfluence(
            snapshot = snapshotOf(
                Activity(now, 3_600_000L, Intensity.EXTREME, 1.0f, Activity.ActivityType.SPORT_INTENSE),
                Alcohol(now, 3_600_000L, Intensity.EXTREME, 1.0f, units = 5f)
            ),
            currentBG = 95.0,
            iob = 5.0,
            cob = 0.0,
            mode = ContextMode.CONSERVATIVE
        )

        assertThat(result.smbFactorClamp).isIn(com.google.common.collect.Range.closed(0.50f, 1.10f))
        assertThat(result.extraIntervalMin).isIn(com.google.common.collect.Range.closed(0, 10))
        assertThat(result.preferBasal).isTrue()
    }

    @Test
    fun `illness with high BG increases SMB within upper clamp`() {
        val result = engine.computeInfluence(
            snapshot = snapshotOf(
                Illness(now, 3_600_000L, Intensity.HIGH, 0.9f, Illness.SymptomType.INFECTION)
            ),
            currentBG = 210.0,
            iob = 1.0,
            cob = 0.0,
            mode = ContextMode.AGGRESSIVE
        )

        assertThat(result.informationalOnly).isFalse()
        assertThat(result.smbFactorClamp).isIn(com.google.common.collect.Range.closed(0.50f, 1.10f))
        assertThat(result.smbFactorClamp).isAtLeast(1.0f)
    }
}
