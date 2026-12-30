package app.aaps.plugins.aps.openAPSAIMI.llm

import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.StringKey

/**
 * Shared AIMI 4.0 LLM configuration resolver.
 *
 * Ensures Context Module, Physio Analyzer, and other AIMI clients all resolve
 * the exact same provider, API key, per-provider model (including CustomManual),
 * and endpoint URL configured by the user.
 */
object AimiLlmConfigResolver {

    enum class Provider(val id: String, val defaultEndpointUrl: String, val defaultModel: String) {
        GEMINI("GEMINI", "", "gemini-3.8-flash"),
        OPENAI("OPENAI", "https://api.openai.com/v1/chat/completions", "gpt-6.1-sol"),
        DEEPSEEK("DEEPSEEK", "https://api.deepseek.com/v1/chat/completions", "deepseek-v4-pro"),
        CLAUDE("CLAUDE", "https://api.anthropic.com/v1/messages", "claude-sonnet-4-6"),
        GLM("GLM", "https://open.bigmodel.cn/api/paas/v4/chat/completions", "glm-5.3"),
        GROK("GROK", "https://api.x.ai/v1/chat/completions", "grok-4.7"),
        OPENROUTER("OPENROUTER", "https://openrouter.ai/api/v1/chat/completions", "anthropic/claude-sonnet-4-6"),
        GROQ("GROQ", "https://api.groq.com/openai/v1/chat/completions", "llama-3.3-70b-versatile"),
        CUSTOM("CUSTOM", "", "custom-model")
    }

    data class ResolvedConfig(
        val provider: Provider,
        val apiKey: String,
        val model: String,
        val customUrl: String?
    ) {
        fun hasValidEndpoint(): Boolean =
            provider != Provider.CUSTOM || (
                !customUrl.isNullOrBlank() &&
                    (customUrl.trim().startsWith("http://") || customUrl.trim().startsWith("https://"))
                )

        fun isConfigured(): Boolean =
            if (provider == Provider.CUSTOM) {
                hasValidEndpoint()
            } else {
                apiKey.isNotBlank()
            }
    }

    fun parseProvider(rawProvider: String?): Provider {
        val p = rawProvider?.trim()?.uppercase().orEmpty()
        return when {
            p.contains("OPENAI") || p.contains("CHATGPT") || p.contains("GPT") -> Provider.OPENAI
            p.contains("DEEPSEEK") -> Provider.DEEPSEEK
            p.contains("CLAUDE") || p.contains("ANTHROPIC") -> Provider.CLAUDE
            p.contains("GLM") || p.contains("ZHIPU") -> Provider.GLM
            p.contains("GROK") || p.contains("XAI") -> Provider.GROK
            p.contains("OPENROUTER") -> Provider.OPENROUTER
            p.contains("GROQ") -> Provider.GROQ
            p.contains("CUSTOM") -> Provider.CUSTOM
            else -> Provider.GEMINI
        }
    }

    fun resolve(preferences: Preferences): ResolvedConfig {
        val provider = parseProvider((preferences.getIfExists(StringKey.AimiAdvisorProvider) ?: "GEMINI"))
        val apiKey = when (provider) {
            Provider.GEMINI -> (preferences.getIfExists(StringKey.AimiAdvisorGeminiKey) ?: "")
            Provider.OPENAI -> (preferences.getIfExists(StringKey.AimiAdvisorOpenAIKey) ?: "")
            Provider.DEEPSEEK -> (preferences.getIfExists(StringKey.AimiAdvisorDeepSeekKey) ?: "")
            Provider.CLAUDE -> (preferences.getIfExists(StringKey.AimiAdvisorClaudeKey) ?: "")
            Provider.GLM -> (preferences.getIfExists(StringKey.AimiAdvisorGlmKey) ?: "")
            Provider.GROK -> (preferences.getIfExists(StringKey.AimiAdvisorGrokKey) ?: "")
            Provider.OPENROUTER -> (preferences.getIfExists(StringKey.AimiAdvisorOpenRouterKey) ?: "")
            Provider.GROQ -> (preferences.getIfExists(StringKey.AimiAdvisorGroqKey) ?: "")
            Provider.CUSTOM -> (preferences.getIfExists(StringKey.AimiAdvisorCustomKey) ?: "")
        }.trim()

        val model = when (provider) {
            Provider.GEMINI -> (preferences.getIfExists(StringKey.AimiAdvisorModelGemini) ?: "").ifBlank { provider.defaultModel }
            Provider.OPENAI -> (preferences.getIfExists(StringKey.AimiAdvisorModelOpenAI) ?: "").ifBlank { provider.defaultModel }
            Provider.DEEPSEEK -> (preferences.getIfExists(StringKey.AimiAdvisorModelDeepSeek) ?: "").ifBlank { provider.defaultModel }
            Provider.CLAUDE -> (preferences.getIfExists(StringKey.AimiAdvisorModelClaude) ?: "").ifBlank { provider.defaultModel }
            Provider.GLM -> (preferences.getIfExists(StringKey.AimiAdvisorModelGlm) ?: "").ifBlank { provider.defaultModel }
            Provider.GROK -> (preferences.getIfExists(StringKey.AimiAdvisorModelGrok) ?: "").ifBlank { provider.defaultModel }
            Provider.OPENROUTER -> (preferences.getIfExists(StringKey.AimiAdvisorModelOpenRouter) ?: "").ifBlank { provider.defaultModel }
            Provider.GROQ -> (preferences.getIfExists(StringKey.AimiAdvisorModelGroq) ?: "").ifBlank { provider.defaultModel }
            Provider.CUSTOM -> {
                val manual = (preferences.getIfExists(StringKey.AimiAdvisorModelCustomManual) ?: "").trim()
                if (manual.isNotBlank()) manual
                else (preferences.getIfExists(StringKey.AimiAdvisorModelCustom) ?: "").ifBlank { provider.defaultModel }
            }
        }.trim()

        val customUrl = if (provider == Provider.CUSTOM) {
            (preferences.getIfExists(StringKey.AimiAdvisorCustomUrl) ?: "").trim().ifBlank { null }
        } else {
            null
        }

        return ResolvedConfig(
            provider = provider,
            apiKey = apiKey,
            model = model,
            customUrl = customUrl
        )
    }
}
