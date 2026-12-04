package com.example.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudLearnerTest {
    private val a = CloudLearner.Target("gemini", "gemini-2.5-flash")
    private val b = CloudLearner.Target("groq", "llama-3.3-70b-versatile")
    private val c = CloudLearner.Target("openrouter", "some/model:free")

    @Test fun consecutiveItemsStartAtDifferentModels() {
        val first = CloudLearner.order(listOf(a, b, c), 0, emptySet()).first()
        val second = CloudLearner.order(listOf(a, b, c), 1, emptySet()).first()
        val third = CloudLearner.order(listOf(a, b, c), 2, emptySet()).first()
        assertEquals(listOf(a, b, c), listOf(first, second, third))
    }

    @Test fun rotationWrapsAroundTheList() {
        assertEquals(a, CloudLearner.order(listOf(a, b, c), 3, emptySet()).first())
        assertEquals(c, CloudLearner.order(listOf(a, b, c), -1, emptySet()).first())
    }

    @Test fun modelsOnCooldownAreSkippedButTheRestStay() {
        val order = CloudLearner.order(listOf(a, b, c), 0, setOf(a.key))
        assertEquals(listOf(b, c), order)
    }

    @Test fun noModelsGivesAnEmptyOrder() {
        assertTrue(CloudLearner.order(emptyList(), 0, emptySet()).isEmpty())
    }
}
