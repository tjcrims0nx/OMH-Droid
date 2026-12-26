package com.openmind.harness

/** Personal text-chat settings. A protocol is not a credential identity. */
data class PersonalProvider(
    val id: String,
    val label: String,
    val prefix: String,
    val defaultBase: String,
    val anthropic: Boolean = false,
    val fixedBase: String? = null,
) {
    /** Never forward a saved key to an altered destination in a named preset. */
    fun configuredBase(saved: String): String =
        if (fixedBase == null) saved else if (saved == fixedBase) fixedBase else ""

    fun notFoundMessage(): String =
        if (fixedBase == null) "Provider returned HTTP 404. In Settings, check the HTTPS base URL and model ID."
        else "$label returned HTTP 404. In Settings, check that the model ID is available to your API key."
}

object PersonalProviders {
    private fun official(id: String, label: String, base: String, anthropic: Boolean = false) =
        PersonalProvider(id, label, "preset-$id-", base, anthropic, base)

    // Keep both legacy slots and their encrypted prefs intact. Named presets start empty,
    // including when their URL happens to match a user's existing custom provider.
    val all: List<PersonalProvider> = listOf(
        PersonalProvider("custom-openai", "OpenAI-compatible", "openai", "https://api.openai.com/v1"),
        PersonalProvider("custom-anthropic", "Anthropic-compatible", "anthropic", "https://api.anthropic.com/v1", true),
        official("gemini", "Gemini", "https://generativelanguage.googleapis.com/v1beta/openai"),
        official("openai", "OpenAI", "https://api.openai.com/v1"),
        official("anthropic", "Anthropic", "https://api.anthropic.com/v1", true),
        official("deepseek", "DeepSeek", "https://api.deepseek.com"),
        official("groq", "Groq", "https://api.groq.com/openai/v1"),
        official("together", "Together", "https://api.together.ai/v1"),
        official("openrouter", "OpenRouter", "https://openrouter.ai/api/v1"),
        official("glm", "GLM / Z.AI", "https://api.z.ai/api/paas/v4"),
        official("kimi", "Kimi / Moonshot", "https://api.moonshot.ai/v1"),
        official("qwen", "Qwen", "https://dashscope-intl.aliyuncs.com/compatible-mode/v1"),
    )
}
