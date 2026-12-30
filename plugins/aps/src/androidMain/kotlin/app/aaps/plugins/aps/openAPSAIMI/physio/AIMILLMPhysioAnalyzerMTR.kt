package app.aaps.plugins.aps.openAPSAIMI.physio

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.advisor.auditor.AuditorAIService
import app.aaps.plugins.aps.openAPSAIMI.llm.AimiLlmConfigResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.AppScope

/**
 * 🤖 AIMI LLM Physiological Analyzer - MTR Implementation
 *
 * Uses shared [AimiLlmConfigResolver] so all 9 providers and per-provider
 * selected models (including CustomManual) stay synchronized with AIMI 4.0 settings.
 */
@SingleIn(AppScope::class)
class AIMILLMPhysioAnalyzerMTR @Inject constructor(
    private val preferences: Preferences,
    private val aapsLogger: AAPSLogger,
    private val context: android.content.Context,
    private val geminiOAuthManager: app.aaps.plugins.aps.openAPSAIMI.llm.gemini.GeminiOAuthManager
) {

    companion object {
        private const val TAG = "LLMPhysioAnalyzer"
        private const val TIMEOUT_MS = 15_000L
        private const val SYSTEM_INSTRUCTION =
            "You are an expert diabetes physiologist. Provide a brief, safe summary (2 sentences max) in the user's language (Russian if system locale is ru, otherwise English). Never prescribe specific insulin doses."
    }

    private val geminiResolver = app.aaps.plugins.aps.openAPSAIMI.llm.gemini.GeminiModelResolver(context)

    fun analyze(
        features: PhysioFeaturesMTR,
        baseline: PhysioBaselineMTR,
        physioContext: PhysioContextMTR
    ): String {
        val config = AimiLlmConfigResolver.resolve(preferences)
        if (!config.isConfigured()) {
            aapsLogger.warn(LTag.APS, "[$TAG] LLM provider ${config.provider.id} is not configured")
            return ""
        }

        val prompt = buildPrompt(features, baseline, physioContext)

        return try {
            runBlocking {
                withTimeout(TIMEOUT_MS) {
                    withContext(Dispatchers.IO) {
                        when (config.provider) {
                            AimiLlmConfigResolver.Provider.GEMINI ->
                                analyzeWithGemini(prompt, config.apiKey, config.model)
                            AimiLlmConfigResolver.Provider.CLAUDE ->
                                analyzeWithClaude(prompt, config.apiKey, config.model)
                            AimiLlmConfigResolver.Provider.OPENAI,
                            AimiLlmConfigResolver.Provider.DEEPSEEK,
                            AimiLlmConfigResolver.Provider.GLM,
                            AimiLlmConfigResolver.Provider.GROK,
                            AimiLlmConfigResolver.Provider.OPENROUTER,
                            AimiLlmConfigResolver.Provider.GROQ ->
                                analyzeWithOpenAICompatible(
                                    prompt = prompt,
                                    apiKey = config.apiKey,
                                    url = config.provider.defaultEndpointUrl,
                                    model = config.model
                                )
                            AimiLlmConfigResolver.Provider.CUSTOM -> {
                                val normalized = AuditorAIService.normalizeEndpointUrl(config.customUrl.orEmpty())
                                analyzeWithOpenAICompatible(
                                    prompt = prompt,
                                    apiKey = config.apiKey,
                                    url = normalized,
                                    model = config.model
                                )
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            aapsLogger.warn(LTag.APS, "[$TAG] LLM analysis failed: ${e.message}", e)
            ""
        }
    }

    private fun analyzeWithGemini(prompt: String, apiKey: String, configuredModel: String): String {
        val primaryModel = geminiResolver.resolveGenerateContentModel(apiKey, null, configuredModel)
        return try {
            executeGeminiRequest(apiKey, prompt, primaryModel)
        } catch (_: Exception) {
            if (primaryModel != AimiLlmConfigResolver.Provider.GEMINI.defaultModel) {
                executeGeminiRequest(apiKey, prompt, AimiLlmConfigResolver.Provider.GEMINI.defaultModel)
            } else {
                ""
            }
        }
    }

    private fun executeGeminiRequest(apiKey: String, prompt: String, modelId: String): String {
        val urlStr = geminiResolver.getGenerateContentUrl(modelId, apiKey)
        val requestBody = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply { put("text", "$SYSTEM_INSTRUCTION\n\n$prompt") })
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("maxOutputTokens", 180)
                put("temperature", 0.3)
            })
        }
        val headers = mapOf("Content-Type" to "application/json")
        return parseGeminiResponse(makeAPICall(urlStr, requestBody.toString(), headers))
    }

    private fun analyzeWithClaude(prompt: String, apiKey: String, model: String): String {
        val requestBody = JSONObject().apply {
            put("model", model)
            put("system", SYSTEM_INSTRUCTION)
            put("max_tokens", 180)
            put("messages", JSONArray().apply {
                put(JSONObject().apply { put("role", "user"); put("content", prompt) })
            })
        }
        val headers = mapOf(
            "x-api-key" to apiKey,
            "anthropic-version" to "2023-06-01",
            "Content-Type" to "application/json"
        )
        return parseClaudeResponse(
            makeAPICall(AimiLlmConfigResolver.Provider.CLAUDE.defaultEndpointUrl, requestBody.toString(), headers)
        )
    }

    private fun analyzeWithOpenAICompatible(
        prompt: String,
        apiKey: String,
        url: String,
        model: String
    ): String {
        val requestBody = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().apply {
                put(JSONObject().apply { put("role", "system"); put("content", SYSTEM_INSTRUCTION) })
                put(JSONObject().apply { put("role", "user"); put("content", prompt) })
            })
            if (url.contains("api.openai.com")) {
                put("max_completion_tokens", 180)
            } else {
                put("max_tokens", 180)
            }
            put("temperature", 0.3)
        }
        val headers = mutableMapOf("Content-Type" to "application/json")
        if (apiKey.isNotBlank()) headers["Authorization"] = "Bearer $apiKey"
        if (url.contains("openrouter.ai")) {
            headers["HTTP-Referer"] = "https://androidaps.org"
            headers["X-Title"] = "AndroidAPS AIMI"
        }
        return parseGPTResponse(makeAPICall(url, requestBody.toString(), headers))
    }

    internal fun buildPrompt(
        features: PhysioFeaturesMTR,
        baseline: PhysioBaselineMTR,
        physioContext: PhysioContextMTR
    ): String {
        val langHint = if (Locale.getDefault().language.startsWith("ru")) "Russian" else "English"
        return buildString {
            appendLine("Physiological snapshot (respond briefly in $langHint):")
            appendLine("- State: ${physioContext.state} (confidence=${"%.0f".format(physioContext.confidence * 100)}%)")
            appendLine("- Sleep: ${"%.1f".format(features.sleepDurationHours)}h (efficiency=${"%.0f".format(features.sleepEfficiency * 100)}%, fragmentation=${"%.2f".format(features.sleepFragmentation)}, baseline=${"%.1f".format(baseline.sleepDuration.p50)}h)")
            appendLine("- HRV RMSSD: ${"%.1f".format(features.hrvMeanRMSSD)}ms (trend=${"%.2f".format(features.hrvTrend)}, z=${"%.2f".format(physioContext.hrvDeviationZ)}, baseline=${"%.1f".format(baseline.hrvRMSSD.p50)}ms)")
            appendLine("- Resting HR: ${features.rhrMorning} bpm (z=${"%.2f".format(features.rhrDeviation)}, baseline=${"%.0f".format(baseline.morningRHR.p50)} bpm)")
            appendLine("- Steps daily avg: ${features.stepsDailyAverage} (trend=${"%.2f".format(features.stepsTrend)})")
            appendLine("- Flags: poorSleep=${physioContext.poorSleepDetected}, hrvDepressed=${physioContext.hrvDepressed}, rhrElevated=${physioContext.rhrElevated}")
            appendLine("Explain what this means for insulin sensitivity trends today without prescribing doses.")
        }
    }

    private fun parseGPTResponse(response: String): String = try {
        JSONObject(response).getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content").trim()
    } catch (_: Exception) { "" }

    private fun parseGeminiResponse(response: String): String = try {
        JSONObject(response).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts").getJSONObject(0)
            .getString("text").trim()
    } catch (_: Exception) { "" }

    private fun parseClaudeResponse(response: String): String = try {
        JSONObject(response).getJSONArray("content").getJSONObject(0)
            .getString("text").trim()
    } catch (_: Exception) { "" }

    private fun makeAPICall(url: String, body: String, headers: Map<String, String>): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = TIMEOUT_MS.toInt()
            connection.readTimeout = TIMEOUT_MS.toInt()
            headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
            connection.outputStream.use { it.write(body.toByteArray()) }
            if (connection.responseCode !in 200..299) {
                throw Exception("HTTP ${connection.responseCode}")
            }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
