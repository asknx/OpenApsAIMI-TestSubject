package app.aaps.plugins.aps.openAPSAIMI.advisor.meal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FoodAnalysisPromptTest {

    @Test
    fun `parses kinetics fields and separates true fpuUnits from fpuEquivalent`() {
        val json = """
            {
              "food_name": "Pepperoni Pizza",
              "visible_items": [{"name": "Pizza", "amount": "2 slices"}],
              "uncertain_items": [],
              "carbs_g": {"estimate": 50, "min": 45, "max": 55},
              "protein_g": {"estimate": 25, "min": 22, "max": 28},
              "fat_g": {"estimate": 20, "min": 18, "max": 24},
              "absorption_speed": "SLOW",
              "meal_type": "HIGH_FAT_PROTEIN",
              "absorption_delay_min": 90,
              "absorption_duration_min": 300,
              "kinetic_note": "Delayed rise from cheese and pepperoni.",
              "glycemic_index": "MEDIUM",
              "confidence": "HIGH",
              "portion_confidence": "MEDIUM",
              "hidden_carb_risk": "LOW",
              "needs_manual_confirmation": false,
              "insulin_relevant_notes": ["High fat"],
              "rationale": "Classic pizza kinetics"
            }
        """.trimIndent()

        val result = FoodAnalysisPrompt.parseJsonToResult(json)

        // (20*9 + 25*4) = 280 kcal => 2.8 FPU, 28 g eCarbs
        assertEquals(2.8, result.fpuUnits, 0.001)
        assertEquals(28.0, result.fpuEquivalent, 0.001)
        assertEquals("HIGH_FAT_PROTEIN", result.mealType)
        assertEquals(90, result.absorptionDelayMin)
        assertEquals(300, result.absorptionDurationMin)
        assertEquals("Delayed rise from cheese and pepperoni.", result.kineticNote)
    }

    @Test
    fun `clamps out-of-range kinetics and normalizes invalid meal_type`() {
        val json = """
            {
              "food_name": "Extreme Meal",
              "carbs_g": {"estimate": 10, "min": 10, "max": 10},
              "protein_g": {"estimate": 30, "min": 30, "max": 30},
              "fat_g": {"estimate": 40, "min": 40, "max": 40},
              "meal_type": "BOGUS",
              "absorption_delay_min": 999,
              "absorption_duration_min": 999
            }
        """.trimIndent()

        val result = FoodAnalysisPrompt.parseJsonToResult(json)

        assertEquals("MIXED", result.mealType)
        assertEquals(240, result.absorptionDelayMin)
        assertEquals(480, result.absorptionDurationMin)
    }

    @Test
    fun `handles null or missing kinetics fields gracefully`() {
        val json = """
            {
              "food_name": "Apple",
              "carbs_g": {"estimate": 20, "min": 18, "max": 22},
              "protein_g": {"estimate": 0.5, "min": 0, "max": 1},
              "fat_g": {"estimate": 0.2, "min": 0, "max": 0.5},
              "absorption_delay_min": null,
              "absorption_duration_min": null
            }
        """.trimIndent()

        val result = FoodAnalysisPrompt.parseJsonToResult(json)

        assertNull(result.absorptionDelayMin)
        assertNull(result.absorptionDurationMin)
        assertEquals("MIXED", result.mealType)
        assertEquals("", result.kineticNote)
    }
}
