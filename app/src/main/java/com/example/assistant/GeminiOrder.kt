package com.example.assistant

/**
 * Which Gemini model to try first, and how long to wait for it.
 *
 * The strong Gemini 3.x models think before they answer, so they can take longer than the 12 seconds
 * the old fixed timeout allowed. Both of them timing out in a row wasted ~25 seconds before a fast
 * model answered in under 2. Now: strong models get a longer wait, and once one times out the other
 * strong models are skipped for that request and the strong models go to the back of the line for a
 * few minutes, so the next message goes straight to a fast model.
 */
object GeminiOrder {
    const val SLOW_MEMORY_MS = 5 * 60_000L
    const val FAST_TIMEOUT_MS = 12_000
    const val TOTAL_BUDGET_MS = 75_000L

    @Volatile private var slowUntil = 0L

    fun isStrong(id: String) = id == "gemini-2.5-pro" || (id.startsWith("gemini-3") && !id.contains("lite"))

    fun readTimeoutMs(id: String, thinkLevel: String): Int =
        if (!isStrong(id)) FAST_TIMEOUT_MS else if (thinkLevel == "high") 40_000 else 25_000

    fun markSlow(now: Long = System.currentTimeMillis()) { slowUntil = now + SLOW_MEMORY_MS }
    fun clearSlow() { slowUntil = 0L }

    /**
     * [base] is the usual order. A model the user chose by hand ([userPicked]) is never reordered.
     * While strong models are marked slow, fast ones go first and the strong ones stay as a last resort.
     */
    fun order(base: List<String>, userPicked: Boolean, now: Long = System.currentTimeMillis()): List<String> {
        val unique = base.distinct()
        if (userPicked || now >= slowUntil) return unique
        return unique.filter { !isStrong(it) } + unique.filter { isStrong(it) }
    }
}
