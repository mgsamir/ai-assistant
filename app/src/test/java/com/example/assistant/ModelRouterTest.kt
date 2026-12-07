package com.example.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelRouterTest {
    @Test fun everydayRequestUsesFastTier() {
        assertEquals(ModelRouter.Tier.FAST, ModelRouter.classify("weather in Delhi"))
    }
    @Test fun securityAndSystemTasksUseDeepTier() {
        assertEquals(ModelRouter.Tier.DEEP, ModelRouter.classify("security audit this Kotlin code"))
        assertEquals(ModelRouter.Tier.DEEP, ModelRouter.classify("run Linux command safely"))
    }
    @Test fun deepCandidatesExcludePaidProviders() {
        val choices = ModelRouter.route("code review").choices
        assertFalse(choices.any { it.provider == "openai" || it.model.contains("claude", true) })
        assertTrue(choices.any { it.provider == "groq" || it.provider == "openrouter" })
    }
    @Test fun providerFailureFallsThroughToNextCandidate() {
        var attempts = 0
        val result = ModelRouter.firstSuccessful(ModelRouter.route("weather"), { true }) {
            attempts++; if (attempts == 1) null else "fallback"
        }
        assertEquals("fallback", result)
        assertEquals(2, attempts)
    }
    @Test fun everyRoutedChoiceIsFreeAndFastStartsWithGroq() {
        for (q in listOf("weather in Delhi", "latest news", "debug this code", "linux security audit")) {
            val r = ModelRouter.route(q)
            assertTrue(r.choices.isNotEmpty())
            assertTrue(r.choices.all { ModelRouter.isFree(it) })
        }
        assertEquals("groq", ModelRouter.route("hello").choices.first().provider)
        assertEquals("gemini", ModelRouter.route("debug this code").choices.first().provider)
    }
    @Test fun geminiFreeTierRules() {
        assertTrue(Models.guessFree("gemini", "gemini-2.5-flash", "chat"))
        assertTrue(Models.guessFree("gemini", "gemini-3.1-flash-lite", "chat"))
        assertFalse(Models.guessFree("gemini", "gemini-3.1-pro-preview", "chat"))
        assertFalse(Models.guessFree("gemini", "gemini-2.5-flash-image", "chat"))
        assertFalse(Models.guessFree("gemini", "gemini-3.1-flash-tts-preview", "chat"))
        assertFalse(Models.guessFree("gemini", "veo-3.1-generate-preview", "video"))
        assertFalse(Models.guessFree("gemini", "lyria-3-clip-preview", "music"))
        assertFalse(Models.guessFree("openai", "gpt-4o-mini", "chat"))
    }
    @Test fun openRouterOnlyFreeSuffixIsFree() {
        assertTrue(ModelRouter.isFree(ModelRouter.ModelChoice("openrouter", "nvidia/nemotron-3-ultra-550b-a55b:free", "OPENROUTER_KEY")))
        assertFalse(ModelRouter.isFree(ModelRouter.ModelChoice("openrouter", "perplexity/sonar", "OPENROUTER_KEY")))
    }
}
