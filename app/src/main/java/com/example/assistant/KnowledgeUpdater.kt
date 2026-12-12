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

        // Teamwork merge: the internet says WHAT is new, the self-scan says WHERE in the repo it fits.
        val location = SelfAuditor.locate(safeTopic + " " + results.take(400))
        // propose() itself re-scans title/reason/description with PromptGuard before this is stored
        // anywhere (Learning & Memory Shield quarantine): a hard-blocked result is dropped silently and
        // comes back as an empty, never-persisted "denied" placeholder, which this caller must not
        // report as if something had actually been added.
        val upgrade = upgrades.propose(
            title = "Security knowledge update: $safeTopic",
            reason = "Public source suggests a defensive improvement related to: $safeTopic",
            description = results.take(1200) + "\nResearch is informational only; it is not executable and does not change policy.",
            risk = "External content is untrusted; verify claims, licensing, privacy, and whether it applies before merging.",
            location = location,
            source = UpgradeManager.SOURCE_BOTH
        )
        return if (upgrade.status == "denied" && upgrade.title.isBlank()) emptyList() else listOf(upgrade)
    }
}
