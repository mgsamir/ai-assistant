package com.example.assistant

/** READ-ONLY repository audit through an injected reader; cannot write files or policies. */
class SelfAuditor(private val memory: MemoryManager) {
    interface RepoReader { fun read(path: String): String? }
    data class Report(val createdAt: Long, val findings: List<String>, val locationHint: String, val issues: Int = 0) {
        fun render(): String {
            val date = java.text.SimpleDateFormat("d MMM yyyy, h:mm a", java.util.Locale.ENGLISH).format(java.util.Date(createdAt))
            return (listOf("Self-audit: $date") + findings.map { "• $it" }).joinToString("\n")
        }
    }

    fun shouldRun(now: Long = System.currentTimeMillis(), lastRun: Long): Boolean = lastRun == 0L || now - lastRun >= 7L * 24 * 60 * 60 * 1000

    fun audit(reader: RepoReader): Report {
        val base = "app/src/main/java/com/example/assistant/"
        val inspect = listOf(base + "Assistant.kt", base + "SecurityManager.kt", base + "ModelRouter.kt", base + "MemoryManager.kt",
            base + "SystemRunner.kt", base + "MainActivity.kt", base + "LearningWorker.kt", base + "Brain.kt",
            "app/src/main/AndroidManifest.xml", "app/build.gradle", "core/security.py", "core/runner.py", "core/server.py",
            "app/src/test/java/com/example/assistant/SecurityManagerTest.kt", "app/src/test/java/com/example/assistant/ModelRouterTest.kt")
        val files = inspect.associateWith { path -> try { reader.read(path) } catch (_: Exception) { null } }
        val issues = mutableListOf<String>()
        val ok = mutableListOf<String>()

        files.filterValues { it == null }.keys.forEach { issues += "$it: could not be read (missing file or no access)." }
        fun f(name: String) = files[base + name]

        // 1. Security guardrail still in place
        f("SecurityManager.kt")?.let { s ->
            listOf("rm", "sudo", "mkfs", "dd").filterNot { Regex("\"$it\"").containsMatchIn(s) }
                .takeIf { it.isNotEmpty() }?.let { issues += "SecurityManager.kt: never-allowed list no longer mentions ${it.joinToString()}." }
            if (!s.contains("shellMeta")) issues += "SecurityManager.kt: shell-symbol filter not found."
            if (!s.contains("targetsAllowlist")) issues += "SecurityManager.kt: network target allowlist not found."
            else ok += "Security guardrail (allowlist, shell filter, network targets) is in place."
        }
        // 2. Python lab server matches the phone's rules
        files["core/security.py"]?.let { py ->
            val phoneSafe = f("SecurityManager.kt")?.let { Regex("safeCommands = setOf\\(([^)]*)\\)").find(it)?.groupValues?.get(1) } ?: ""
            val phoneCmds = Regex("\"(\\w+)\"").findAll(phoneSafe).map { it.groupValues[1] }.toSet()
            val missing = phoneCmds.filterNot { py.contains("\"$it\"") || py.contains("'$it'") }
            if (missing.isNotEmpty()) issues += "core/security.py: rules differ from the phone (not listed there: ${missing.joinToString()})."
        }
        // 3. Tests exist for the guardrail and router
        if (files["app/src/test/java/com/example/assistant/SecurityManagerTest.kt"] == null) issues += "No unit tests found for SecurityManager."
        // 4. Self-learning wired up
        val main = f("MainActivity.kt")
        if (main != null && !main.contains("LearningScheduler.ensure")) issues += "MainActivity.kt: nightly self-learning is never scheduled."
        if (f("Assistant.kt")?.contains("KnowledgeLibrary.relevant") == false) issues += "Assistant.kt: answers do not use the Knowledge Library."
        // 5. App UI text must be standard English (owner's rule)
        if (main != null) {
            val hinglish = Regex("text\\s*=\\s*\"([^\"]*\\b(karo|hai|nahi|chal raha|daalo|dabao|chuno|hatao)\\b[^\"]*)\"", RegexOption.IGNORE_CASE)
                .findAll(main).map { it.groupValues[1].take(50) }.distinct().take(5).toList()
            if (hinglish.isNotEmpty()) issues += "MainActivity.kt: non-English UI text found: " + hinglish.joinToString(" | ") { "\"$it\"" }
        }
        // 6. Manifest and build sanity
        files["app/src/main/AndroidManifest.xml"]?.let { m ->
            if (m.contains("android:allowBackup=\"true\"")) issues += "AndroidManifest.xml: allowBackup is on; private data could be copied off the phone."
            if (m.contains("usesCleartextTraffic=\"true\"")) issues += "AndroidManifest.xml: plain HTTP traffic is allowed."
        }
        files["app/build.gradle"]?.let { g ->
            Regex("targetSdk\\s+(\\d+)").find(g)?.groupValues?.get(1)?.toIntOrNull()?.let { if (it < 34) issues += "app/build.gradle: targetSdk $it is old." }
        }
        // 7. Leftover markers
        val todos = files.values.filterNotNull().sumOf { Regex("\\b(TODO|FIXME)\\b").findAll(it).count() }
        if (todos > 0) issues += "$todos TODO/FIXME notes left in the code."

        val findings = if (issues.isEmpty()) ok + "No problems found in the checked files." else issues + ok
        val report = Report(System.currentTimeMillis(), findings, "Files listed in each finding", issues.size)
        memory.log("self_audit", report.render().take(800))
        return report
    }

