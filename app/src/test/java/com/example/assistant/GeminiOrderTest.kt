package com.example.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiOrderTest {
    private val models = listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-2.5-flash", "gemini-2.5-flash-lite")

    @Test fun strongModelsAreTheThinkingOnes() {
        assertTrue(GeminiOrder.isStrong("gemini-3.8-flash"))
        assertTrue(GeminiOrder.isStrong("gemini-3.6-flash"))
        assertEquals(false, GeminiOrder.isStrong("gemini-3.5-flash-lite"))
        assertEquals(false, GeminiOrder.isStrong("gemini-2.5-flash"))
    }
    @Test fun strongModelsWaitLongerThanFastOnes() {
        assertEquals(12_000, GeminiOrder.readTimeoutMs("gemini-3.5-flash-lite", "high"))
        assertEquals(25_000, GeminiOrder.readTimeoutMs("gemini-3.8-flash", "medium"))
        assertEquals(40_000, GeminiOrder.readTimeoutMs("gemini-3.8-flash", "high"))
    }
    @Test fun normalOrderIsKeptWhenNothingIsSlow() {
        GeminiOrder.clearSlow()
        assertEquals(models, GeminiOrder.order(models, false))
    }
    @Test fun afterATimeoutFastModelsGoFirstAndStrongOnesStayAsLastResort() {
        GeminiOrder.markSlow(now = 1_000L)
        val o = GeminiOrder.order(models, false, now = 2_000L)
        assertEquals(listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite", "gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-3.8-flash", "gemini-3.6-flash"), o)
        // the memory expires
        assertEquals(models, GeminiOrder.order(models, false, now = 1_000L + GeminiOrder.SLOW_MEMORY_MS + 1))
        GeminiOrder.clearSlow()
    }
    @Test fun aModelChosenByHandIsNeverReordered() {
        GeminiOrder.markSlow(now = 1_000L)
        val base = listOf("gemini-3.8-flash") + models
        assertEquals(models, GeminiOrder.order(base, true, now = 2_000L))
        GeminiOrder.clearSlow()
    }
}
