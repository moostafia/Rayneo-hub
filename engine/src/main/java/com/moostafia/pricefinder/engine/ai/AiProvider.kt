package com.moostafia.pricefinder.engine.ai

enum class AiProviderType(val label: String, val defaultModel: String, val defaultBaseUrl: String) {
    NONE("No AI (basic mode)", "", ""),
    OPENAI("OpenAI", "gpt-4o-mini", "https://api.openai.com/v1"),
    ANTHROPIC("Anthropic Claude", "claude-haiku-5-5", "https://api.anthropic.com/v1"),
    GEMINI("Google Gemini", "gemini-2.5-flash", "https://generativelanguage.googleapis.com/v1beta"),
    OPENROUTER("OpenRouter", "openai/gpt-4o-mini", "https://openrouter.ai/api/v1"),
    CUSTOM("Custom OpenAI-compatible", "", "")
}

data class AiConfig(
    val type: AiProviderType,
    val apiKey: String,
    val model: String,
    val baseUrl: String
) {
    val enabled get() = type != AiProviderType.NONE && (apiKey.isNotBlank() || type == AiProviderType.CUSTOM)
}
