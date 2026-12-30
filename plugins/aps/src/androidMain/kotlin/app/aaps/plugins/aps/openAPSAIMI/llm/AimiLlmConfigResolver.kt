package app.aaps.plugins.aps.openAPSAIMI.llm

import app.aaps.core.interfaces.sharedPreferences.SP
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

    fun resolve(sp: SP): ResolvedConfig {
        val provider = parseProvider(sp.getString(StringKey.AimiAdvisorProvider.key, "GEMINI"))
        val apiKey = when (provider) {
            Provider.GEMINI -> sp.getString(StringKey.AimiAdvisorGeminiKey.key, "")
            Provider.OPENAI -> sp.getString(StringKey.AimiAdvisorOpenAIKey.key, "")
            Provider.DEEPSEEK -> sp.getString(StringKey.AimiAdvisorDeepSeekKey.key, "")
            Provider.CLAUDE -> sp.getString(StringKey.AimiAdvisorClaudeKey.key, "")
            Provider.GLM -> sp.getString(StringKey.AimiAdvisorGlmKey.key, "")
            Provider.GROK -> sp.getString(StringKey.AimiAdvisorGrokKey.key, "")
            Provider.OPENROUTER -> sp.getString(StringKey.AimiAdvisorOpenRouterKey.key, "")
            Provider.GROQ -> sp.getString(StringKey.AimiAdvisorGroqKey.key, "")
            Provider.CUSTOM -> sp.getString(StringKey.AimiAdvisorCustomKey.key, "")
        }.trim()

        val model = when (provider) {
            Provider.GEMINI -> sp.getString(StringKey.AimiAdvisorModelGemini.key, "").ifBlank { provider.defaultModel }
            Provider.OPENAI -> sp.getString(StringKey.AimiAdvisorModelOpenAI.key, "").ifBlank { provider.defaultModel }
            Provider.DEEPSEEK -> sp.getString(StringKey.AimiAdvisorModelDeepSeek.key, "").ifBlank { provider.defaultModel }
            Provider.CLAUDE -> sp.getString(StringKey.AimiAdvisorModelClaude.key, "").ifBlank { provider.defaultModel }
            Provider.GLM -> sp.getString(StringKey.AimiAdvisorModelGlm.key, "").ifBlank { provider.defaultModel }
            Provider.GROK -> sp.getString(StringKey.AimiAdvisorModelGrok.key, "").ifBlank { provider.defaultModel }
            Provider.OPENROUTER -> sp.getString(StringKey.AimiAdvisorModelOpenRouter.key, "").ifBlank { provider.defaultModel }
            Provider.GROQ -> sp.getString(StringKey.AimiAdvisorModelGroq.key, "").ifBlank { provider.defaultModel }
            Provider.CUSTOM -> {
                val manual = sp.getString(StringKey.AimiAdvisorModelCustomManual.key, "").trim()
                if (manual.isNotBlank()) manual
                else sp.getString(StringKey.AimiAdvisorModelCustom.key, "").ifBlank { provider.defaultModel }
            }
        }.trim()

        val customUrl = if (provider == Provider.CUSTOM) {
            sp.getString(StringKey.AimiAdvisorCustomUrl.key, "").trim().ifBlank { null }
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
