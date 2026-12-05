package com.example.assistant

import android.content.SharedPreferences

/**
 * Plan-and-Execute loop for hard tasks, using free models only:
 * 1) planner writes at most 5 numbered steps,
 * 2) each step is solved on the free DEEP route, with earlier step results as context,
 * 3) a final pass writes one answer for the user.
 * Reasoning only: it never touches files, repos or phone actions.
 */
object PlanExecute {
    private const val MAX_STEPS = 5
    private const val STEP_CHARS = 1500

    private val trigger = Regex("(?i)\\b(plan karo|plan banao|step by step|step-by-step|kadam kadam|kadam-kadam|agentic|ultron mode|system analysis|analy[sz]e (my|the) (system|architecture))\\b")
    private val stepLine = Regex("^\\s*(\\d+[.)]|[-*])\\s+(.+)$")

    private const val PLANNER = "You are a planner. Break the goal into at most 5 short, concrete steps that can each be done by reasoning alone. Output ONLY a numbered list, one step per line, no preface."
    private const val EXECUTOR = "You are solving one step of a larger plan. Answer only this step, concisely and accurately. If information is missing, say what is missing."
    private const val SYNTH = "You write the final answer for the user from the step results. Reply in the user's language and style (Hinglish if the user wrote Hinglish). Be direct and useful."

    fun wants(q: String): Boolean = trigger.containsMatchIn(q)

    fun parseSteps(raw: String): List<String> =
        raw.lines().mapNotNull { stepLine.find(it)?.groupValues?.get(2)?.trim()?.takeIf { s -> s.isNotEmpty() } }

    private fun keyCheck(p: SharedPreferences): (String) -> Boolean = { k ->
        when (k) {
            "GROQ_KEY" -> Extra.groq.isNotBlank()
            "OPENROUTER_KEY" -> Extra.openrouter.isNotBlank()
            "GEMINI_API_KEY" -> Keys.get(p).isNotBlank()
            else -> false
        }
    }

    private fun ask(p: SharedPreferences, c: ModelRouter.ModelChoice, system: String, user: String): String? =
        if (c.provider == "gemini") Providers.geminiChat(Keys.get(p), c.model, system, user)
        else Providers.chatWith(c.provider, c.model, system, emptyList(), user)

    /** Returns the final answer, or null when no free model could plan (caller falls back to normal chat). */
    fun run(p: SharedPreferences, goal: String): String? {
        val has = keyCheck(p)
        val route = ModelRouter.route(goal, forceDeep = true)
        val planRaw = ModelRouter.firstSuccessful(route, has) { ask(p, it, PLANNER, "Goal: $goal") } ?: return null
        val steps = parseSteps(planRaw).take(MAX_STEPS)
        if (steps.isEmpty()) return null

        val done = StringBuilder()
        steps.forEachIndexed { i, step ->
            val ctx = if (done.isEmpty()) "(none yet)" else done.toString()
            val user = "Overall goal: $goal\n\nResults so far:\n$ctx\n\nStep ${i + 1} of ${steps.size}: $step"
            val out = ModelRouter.firstSuccessful(route, has) { ask(p, it, EXECUTOR, user) }?.take(STEP_CHARS)
                ?: "(no free model answered this step)"
            done.append("Step ${i + 1} - ").append(step).append('\n').append(out).append("\n\n")
        }
        return ModelRouter.firstSuccessful(route, has) { ask(p, it, SYNTH, "Goal: $goal\n\nStep results:\n$done") }
    }
}
