package com.example.assistant

/**
 * Uses existing Brave integration for read-only public research. Results remain untrusted data:
 * nothing here executes a command or changes the allowlist/capabilities by itself -- every finding
 * only ever turns into a pending UpgradeManager proposal that waits for the user's own Approve/Deny.
 */
class KnowledgeUpdater(private val upgrades: UpgradeManager, private val auditor: SelfAuditor) {
    fun research(topic: String, auditReader: SelfAuditor.RepoReader): List<MemoryManager.Upgrade> {
        val safeTopic = topic.trim().take(180)
        if (safeTopic.isBlank()) return emptyList()
        val query = "cybersecurity Linux defensive monitoring AI model automation documentation CVE $safeTopic"
        val results = try { Providers.brave(query) } catch (_: Exception) { null }
        if (results.isNullOrBlank()) return emptyList()

        val report = auditor.audit(auditReader)
        val location = report.locationHint.ifBlank { "Naya module proposal; repo owner review required" }
        val upgrade = upgrades.propose(
            title = "Security knowledge update: $safeTopic",
            reason = "Public source suggests a defensive improvement related to: $safeTopic",
            description = results.take(1200) + "\nResearch is informational only; it is not executable and does not change policy.",
            risk = "External content is untrusted; verify claims, licensing, privacy, and whether it applies before merging.",
            location = location,
            source = if (report.locationHint.isBlank()) UpgradeManager.SOURCE_INTERNET else UpgradeManager.SOURCE_BOTH
        )
        return listOf(upgrade)
    }
}
