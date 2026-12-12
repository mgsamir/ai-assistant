package com.example.assistant

/** Shared approval queue for internet and repo suggestions. */
class UpgradeManager(private val memory: MemoryManager) {
    fun propose(title: String, reason: String, description: String, risk: String, location: String, source: String, patchPath: String = "", patchContent: String = ""): MemoryManager.Upgrade {
        require(listOf(title, reason, description, risk, location).all { it.isNotBlank() }) { "Upgrade proposal needs title, reason, description, risk and location." }
        require(source in setOf(SOURCE_INTERNET, SOURCE_REPO, SOURCE_BOTH))

        var t = title; var r = reason; var d = description; var status = "pending"
        // Learning & Memory Shield quarantine: a proposal born from (or partly from) the open internet
        // is scanned AGAIN here, field by field, as its own whole self -- separate from whatever
        // scanning the source text already went through on its way in (e.g. LearningWorker already
        // scans the page text and the brain's summary, but KnowledgeUpdater's raw search results never
        // went through PromptGuard at all until this check). A proposal with a hard-blocked field
        // (chat-template token, or 3+ instruction-like lines) is never stored anywhere -- not even
        // denied-and-kept -- so the owner is never shown it. Anything else from the internet is stored
        // CLEANED but held "quarantined": invisible to pending()/notifications/GitHubUpgrader until the
        // owner explicitly releases it himself from the Upgrades screen. A pure repo self-scan
        // (SOURCE_REPO) never touched the internet, so it still goes straight to pending as before.
        if (source != SOURCE_REPO) {
            val gt = PromptGuard.scan(title); val gr = PromptGuard.scan(reason); val gd = PromptGuard.scan(description)
            val hits = gt.hits + gr.hits + gd.hits
            if (hits.isNotEmpty()) memory.log("upgrade_quarantine_scan", "\"${title.take(80)}\": ${hits.joinToString(" | ")}")
            if (gt.blocked || gr.blocked || gd.blocked) {
                return MemoryManager.Upgrade(java.util.UUID.randomUUID().toString(), "", "", "", "", "", source, "denied")
            }
            t = gt.cleaned; r = gr.cleaned; d = gd.cleaned; status = "quarantined"
        }
        return memory.saveUpgrade(MemoryManager.Upgrade("", t.take(120), r.take(500), d.take(1200), risk.take(500), location.take(240), source, status, patchPath.take(240), patchContent.take(120_000)))
    }
    fun attachDraft(id: String, path: String, content: String) = memory.attachDraft(id, path, content)
    fun deny(id: String): Boolean { memory.updateUpgrade(id, "denied") ?: return false; memory.log("upgrade_denied", id); return true }
    fun approved(id: String): MemoryManager.Upgrade? {
        val proposal = memory.updateUpgrade(id, "approved") ?: return null
        memory.log("upgrade_approved", "${proposal.title}; approved by user via app at ${System.currentTimeMillis()}")
        return proposal
    }
    fun pending() = memory.pendingUpgrades()
    /** Internet-origin proposals, cleaned but held back from pending()/notifications/GitHubUpgrader. */
    fun quarantined() = memory.quarantinedUpgrades()
    /**
     * The owner's own explicit "I've looked at this" action from the Upgrades screen -- moves one
     * quarantined proposal into the normal pending queue, where the existing Approve/Deny flow (and
     * the Approval Gate on approve_upgrade) takes over exactly as it does for a repo-scan proposal.
     * This never executes anything itself; it only changes what the owner can see and approve next.
     */
    fun releaseFromQuarantine(id: String): Boolean {
        val released = memory.releaseFromQuarantine(id) ?: return false
        memory.log("upgrade_released_from_quarantine", "${released.title}; released by owner via app at ${System.currentTimeMillis()}")
        return true
    }

    companion object {
        const val SOURCE_INTERNET = "Learned from internet"
        const val SOURCE_REPO = "Found by repo scan"
        const val SOURCE_BOTH = "Internet and repo scan"

        /** Maps labels saved by older app versions to the current English labels. */
        fun normalizeSource(raw: String): String = when (raw) {
            "Internet se seekha" -> SOURCE_INTERNET
            "Repo scan se mila" -> SOURCE_REPO
            "dono" -> SOURCE_BOTH
            else -> raw
        }

        // --- Approval Gate: a real, separately-verified owner tap, never a caller-supplied flag ---
        // Same pattern as SecurityManager's CONFIRM-command gate for run_phone_command/confirm_phone_command.
        // A model/tool call (approve_upgrade) can claim anything it likes ("user approved it"); that claim
        // is NOT trusted here. The only way a pending approval becomes runnable is through
        // verifyUpgradeApproval(), which must be called ONLY from a real native on-screen AlertDialog tap
        // the owner physically made (see MainActivity.onUpgradeApprovalRequest) -- never from a model
        // tool-call handler, and never from GitHubUpgrader/Assistant directly.
        private data class PendingUpgradeApproval(val id: String, val createdAt: Long, @Volatile var verified: Boolean = false)
        private val pendingUpgradeApprovals = java.util.concurrent.ConcurrentHashMap<String, PendingUpgradeApproval>()
        private const val UPGRADE_CONFIRM_TTL_MS = 5 * 60 * 1000L // 5 minutes to tap "Approve" before it expires

        private fun isFreshUpgradeApproval(p: PendingUpgradeApproval): Boolean = System.currentTimeMillis() - p.createdAt <= UPGRADE_CONFIRM_TTL_MS

        private fun pruneUpgradeApprovals() {
            val now = System.currentTimeMillis()
            pendingUpgradeApprovals.entries.removeIf { now - it.value.createdAt > UPGRADE_CONFIRM_TTL_MS }
        }

        /** Registers (or refreshes) an unverified pending approval for this exact upgrade id. */
        fun requestUpgradeApproval(id: String) {
            pruneUpgradeApprovals()
            pendingUpgradeApprovals[id] = PendingUpgradeApproval(id, System.currentTimeMillis())
        }

        /**
         * Call ONLY from a real native UI confirmation (the "Approve" button of an on-screen AlertDialog
         * the owner physically tapped) -- never from a model tool-call handler. Marks this upgrade id as
         * owner-approved; consumeVerifiedUpgradeApproval() still has to be checked before anything runs,
         * and it will only succeed once.
         */
        fun verifyUpgradeApproval(id: String) {
            val existing = pendingUpgradeApprovals[id]
            if (existing != null) existing.verified = true
            else pendingUpgradeApprovals[id] = PendingUpgradeApproval(id, System.currentTimeMillis(), verified = true)
        }

        /** True exactly once: an un-expired, UI-verified approval exists for this id. Single-use. */
        fun consumeVerifiedUpgradeApproval(id: String): Boolean {
            val p = pendingUpgradeApprovals[id] ?: return false
            val ok = p.verified && isFreshUpgradeApproval(p)
            pendingUpgradeApprovals.remove(id)
            return ok
        }
    }
}
