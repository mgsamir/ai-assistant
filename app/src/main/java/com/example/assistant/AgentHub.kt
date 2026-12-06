package com.example.assistant

import android.content.Context
import android.content.SharedPreferences

/**
 * Multi-agent orchestration: splits one request between specialist agents and merges
 * their answers, instead of one general-purpose reply.
 *
 * This file adds NO new way to read data or run a command -- every agent below calls the
 * existing, already-gated helpers (Security.kt, ThreatIntel.kt, SelfAuditor.kt, SystemRunner.kt,
 * ScriptRunner.kt). A command that needs the user's on-screen "Yes" still goes through
 * SecurityManager's CONFIRM flow exactly as before; this layer only decides WHICH specialist(s)
 * answer a request and stitches their replies together. When a specialist notices something to
 * fix, it queues an UpgradeManager proposal (reusing SelfAuditor.submit) instead of changing
 * anything itself -- nothing applies until the user approves it from Upgrades.
 */
object AgentHub {
    data class AgentReply(val agent: String, val emoji: String, val text: String)

    /** [pendingConfirmCmd] is set only when LinuxAgent ran an explicit command that needs the
     *  user's on-screen confirmation -- the caller (Assistant.kt) raises that dialog, same as
     *  run_phone_command already does; this class never bypasses that gate. */
    class TaskResult(val replies: List<AgentReply>, val pendingConfirmCmd: String? = null) {
        fun merged(): String = if (replies.size == 1) replies[0].text
            else replies.joinToString("\n\n") { "${it.emoji} ${it.agent}\n${it.text}" }
    }

    enum class Which { SECURITY, LINUX, BOTH }

    private val securityHints = Regex("(?i)\\b(virus|malware|spy(ware)?|threat|vulnerab\\w*|phish\\w*|scam|suspicious|antivirus|audit|fake app|hacker)\\b")
    private val linuxHints = Regex("(?i)\\b(linux|terminal|shell|cli|battery|storage|free space|network|wifi|script|process|ps aux|df -h|uptime|installed apps?)\\b")
    private val runCmd = Regex("(?i)^\\s*(run|execute|chalao)\\s+(.+)$")

    /**
     * Which specialist(s) this request belongs to; BOTH only when it clearly touches both areas
     * (e.g. "scan for malware AND check my network"). A vague request with no keyword for either
     * area goes to the Linux Agent alone: its checks are cheap read-only facts, while the Security
     * Agent runs a full phone threat scan and must only run when the user asked for security.
     */
    fun classify(q: String): Which {
        val sec = securityHints.containsMatchIn(q)
        val lin = linuxHints.containsMatchIn(q)
        return when { sec && lin -> Which.BOTH; sec -> Which.SECURITY; else -> Which.LINUX }
    }

    /** Device/app threat checks, defensive threat-intel lookups and the repo self-audit -- all read-only. */
    private fun securityAgent(context: Context, prefs: SharedPreferences, selfAuditor: SelfAuditor, upgradeMgr: UpgradeManager, q: String): AgentReply {
        val sb = StringBuilder(Security.report(context))
        val hits = ThreatIntel.find(context, q, 2)
        if (hits.isNotEmpty()) {
            sb.append("\n\nRelated defensive notes:\n")
            hits.forEach { sb.append("- ${it.topic}: ${it.howItWorks.take(160)}\n") }
        }
        if (Regex("(?i)\\b(self.?audit|apna audit|code audit|repo audit)\\b").containsMatchIn(q)) {
            val report = selfAuditor.audit(SelfAuditor.githubReader(prefs))
            val proposal = try { selfAuditor.submit(report, upgradeMgr) } catch (_: Exception) { null }
            sb.append("\n\n").append(report.render())
            if (proposal != null) sb.append("\n\nAn upgrade request was added to Upgrades for your review.")
        }
        return AgentReply("Security Agent", "🛡️", sb.toString().trim())
    }

    /** Read-only phone/system facts, saved-script status, and (only on an explicit "run ..."
     *  request) the SAME gated command path run_phone_command already uses. */
    private fun linuxAgent(context: Context, sysRunner: SystemRunner, q: String): Pair<AgentReply, String?> {
        val explicit = runCmd.find(q)?.groupValues?.get(2)?.trim()
        if (explicit != null) {
            val r = sysRunner.runLocal(explicit)
            val needsConfirm = r.level == SecurityManager.Level.CONFIRM
            return AgentReply("Linux Agent", "🐧", r.output) to (if (needsConfirm) explicit else null)
        }
        val sb = StringBuilder()
        sb.append(sysRunner.battery().output).append('\n')
        sb.append(sysRunner.network().output).append('\n')
        sb.append(sysRunner.storage().output)
        val scripts = try { ScriptRunner.list(context) } catch (_: Exception) { emptyList() }
        if (scripts.isNotEmpty()) sb.append("\n\nYour saved scripts: ").append(scripts.joinToString(", ") { "${it.name} (${it.status})" })
        return AgentReply("Linux Agent", "🐧", sb.toString().trim()) to null
    }

    /** Runs whichever specialist(s) the request needs and merges their answers into one TaskResult. */
    fun run(context: Context, prefs: SharedPreferences, selfAuditor: SelfAuditor, upgradeMgr: UpgradeManager, sysRunner: SystemRunner, q: String): TaskResult {
        val which = classify(q)
        val replies = mutableListOf<AgentReply>()
        var confirmCmd: String? = null
        if (which == Which.SECURITY || which == Which.BOTH) replies += securityAgent(context, prefs, selfAuditor, upgradeMgr, q)
        if (which == Which.LINUX || which == Which.BOTH) {
            val (reply, confirm) = linuxAgent(context, sysRunner, q)
            replies += reply
            confirmCmd = confirm
        }
        return TaskResult(replies, confirmCmd)
    }
}
