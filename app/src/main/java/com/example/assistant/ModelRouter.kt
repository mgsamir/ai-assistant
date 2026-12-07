package com.example.assistant

/**
 * Free-only model routing.
 * - Normal chat / quick tasks: Groq gpt-oss-20b first (free and fastest), then Llama, then Gemini Flash-Lite.
 * - Complex reasoning, code and system analysis: Gemini Flash (free tier) first, then OpenRouter ":free" Nemotron, then Groq gpt-oss-120b / Qwen.
 * Every candidate passes [isFree]; OpenAI, Gemini Pro and paid OpenRouter IDs can never be returned.
 * Provider calls stay in Providers.kt.
 */
object ModelRouter {
    enum class Tier { FAST, DEEP }
    data class ModelChoice(val provider: String, val model: String, val requiresKey: String)
    data class Route(val tier: Tier, val choices: List<ModelChoice>, val reason: String)

    private val deepHints = Regex("(?i)\\b(code|debug|linux|command|security|audit|vulnerability|network|firewall|architecture|review|analyse|analyze|pentest|plan|reasoning|step by step|system)\\b")
    private val newsHints = Regex("(?i)\\b(news|headline|weather|temperature|score|price|today|latest)\\b")

    fun classify(input: String): Tier = if (deepHints.containsMatchIn(input) || input.length > 600) Tier.DEEP else Tier.FAST

    /** True only for free tiers: Groq, Gemini Flash (not Pro), and OpenRouter models whose ID ends in ":free". */
    fun isFree(c: ModelChoice): Boolean = when (c.provider) {
        "groq" -> true
        "gemini" -> c.model.contains("flash") && !c.model.contains("pro", ignoreCase = true)
        "openrouter" -> c.model.endsWith(":free")
        else -> false
    }

    fun route(input: String, forceDeep: Boolean = false): Route {
        val tier = if (forceDeep) Tier.DEEP else classify(input)
        val news = newsHints.containsMatchIn(input)
        val choices = if (tier == Tier.DEEP) listOf(
            ModelChoice("gemini", "gemini-2.5-flash", "GEMINI_API_KEY"),
            ModelChoice("openrouter", "nvidia/nemotron-3-ultra-550b-a55b:free", "OPENROUTER_KEY"),
            ModelChoice("groq", "openai/gpt-oss-120b", "GROQ_KEY"),
            ModelChoice("groq", "qwen/qwen3.8-27b", "GROQ_KEY"),
            ModelChoice("groq", "llama-3.3-70b-versatile", "GROQ_KEY")
        ) else listOf(
            ModelChoice("groq", "openai/gpt-oss-20b", "GROQ_KEY"),
            ModelChoice("groq", "llama-3.3-70b-versatile", "GROQ_KEY"),
            ModelChoice("gemini", if (news) "gemini-2.5-flash" else "gemini-2.5-flash-lite", "GEMINI_API_KEY")
        )
        return Route(
            tier,
            choices.filter { isFree(it) },
            if (tier == Tier.DEEP) "Complex reasoning, code or system analysis" else "Short everyday request"
        )
    }

    /** Candidates in order; a missing key, provider error or empty answer moves on to the next free candidate. */
    fun <T : Any> firstSuccessful(route: Route, hasKey: (String) -> Boolean, request: (ModelChoice) -> T?): T? {
        for (choice in route.choices) {
            if (!isFree(choice)) continue
            if (!hasKey(choice.requiresKey)) continue
            try { request(choice)?.let { return it } } catch (_: Exception) { /* next free provider */ }
        }
        return null
    }
}
