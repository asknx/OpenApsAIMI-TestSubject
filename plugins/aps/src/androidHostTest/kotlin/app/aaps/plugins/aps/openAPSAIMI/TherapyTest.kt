package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.db.PersistenceLayer
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

class TherapyTest {

    private val therapy = Therapy(mock<PersistenceLayer>())

    @Test
    fun `matchesKeyword matches highcarb and high carb bidirectionally`() {
        assertThat(Therapy.matchesKeyword("High Carb", "highcarb")).isTrue()
        assertThat(Therapy.matchesKeyword("highcarb", "High Carb")).isTrue()
        assertThat(Therapy.matchesKeyword("high_carb mode", "highcarb")).isTrue()
        assertThat(Therapy.matchesKeyword("lunch", "highcarb")).isFalse()
    }

    @Test
    fun `matchesKeyword matches bfast and breakfast aliases`() {
        assertThat(Therapy.matchesKeyword("Breakfast", "bfast")).isTrue()
        assertThat(Therapy.matchesKeyword("bfast", "breakfast")).isTrue()
        assertThat(Therapy.matchesKeyword("Morning Breakfast", "bfast")).isTrue()
        assertThat(Therapy.matchesKeyword("dinner", "bfast")).isFalse()
    }

    @Test
    fun `getTimeElapsedSinceLastEvent matches spaced notes and events older than 60 minutes`() {
        val now = 1_700_000_000_000L
        therapy.setCachedEventsForTest(
            listOf(
                TE(
                    timestamp = now - 75L * 60_000L,
                    duration = 120L * 60_000L,
                    type = TE.Type.NOTE,
                    note = "High Carb",
                    glucoseUnit = GlucoseUnit.MGDL
                ),
                TE(
                    timestamp = now - 18L * 60_000L,
                    duration = 60L * 60_000L,
                    type = TE.Type.NOTE,
                    note = "Breakfast",
                    glucoseUnit = GlucoseUnit.MGDL
                )
            )
        )

        assertThat(therapy.getTimeElapsedSinceLastEvent("highcarb", now)).isEqualTo(75L)
        assertThat(therapy.getTimeElapsedSinceLastEvent("bfast", now)).isEqualTo(18L)
        assertThat(therapy.getTimeElapsedSinceLastEvent("dinner", now)).isEqualTo(-1L)
    }
}
