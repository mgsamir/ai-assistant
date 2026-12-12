package com.example.assistant

import android.content.SharedPreferences

/**
 * Tool & Automation Shield.
 *
 * The single choke point every model-initiated tool/automation call passes through, in both the
 * text chat pipeline and the Gemini Live voice pipeline, right before its handler runs. It adds
 * exactly three protections and never re-implements or loosens any existing per-tool gate
 * (SecurityManager's command policy, CodeAgent.checkWrite, UpgradeManager's approval queue, the
 * on-screen CONFIRM dialog, etc. all still apply on top of this, unchanged):
 *
 *   1. Default-deny for unknown tools: a name this app does not recognize is refused outright,
 *      never silently forwarded to a generic handler. This also catches a tool name a future edit
 *      forgets to register here.
 *   2. Rate limiting: a sliding per-minute cap, both overall and per sensitive tool, so a model
 *      stuck in a loop -- or steered by a prompt injection from some external content -- cannot
 *      hammer the phone, contacts, GitHub, or any other integration with repeated automation
 *      calls. Read-only/device-convenience calls only count against the overall cap; the tighter
 *      per-tool cap applies only to [Tier.SENSITIVE] tools.
 *   3. Audit trail: every call -- allowed, rate-limited, or refused -- is appended to the shared
 *      log (MemoryManager.log) with its tier, so a later Audit Log feature has real data from day
 *      one.
 *
 * This file does not change what any existing tool does when it runs; it only decides whether the
 * call reaches that point at all.
 */
object ToolShield {

    /** Classification used for the audit trail and for which calls get the tighter rate cap.
     *  It is reporting/throttling metadata only -- it does not grant permission by itself. */
    enum class Tier { READ_ONLY, DEVICE_ACTION, SENSITIVE }

    /** Every tool name declared by Assistant.tools(), classified. Keep this list in sync with
     *  that function: a name missing here is treated as unknown and refused (see [gate]). */
    private val TIERS: Map<String, Tier> = buildMap {
        listOf(
            "list_apps", "security_scan", "get_weather", "web_search", "youtube_search",
            "show_on_earth", "health_check", "check_usage", "lab_check_web", "lab_scan_local",
            "repo_check_connection", "repo_list_repos", "repo_list_files", "repo_search_code",
            "repo_read_file", "system_check", "shizuku_check", "self_audit", "list_upgrades",
            "list_pending_sources", "threat_intel_lookup", "get_news"
        ).forEach { put(it, Tier.READ_ONLY) }
        listOf(
            "open_app", "close_app", "set_alarm", "set_timer", "flashlight", "open_settings",
            "wake_screen", "remember", "forget", "set_incognito", "stop_assistant",
            "shizuku_request_permission", "threat_intel_add_source", "deny_upgrade", "deny_source"
        ).forEach { put(it, Tier.DEVICE_ACTION) }
        listOf(
            "call_contact", "whatsapp_message", "send_sms", "lab_run_command",
            "run_phone_command", "confirm_phone_command", "repo_write_file", "repo_delete_file",
            "repo_create", "update_app", "agent_task", "research_upgrades", "approve_upgrade",
            "approve_source"
        ).forEach { put(it, Tier.SENSITIVE) }
    }

    sealed class Verdict {
        object Allow : Verdict()
        data class RateLimited(val message: String) : Verdict()
        data class UnknownTool(val message: String) : Verdict()
        data class KilledSwitch(val message: String) : Verdict()
    }

    private const val WINDOW_MS = 60_000L
    private const val GLOBAL_MAX_PER_MINUTE = 30
    private const val SENSITIVE_MAX_PER_MINUTE = 6

    private val lock = Any()
    private val globalCalls = ArrayDeque<Long>()
    private val perToolCalls = HashMap<String, ArrayDeque<Long>>()

    private fun prune(q: ArrayDeque<Long>, now: Long) {
        while (true) {
            val head = q.firstOrNull() ?: break
            if (now - head > WINDOW_MS) q.removeFirst() else break
        }
    }

    /**
     * Call once, right before dispatching [name] to its real handler -- never after. [memory] is
     * optional so this can be unit-tested without a MemoryManager/SharedPreferences instance; the
     * app itself should always pass its MemoryManager so the audit trail is real. [prefs] is
     * likewise optional for the same test reason; the app itself should always pass it so the Kill
     * Switch is actually checked.
     */
    fun gate(name: String, memory: MemoryManager? = null, prefs: SharedPreferences? = null): Verdict {
        if (prefs != null && KillSwitch.isActive(prefs)) {
            memory?.log("tool_blocked_kill_switch", name)
            return Verdict.KilledSwitch(KillSwitch.MESSAGE)
        }
        val tier = TIERS[name]
        if (tier == null) {
            memory?.log("tool_blocked_unknown", name)
            return Verdict.UnknownTool("\"$name\" is not a recognized tool, so it was not run.")
        }
        val now = System.currentTimeMillis()
        synchronized(lock) {
            prune(globalCalls, now)
            if (globalCalls.size >= GLOBAL_MAX_PER_MINUTE) {
                memory?.log("tool_rate_limited", "$name (global)")
                return Verdict.RateLimited("Too many automation actions in the last minute; please wait a bit before asking for more.")
            }
            if (tier == Tier.SENSITIVE) {
                val q = perToolCalls.getOrPut(name) { ArrayDeque() }
                prune(q, now)
                if (q.size >= SENSITIVE_MAX_PER_MINUTE) {
                    memory?.log("tool_rate_limited", name)
                    return Verdict.RateLimited("\"$name\" has run too many times in the last minute; please wait a bit and try again.")
                }
                q.addLast(now)
            }
            globalCalls.addLast(now)
        }
        memory?.log("tool_call", "$name:${tier.name}")
        return Verdict.Allow
    }

    /** Test-only: clears all counters so test cases don't leak rate-limit state into each other. */
    internal fun resetForTest() {
        synchronized(lock) { globalCalls.clear(); perToolCalls.clear() }
    }
}
