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
    @Test
    fun stopMatchesOnlyLiveCommands() {
        val now = 100000L
        val event = TE(type = TE.Type.NOTE, timestamp = now, duration = 60000L, note = "Breakfast", glucoseUnit = GlucoseUnit.MGDL)
        for (alias in listOf("High Carb", "high_carb", "Breakfast", "BFAST", "Lunch", "Dinner")) {
            assertThat(Therapy.canStop(event.copy(note = alias), now)).isTrue()
        }
        assertThat(Therapy.canStop(event.copy(note = "after lunch"), now)).isFalse()
        assertThat(Therapy.canStop(event, now - 1)).isFalse()
        assertThat(Therapy.canStop(event, now + 60000)).isFalse()
        therapy.setCachedEventsForTest(listOf(event.copy(note = "AIMI_CONTEXT:1:UnannouncedMeal")))
        assertThat(therapy.getTimeElapsedSinceLastEvent("meal", now)).isEqualTo(-1L)
    }
}
