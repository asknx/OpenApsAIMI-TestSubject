package app.aaps.plugins.aps.openAPSAIMI.advisor.meal

import app.aaps.core.interfaces.logging.AAPSLogger
import io.mockk.mockk
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class OpenFoodFactsServiceTest {

    private val logger = mockk<AAPSLogger>(relaxed = true)
    private val service = OpenFoodFactsService(logger)

    @Test
    fun `test auto-scaling with serving_size`() {
        val json = JSONObject(
            """
            {
                "product_name": "Adrenaline Rush",
                "serving_size": "449 ml",
                "nutriments": {
                    "carbohydrates_100g": 12.0,
                    "proteins_100g": 0.0,
                    "fat_100g": 0.0,
                    "energy-kcal_100g": 50.0
                }
            }
            """.trimIndent()
        )

        val info = service.parseProductJson(json)

        // 12.0 * (449 / 100) = 53.88
        assertEquals(53.88, info.carbs, 0.01)
        assertEquals("449 ml", info.servingDescription)
        assertEquals(449.0, info.servingGrams ?: 0.0, 0.01)
    }

    @Test
    fun `test parses parenthesized serving weight instead of leading count`() {
        val json = JSONObject(
            """
            {
                "product_name": "Whole Grain Bread",
                "serving_size": "2 slices (60g)",
                "nutriments": {
                    "carbohydrates_100g": 45.0,
                    "proteins_100g": 10.0,
                    "fat_100g": 3.0
                }
            }
            """.trimIndent()
        )

        val info = service.parseProductJson(json)

        // 45 * 0.6 = 27.0 (NOT 45 * 0.02 = 0.9)
        assertEquals(27.0, info.carbs, 0.01)
        assertEquals(6.0, info.protein, 0.01)
        assertEquals(1.8, info.fat, 0.01)
        assertEquals(60.0, info.servingGrams ?: 0.0, 0.01)
    }

    @Test
    fun `test preference for serving values`() {
        val json = JSONObject(
            """
            {
                "product_name": "Snack Bar",
                "serving_size": "50g",
                "nutriments": {
                    "carbohydrates_100g": 60.0,
                    "carbohydrates_serving": 25.0
                }
            }
            """.trimIndent()
        )

        val info = service.parseProductJson(json)

        // Should use 25.0 instead of 60.0 * 0.5 = 30.0
        assertEquals(25.0, info.carbs, 0.01)
        assertEquals(50.0, info.servingGrams ?: 0.0, 0.01)
    }

    @Test
    fun `test fallback to 100g when no serving_size found`() {
        val json = JSONObject(
            """
            {
                "product_name": "Generic Item",
                "nutriments": {
                    "carbohydrates_100g": 10.0
                }
            }
            """.trimIndent()
        )

        val info = service.parseProductJson(json)

        assertEquals(10.0, info.carbs, 0.01)
        assertEquals("100 g/ml", info.servingDescription)
        assertEquals(100.0, info.servingGrams ?: 0.0, 0.01)
    }

    @Test
    fun `test quantity does not auto-multiply 100g macros by whole package`() {
        val json = JSONObject(
            """
            {
                "product_name": "Pasta Pack",
                "quantity": "Net weight: 500g e",
                "nutriments": {
                    "carbohydrates_100g": 70.0
                }
            }
            """.trimIndent()
        )

        val info = service.parseProductJson(json)

        // Safer: keep 100g base and surface packageGrams = 500g as hint for UI scaler
        assertEquals(70.0, info.carbs, 0.01)
        assertEquals(100.0, info.servingGrams ?: 0.0, 0.01)
        assertEquals(500.0, info.packageGrams ?: 0.0, 0.01)
        assertEquals("100 g/ml", info.servingDescription)
    }

    @Test
    fun `test extractWeightGrams handles kg and l and Cyrillic units`() {
        assertEquals(60.0, extractServingWeightGrams("2 slices (60g)"), 0.01)
        assertEquals(500.0, extractServingWeightGrams("Net weight: 500ml e"), 0.01)
        assertEquals(1500.0, extractServingWeightGrams("1.5 л"), 0.01)
        assertEquals(1000.0, extractServingWeightGrams("1 кг"), 0.01)
        assertEquals(0.0, extractServingWeightGrams("2 slices"), 0.01)
    }
}
