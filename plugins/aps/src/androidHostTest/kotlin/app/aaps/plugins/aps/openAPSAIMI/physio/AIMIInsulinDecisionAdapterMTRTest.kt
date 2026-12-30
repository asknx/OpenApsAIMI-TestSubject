package app.aaps.plugins.aps.openAPSAIMI.physio

import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.plugins.aps.openAPSAIMI.physio.gate.CosineTrajectoryGate
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

class AIMIInsulinDecisionAdapterMTRTest {

    private val adapter = AIMIInsulinDecisionAdapterMTR(
        repo = mock<HealthContextRepository>(),
        persistenceLayer = mock<PersistenceLayer>(),
        dataRepository = mock<AIMIPhysioDataRepositoryMTR>(),
        contextStore = mock<AIMIPhysioContextStoreMTR>(),
        relevanceGate = mock<CosineTrajectoryGate>(),
        aapsLogger = mock<AAPSLogger>()
    )

    @Test
    fun `applyHardCaps clamps out-of-range multipliers and preserves Cosine Gate fields`() {
        val raw = PhysioMultipliersMTR(
            isfFactor = 1.60,
            basalFactor = 0.50,
            smbFactor = 1.45,
            reactivityFactor = 0.65,
            peakShiftMinutes = -15,
            trajectoryRelevanceScore = 0.87,
            confidence = 0.92,
            source = "LLM-Assisted",
            detailedReason = "CosineGate=0.87"
        )

        val capped = adapter.applyHardCaps(raw)

        assertThat(capped.isfFactor).isWithin(1e-9).of(1.15)
        assertThat(capped.basalFactor).isWithin(1e-9).of(0.85)
        assertThat(capped.smbFactor).isWithin(1e-9).of(1.10)
        assertThat(capped.reactivityFactor).isWithin(1e-9).of(0.90)
        assertThat(capped.peakShiftMinutes).isEqualTo(-15)
        assertThat(capped.trajectoryRelevanceScore).isWithin(1e-9).of(0.87)
        assertThat(capped.confidence).isWithin(1e-9).of(0.92)
        assertThat(capped.source).isEqualTo("LLM-Assisted")
        assertThat(capped.detailedReason).isEqualTo("CosineGate=0.87")
    }

    @Test
    fun `applyHardCaps clamps low ISF and high basal safely`() {
        val raw = PhysioMultipliersMTR(
            isfFactor = 0.40,
            basalFactor = 1.90,
            smbFactor = 0.50,
            reactivityFactor = 1.50,
            peakShiftMinutes = 12,
            trajectoryRelevanceScore = 0.64
        )

        val capped = adapter.applyHardCaps(raw)

        assertThat(capped.isfFactor).isWithin(1e-9).of(0.85)
        assertThat(capped.basalFactor).isWithin(1e-9).of(1.15)
        assertThat(capped.smbFactor).isWithin(1e-9).of(0.90)
        assertThat(capped.reactivityFactor).isWithin(1e-9).of(1.10)
        assertThat(capped.peakShiftMinutes).isEqualTo(12)
        assertThat(capped.trajectoryRelevanceScore).isWithin(1e-9).of(0.64)
    }

    @Test
    fun `applyHardCaps is idempotent and does not double-apply`() {
        val raw = PhysioMultipliersMTR(
            isfFactor = 0.92,
            basalFactor = 0.88,
            smbFactor = 0.95,
            reactivityFactor = 1.05,
            peakShiftMinutes = -8,
            trajectoryRelevanceScore = 0.75
        )

        val once = adapter.applyHardCaps(raw)
        val twice = adapter.applyHardCaps(once)

        assertThat(twice).isEqualTo(once)
        assertThat(once.isfFactor).isWithin(1e-9).of(0.92)
        assertThat(once.basalFactor).isWithin(1e-9).of(0.88)
        assertThat(once.smbFactor).isWithin(1e-9).of(0.95)
        assertThat(once.peakShiftMinutes).isEqualTo(-8)
        assertThat(once.trajectoryRelevanceScore).isWithin(1e-9).of(0.75)
    }
}