    /** One merged request for all real problems found (empty audit = nothing to ask). */
    fun submit(report: Report, upgrades: UpgradeManager): MemoryManager.Upgrade? {
        if (report.issues == 0) return null
        return upgrades.propose(
            "Fix ${report.issues} self-audit finding(s)",
            "The weekly self-scan of the assistant's own code found problems.",
            report.render(),
            "Fixes touch existing code; review the pull request carefully before merging.",
            report.locationHint,
            UpgradeManager.SOURCE_REPO
        )
    }

    companion object {
        private const val BASE = "app/src/main/java/com/example/assistant/"

        /**
         * Where in the repo an idea fits (the "where" half of a merged upgrade request).
         * If nothing matches clearly, suggests a new file -- approval is still the user's.
         */
        fun locate(idea: String): String {
            val t = idea.lowercase()
            val map = listOf(
                listOf("command", "allowlist", "permission", "guardrail", "block") to "SecurityManager.kt",
                listOf("model", "llm", "router", "gemini", "groq", "openrouter") to "ModelRouter.kt",
                listOf("memory", "remember", "context", "history") to "MemoryManager.kt",
                listOf("linux", "process", "battery", "storage", "network", "wifi", "port", "monitor") to "SystemRunner.kt",
                listOf("learn", "feed", "rss", "youtube", "knowledge", "news") to "LearningWorker.kt",
                listOf("on-device", "offline", "brain", "litert", "mediapipe") to "Brain.kt",
                listOf("malware", "app scan", "virus", "phishing", "harmful app") to "Security.kt",
                listOf("upgrade", "self-update", "pull request") to "GitHubUpgrader.kt"
            )
            val hit = map.maxByOrNull { (words, _) -> words.count { t.contains(it) } }
            return if (hit != null && hit.first.any { t.contains(it) }) BASE + hit.second + " (or a new helper next to it)"
            else BASE + "<NewFeature>.kt (new file suggested by self-scan)"
        }

        /**
         * Read-only reader for the repo's "main" branch. Uses the saved GitHub token when there is one;
         * otherwise reads the public repo directly (no token or API key needed), so the weekly
         * self-scan works for everyone.
         */
        fun githubReader(prefs: android.content.SharedPreferences): RepoReader = object : RepoReader {
            override fun read(path: String): String? {
                val r = try { GitHub.readFile(prefs, path, ref = GitHub.BASE_BRANCH) } catch (_: Exception) { null }
                if (r != null && r.ok) return r.text
                if (path.contains("..") || path.startsWith("/")) return null
                return WebReader.get("https://raw.githubusercontent.com/mgsamir/ai-assistant/main/$path", 2_000_000)
            }
        }
    }
}
