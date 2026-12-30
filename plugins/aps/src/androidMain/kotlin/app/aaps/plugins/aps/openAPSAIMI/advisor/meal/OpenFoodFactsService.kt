package app.aaps.plugins.aps.openAPSAIMI.advisor.meal

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.AppScope

@SingleIn(AppScope::class)
class OpenFoodFactsService @Inject constructor(
    private val aapsLogger: AAPSLogger
) {
    private companion object {
        // Используем префикс "world", чтобы искать по всем странам одновременно
        const val API_URL = "https://world.openfoodfacts.org/api/v2/product/"
        
        // ВАЖНО: OFF требует уникальный User-Agent. Без него могут заблокировать запросы.
        const val USER_AGENT = "AndroidAPS_AIMI_Fork - Android - Version 1.0 - https://github.com/nightscout/AndroidAPS"
    }

    suspend fun findProductByBarcode(barcode: String): ProductInfo? = withContext(Dispatchers.IO) {
        try {
            val cleanBarcode = barcode.trim()
            val urlStr = "$API_URL$cleanBarcode.json"

            aapsLogger.debug(LTag.APS, "OpenFoodFacts Request: $urlStr")
            
            val url = URL(urlStr)
            val connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            
            // Обязательный заголовок для Open Food Facts
            connection.setRequestProperty("User-Agent", USER_AGENT) 
            connection.connectTimeout = 10000
            connection.readTimeout = 15000

            if (connection.responseCode == 200) {
                val response = connection.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(response)

                // OFF возвращает status = 1, если продукт найден, и 0, если нет
                if (json.optInt("status", 0) == 1 && json.has("product")) {
                    aapsLogger.info(LTag.APS, "OpenFoodFacts: Product found")
                    return@withContext parseProductJson(json.getJSONObject("product"))
                } else {
                    aapsLogger.debug(LTag.APS, "OpenFoodFacts: Product not found (status 0)")
                    return@withContext null
                }
            } else {
                aapsLogger.error(LTag.APS, "OpenFoodFacts API error: ${connection.responseCode}")
            }
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "OpenFoodFacts Barcode exception", e)
        }
        null
    }

    internal fun parseProductJson(product: JSONObject): ProductInfo {
        // Пытаемся получить русское название, если нет - берем дефолтное
        val nameRu = product.optString("product_name_ru", "")
        val name = if (nameRu.isNotBlank()) nameRu else product.optString("product_name", "Unknown Product")

        // OFF отдает БЖУ в отдельном объекте "nutriments"
        val nutriments = product.optJSONObject("nutriments")

        // Отделяем размер одной порции (serving_size) от веса всей упаковки (product_quantity / quantity),
        // чтобы не умножать БЖУ/100г на вес целой упаковки автоматически.
        val servingSizeStr = product.optString("serving_size", "").trim()
        val packageStr = product.optString("product_quantity", "").trim()
            .ifBlank { product.optString("quantity", "").trim() }

        val parsedServingGrams = extractWeightGrams(servingSizeStr).takeIf { it > 0.0 }
        val parsedPackageGrams = extractWeightGrams(packageStr).takeIf { it > 0.0 }

        val hasExplicitServingSize = parsedServingGrams != null
        val ratio = if (hasExplicitServingSize) parsedServingGrams / 100.0 else 1.0

        val carbsServing = nutriments?.optDouble("carbohydrates_serving")?.takeIf { it.isFinite() }
        val proteinServing = nutriments?.optDouble("proteins_serving")?.takeIf { it.isFinite() }
        val fatServing = nutriments?.optDouble("fat_serving")?.takeIf { it.isFinite() }
        val kcalServing = nutriments?.optDouble("energy-kcal_serving")?.takeIf { it.isFinite() }

        val hasAnyServingValue = carbsServing != null || proteinServing != null || fatServing != null || kcalServing != null

        // Приоритет: 1. Значение на порцию (если есть), 2. Пересчитанное из 100г по serving_size, 3. База 100г
        val carbs = carbsServing ?: (nutriments?.optDouble("carbohydrates_100g", 0.0)?.takeIf { it.isFinite() }?.times(ratio) ?: 0.0)
        val protein = proteinServing ?: (nutriments?.optDouble("proteins_100g", 0.0)?.takeIf { it.isFinite() }?.times(ratio) ?: 0.0)
        val fat = fatServing ?: (nutriments?.optDouble("fat_100g", 0.0)?.takeIf { it.isFinite() }?.times(ratio) ?: 0.0)
        val calories = kcalServing ?: (nutriments?.optDouble("energy-kcal_100g", 0.0)?.takeIf { it.isFinite() }?.times(ratio) ?: 0.0)

        val effectiveServingGrams = when {
            parsedServingGrams != null -> parsedServingGrams
            !hasAnyServingValue -> 100.0
            else -> null
        }

        val servingDesc = when {
            servingSizeStr.isNotBlank() && (hasExplicitServingSize || hasAnyServingValue) -> servingSizeStr
            hasAnyServingValue -> "1 serving"
            else -> "100 g/ml"
        }

        return ProductInfo(
            name = name,
            carbs = carbs.coerceAtLeast(0.0),
            protein = protein.coerceAtLeast(0.0),
            fat = fat.coerceAtLeast(0.0),
            calories = calories.coerceAtLeast(0.0),
            servingDescription = servingDesc,
            servingGrams = effectiveServingGrams,
            packageGrams = parsedPackageGrams
        )
    }

    internal fun extractWeightGrams(input: String): Double = extractServingWeightGrams(input)

    data class ProductInfo(
        val name: String,
        val carbs: Double,
        val protein: Double,
        val fat: Double,
        val calories: Double,
        val servingDescription: String,
        val servingGrams: Double? = null,
        val packageGrams: Double? = null
    )
}

/**
 * Extracts serving/package mass in grams (or ml for liquids) from strings like:
 * - "2 slices (60g)" -> 60.0
 * - "1 bar (50 g)" -> 50.0
 * - "Net weight: 500ml e" -> 500.0
 * - "0.5 l" -> 500.0
 * - "250" -> 250.0
 * Returns 0.0 when no reliable weight/volume can be parsed (e.g. "2 slices" without grams).
 */
internal fun extractServingWeightGrams(input: String): Double {
    val trimmed = input.trim()
    if (trimmed.isBlank()) return 0.0

    val unitPattern = """(\d+(?:[.,]\d+)?)\s*(kg|кг|g|г|гр|ml|мл|l|л)\b"""
    val parenRegex = Regex("""\(\s*$unitPattern\s*\)""", RegexOption.IGNORE_CASE)
    val unitRegex = Regex(unitPattern, RegexOption.IGNORE_CASE)
    val plainNumberRegex = Regex("""^\d+(?:[.,]\d+)?$""")

    fun parseMatch(match: MatchResult): Double {
        val raw = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return 0.0
        if (!raw.isFinite() || raw <= 0.0) return 0.0
        val unit = match.groupValues[2].lowercase()
        val multiplier = when (unit) {
            "kg", "кг", "l", "л" -> 1000.0
            else -> 1.0
        }
        return raw * multiplier
    }

    // 1. Prefer explicit unit inside parentheses, e.g. "2 slices (60g)"
    parenRegex.find(trimmed)?.let { return parseMatch(it) }

    // 2. Otherwise prefer explicit weight/volume unit anywhere in the string, e.g. "Net weight: 500ml e"
    unitRegex.find(trimmed)?.let { return parseMatch(it) }

    // 3. Finally accept pure numeric string (e.g. product_quantity = "250")
    if (plainNumberRegex.matches(trimmed)) {
        return trimmed.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
    }

    return 0.0
}
