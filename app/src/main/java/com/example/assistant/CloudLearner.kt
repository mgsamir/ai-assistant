package com.example.assistant

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

/**
 * Learning with the API models the owner has already added (Gemini, Groq, OpenRouter free models).
 *
 * Each item goes to the NEXT model in a rotating list, so every configured model shares the work
 * instead of one model's daily limit running out first. If a model fails (limit reached, error),
 * it is put on a short cooldown and the next model answers the same item.
 *
 * No phone CPU is used here, so it does not heat the phone; it works whenever the owner asks.
 * The on-device brain stays exactly as it was and is only used when no API model answers.
 */
object CloudLearner {
    data class Target(val prov: String, val id: String) {
        val key: String get() = "$prov|$id"
    }

    private const val COOLDOWN_MS = 10 * 60 * 1000L
    private const val PREF_ROTATION = "cloud_rr"
    private const val PREF_ENABLED = "cloud_learning"
    private val cooldownUntil = ConcurrentHashMap<String, Long>()

    fun enabled(c: Context): Boolean = prefs(c).getBoolean(PREF_ENABLED, true)

    fun setEnabled(c: Context, on: Boolean) { prefs(c).edit().putBoolean(PREF_ENABLED, on).apply() }

    private fun prefs(c: Context) = c.getSharedPreferences("p", Context.MODE_PRIVATE)

    /** The models that can be used right now: only providers whose key the owner has entered. */
    fun targets(c: Context): List<Target> {
        val p = prefs(c)
        val out = ArrayList<Target>()
        if (Keys.get(p).isNotBlank()) {
            // Open Gemma first: its free daily limit is far higher than Gemini Flash, so it carries most of the work.
            for (id in listOf("gemma-3-27b-it", "gemini-3.1-flash-lite", "gemini-2.5-flash-lite", "gemini-2.5-flash"))
                if (!Usage.paidOnly(Models.M("gemini", id, "chat"))) out.add(Target("gemini", id))
        }
        if (ApiKeys.get(p, "k_groq").isNotBlank()) {
            for (id in listOf("openai/gpt-oss-20b", "openai/gpt-oss-120b", "qwen/qwen3.8-27b", "llama-3.3-70b-versatile")) out.add(Target("groq", id))
        }
        if (ApiKeys.get(p, "k_openrouter").isNotBlank()) {
            // Only free OpenRouter models (":free"), so nothing is ever charged.
            for (m in Models.list(p)) if (m.prov == "openrouter" && m.cat == "chat" && m.id.endsWith(":free")) out.add(Target("openrouter", m.id))
        }
        return out.distinctBy { it.key }
    }

    /**
     * Pure ordering (unit-tested): starts at [start] so consecutive items use different models,
     * and leaves out models that are cooling down.
     */
    fun order(all: List<Target>, start: Int, cooling: Set<String>): List<Target> {
        if (all.isEmpty()) return emptyList()
        val n = all.size
        val s = ((start % n) + n) % n
        return (0 until n).map { all[(s + it) % n] }.filter { it.key !in cooling }
    }

    /** Answers one study prompt. Null when no API model is enabled or none answered. */
    fun think(c: Context, system: String, user: String): String? {
        if (!enabled(c)) return null
        val all = targets(c)
        if (all.isEmpty()) return null
        val p = prefs(c)
        val start = p.getInt(PREF_ROTATION, 0)
        p.edit().putInt(PREF_ROTATION, start + 1).apply()
        val now = System.currentTimeMillis()
        val cooling = cooldownUntil.filterValues { it > now }.keys
        val input = user.take(8000)
        for (t in order(all, start, cooling)) {
            val answer = call(c, t, system, input)
            if (!answer.isNullOrBlank()) return answer
            cooldownUntil[t.key] = System.currentTimeMillis() + COOLDOWN_MS
        }
        return null
    }

    private fun call(c: Context, t: Target, system: String, user: String): String? = try {
        when (t.prov) {
            "gemini" -> Providers.geminiChat(Keys.get(prefs(c)), t.id, system, user)
            else -> Providers.chatWith(t.prov, t.id, system, emptyList(), user)
        }
    } catch (e: Exception) { null }

    /** Short label for the Learning screen, e.g. "Gemini, Groq, OpenRouter free (5 models)". */
    fun summary(c: Context): String {
        val all = targets(c)
        if (all.isEmpty()) return "No API key added yet, so the on-device brain is used."
        val provs = all.map { it.prov }.distinct().joinToString(", ") { Models.nice(it).let { n -> if (it == "openrouter") "OpenRouter free" else n } }
        return "Learns with your API models ($provs), ${all.size} in rotation."
    }
}
