package app.aaps.plugins.aps.openAPSAIMI.context

import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent.Activity
import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent.Custom
import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent.Illness
import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent.Intensity
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class ContextLLMClientTest {

    private val baseTime = 1_700_000_000_000L

    @Test
    fun `parses JSON array wrapped in markdown fences with surrounding prose`() {
        val raw = """
            Вот результат анализа:
            ```json
            [
              {
                "type": "Activity",
                "intensity": "HIGH",
                "durationMinutes": 45,
                "confidence": 0.92,
                "metadata": { "activityType": "CARDIO" }
              }
            ]
            ```
            Удачи!
        """.trimIndent()

        val result = ContextLLMClient.parseIntentsFromJson(raw, baseTime)

        assertThat(result).hasSize(1)
        val intent = result.first() as Activity
        assertThat(intent.activityType).isEqualTo(Activity.ActivityType.CARDIO)
        assertThat(intent.intensity).isEqualTo(Intensity.HIGH)
        assertThat(intent.durationMs).isEqualTo(45L * 60_000L)
        assertThat(intent.confidence).isWithin(1e-4f).of(0.92f)
    }

    @Test
    fun `parses single JSON object and preserves Russian custom description`() {
        val raw = """
            {
              "type": "Custom",
              "intensity": "LOW",
              "durationMinutes": 120,
              "confidence": 0.8,
              "metadata": { "description": "Приём у стоматолога" }
            }
        """.trimIndent()

        val result = ContextLLMClient.parseIntentsFromJson(raw, baseTime)

        assertThat(result).hasSize(1)
        val intent = result.first() as Custom
        assertThat(intent.description).isEqualTo("Приём у стоматолога")
        assertThat(intent.durationMs).isEqualTo(120L * 60_000L)
    }

    @Test
    fun `clamps extreme duration values to 5 to 1440 minutes`() {
        val raw = """
            [
              { "type": "Illness", "intensity": "MEDIUM", "durationMinutes": 1, "metadata": { "symptomType": "GENERAL" } },
              { "type": "Illness", "intensity": "HIGH", "durationMinutes": 99999, "metadata": { "symptomType": "INFECTION" } }
            ]
        """.trimIndent()

        val result = ContextLLMClient.parseIntentsFromJson(raw, baseTime)

        assertThat(result).hasSize(2)
        val short = result[0] as Illness
        val long = result[1] as Illness
        assertThat(short.durationMs).isEqualTo(5L * 60_000L)
        assertThat(long.durationMs).isEqualTo(1440L * 60_000L)
        assertThat(long.symptomType).isEqualTo(Illness.SymptomType.INFECTION)
    }

    @Test
    fun `returns empty list for invalid or empty JSON`() {
        assertThat(ContextLLMClient.parseIntentsFromJson("", baseTime)).isEmpty()
        assertThat(ContextLLMClient.parseIntentsFromJson("not json at all", baseTime)).isEmpty()
        assertThat(ContextLLMClient.parseIntentsFromJson("{broken", baseTime)).isEmpty()
    }
}
