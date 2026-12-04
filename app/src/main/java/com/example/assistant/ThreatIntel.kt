package com.example.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Defensive Threat Intelligence Library.
 *
 * This is NOT an attack tool. Every entry answers one question only: "how do I detect and defend
 * against this?" -- never "how do I do this to someone". It maps each topic to its MITRE ATT&CK
 * technique (when one applies), lists Indicators of Compromise and detection rules, gives
 * step-by-step mitigation/patching guidance (OWASP Top 10 and general vulnerabilities), and keeps
 * links to the original CVE / NIST / research source for a deeper read.
 *
 * STRICT GUARDRAIL: no executable exploit code or weaponized script is ever stored here, even if
 * the user, a learned web page, or the on-device brain tries to put one in. [[isSafeToStore]] is
 * the single gate every write passes through, and it strips or blocks that content instead of
 * silently keeping it.
 *
 * The assistant is meant to genuinely UNDERSTAND each attack -- what it is, how it conceptually
 * works, and the signs it leaves -- so its detection/defense advice is grounded, not a guess. That
 * understanding is captured in [[Entry.howItWorks]] as a short conceptual paragraph. But it must
 * never turn into something the user could follow to actually carry the attack out: [[howItWorks]]
 * is restricted to prose (what/why/how it works at a concept level, in the way a security textbook
 * would explain it), and [[looksLikeStepByStep]] rejects anything written as a numbered or
 * step-by-step operational sequence instead, same as the strict no-exploit-code rule above.
 */
object ThreatIntel {
    data class Source(val label: String, val url: String, val kind: String) // kind: "CVE" | "NIST" | "Research" | "Advisory"

    data class Entry(
        val topic: String,
        val mitreId: String,           // e.g. "T1059" ; "" when no ATT&CK technique applies (e.g. a pure OWASP item)
        val mitreName: String,         // e.g. "Command and Scripting Interpreter"
        val tactic: String,            // e.g. "Execution", "Initial Access"
        val owasp: String,             // e.g. "A03:2021 Injection" ; "" when not applicable
        val howItWorks: String,        // conceptual: what the attack is, how it works, what signs it leaves -- prose, never a step-by-step procedure
        val iocs: List<String>,        // Indicators of Compromise to look for
        val detectionRules: List<String>, // what to watch/log/alert on (descriptive, not executable)
        val mitigation: List<String>,  // step-by-step defensive/patching actions
        val sources: List<Source>,
        val updatedAt: Long
    ) {
        fun render(): String {
            val b = StringBuilder()
            b.append("## ").append(topic).append('\n')
            if (mitreId.isNotBlank()) b.append("MITRE ATT&CK: ").append(mitreId).append(" - ").append(mitreName)
                .append(if (tactic.isNotBlank()) " (Tactic: $tactic)" else "").append('\n')
            if (owasp.isNotBlank()) b.append("OWASP: ").append(owasp).append('\n')
            if (howItWorks.isNotBlank()) b.append("\nWhat it is / how it works: ").append(howItWorks).append('\n')
            if (iocs.isNotEmpty()) b.append("\nIndicators of Compromise:\n").append(iocs.joinToString("\n") { "- $it" }).append('\n')
            if (detectionRules.isNotEmpty()) b.append("\nDetection:\n").append(detectionRules.joinToString("\n") { "- $it" }).append('\n')
            if (mitigation.isNotEmpty()) b.append("\nMitigation / Patching:\n").append(mitigation.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n")).append('\n')
            if (sources.isNotEmpty()) b.append("\nSources:\n").append(sources.joinToString("\n") { "- [${it.kind}] ${it.label}: ${it.url}" })
            return b.toString().trim()
        }
    }

    private const val FILE = "threat_intel.json"
    private const val MAX_ENTRIES = 1000
    private val lock = Any()

    private fun file(c: Context) = java.io.File(c.filesDir, FILE)

    // ---------- guardrail: never store executable exploit code or weaponized scripts ----------
    /** Patterns that mark a code block as an executable attack payload rather than a description. */
    private val EXPLOIT_MARKERS = Regex(
        "(?i)(reverse[_ -]?shell|bind[_ -]?shell|msfvenom|meterpreter|shellcode|/bin/sh\\s*-i|nc\\s+-e\\s|" +
        "payload\\s*=|exploit\\s*\\(|os\\.system\\s*\\(|subprocess\\.(Popen|call|run)\\s*\\(.*sh|" +
        "socket\\.connect\\s*\\(.{0,40}\\)\\s*;?\\s*(os\\.dup2|exec)|base64\\.b64decode\\(.{20,}\\)\\s*\\)|" +
        "SELECT\\s.+\\sFROM\\s.+\\sUNION\\s|<script>.*document\\.cookie|DROP\\s+TABLE)"
    )

    /** True if the text contains no fenced code block flagged as an exploit/weaponized script. */
    fun isSafeToStore(text: String): Boolean =
        !Regex("```[\\s\\S]*?```").findAll(text).any { EXPLOIT_MARKERS.containsMatchIn(it.value) } &&
            !EXPLOIT_MARKERS.containsMatchIn(text.replace(Regex("```[\\s\\S]*?```"), ""))

    /** Removes any exploit-flagged code fence, replacing it with a visible notice, instead of silently keeping it. */
    fun sanitize(text: String): String = Regex("```[\\s\\S]*?```").replace(text) { m ->
        if (EXPLOIT_MARKERS.containsMatchIn(m.value)) "[executable code removed: this library never stores exploit code or weaponized scripts]" else m.value
    }

    // Two or more numbered/"Step N" lines in a row reads as an operational procedure, not a concept
    // explanation. NOTE: these intentionally avoid putting an escaped '.', ')' or ':' inside a
    // character class like "[.\)]" -- that compiled fine with the JVM's regex engine (so a JVM unit
    // test wouldn't have caught it) but crashed app startup on a real phone with
    // PatternSyntaxException ("Incorrect Unicode property"), because Android's ICU-based regex
    // engine parses that construct differently. Every alternative here is spelled out as its own
    // escaped literal instead, the same style already used safely by EXPLOIT_MARKERS above.
    private val NUMBERED_STEP_LINE = Regex("(?m)^\\s*\\(?\\d+(?:\\.|\\)|:)\\s+\\S")
    private val WORD_STEP_LINE = Regex("(?im)^\\s*step\\s*\\d+\\s*(?:\\.|\\)|:)\\s+\\S")

    /**
     * [[Entry.howItWorks]] must stay a conceptual explanation (what the attack is, how it works,
     * what signs it leaves), never a numbered sequence of actions someone could follow to carry it
     * out. True means the text reads like such a step-by-step procedure and must be rejected.
     */
    fun looksLikeStepByStep(text: String): Boolean =
        NUMBERED_STEP_LINE.findAll(text).count() + WORD_STEP_LINE.findAll(text).count() >= 2

    // ---------- storage ----------
    private fun readAll(c: Context): MutableList<Entry> {
        val f = file(c)
        if (!f.exists()) return mutableListOf()
        return try {
            val a = JSONArray(f.readText())
            (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { fromJson(it) } }.toMutableList()
        } catch (_: Exception) { mutableListOf() }
    }

    private fun writeAll(c: Context, items: List<Entry>) {
        val a = JSONArray()
        items.forEach { a.put(toJson(it)) }
        val tmp = java.io.File(c.filesDir, "$FILE.tmp")
        tmp.writeText(a.toString())
        tmp.renameTo(file(c))
    }

    private fun toJson(e: Entry) = JSONObject()
        .put("topic", e.topic).put("mitreId", e.mitreId).put("mitreName", e.mitreName).put("tactic", e.tactic)
        .put("owasp", e.owasp).put("howItWorks", e.howItWorks).put("iocs", JSONArray(e.iocs)).put("detection", JSONArray(e.detectionRules))
        .put("mitigation", JSONArray(e.mitigation))
        .put("sources", JSONArray(e.sources.map { JSONObject().put("label", it.label).put("url", it.url).put("kind", it.kind) }))
        .put("at", e.updatedAt)

    private fun fromJson(o: JSONObject): Entry {
        fun arr(k: String) = (0 until o.optJSONArray(k)?.length().let { it ?: 0 }).map { o.getJSONArray(k).getString(it) }
        val srcArr = o.optJSONArray("sources")
        val sources = (0 until (srcArr?.length() ?: 0)).mapNotNull { i ->
            srcArr?.optJSONObject(i)?.let { Source(it.optString("label"), it.optString("url"), it.optString("kind")) }
        }
        return Entry(o.optString("topic"), o.optString("mitreId"), o.optString("mitreName"), o.optString("tactic"),
            o.optString("owasp"), o.optString("howItWorks"), arr("iocs"), arr("detection"), arr("mitigation"), sources, o.optLong("at"))
    }

    /**
     * Adds or updates an entry. Every piece of free text passes through [[sanitize]] first, and the
     * whole entry is rejected (not just trimmed) if it is still unsafe after sanitizing -- this is the
     * strict guardrail: no exploit code or weaponized script is ever kept, by construction.
     */
    fun upsert(c: Context, e: Entry): Boolean = synchronized(lock) {
        val clean = e.copy(
            howItWorks = sanitize(e.howItWorks),
            mitigation = e.mitigation.map { sanitize(it) },
            detectionRules = e.detectionRules.map { sanitize(it) },
            iocs = e.iocs.map { sanitize(it) },
            updatedAt = System.currentTimeMillis()
        )
        val combined = clean.topic + " " + clean.howItWorks + " " + clean.mitigation.joinToString(" ") + " " + clean.detectionRules.joinToString(" ")
        if (!isSafeToStore(combined)) return@synchronized false
        // The concept must stay a concept, never a procedure someone could follow step by step.
        if (looksLikeStepByStep(clean.howItWorks)) return@synchronized false
        val all = readAll(c)
        val i = all.indexOfFirst { it.topic.equals(clean.topic, true) || (clean.mitreId.isNotBlank() && it.mitreId == clean.mitreId) }
        if (i >= 0) {
            val old = all[i]
            all[i] = clean.copy(sources = (old.sources + clean.sources).distinctBy { it.url })
        } else all += clean
        writeAll(c, all.take(MAX_ENTRIES))
        true
    }

    /** Attaches a research paper / CVE / NIST guideline link to an existing (or new, title-only) entry. */
    fun addSource(c: Context, topic: String, source: Source): Boolean = synchronized(lock) {
        val all = readAll(c)
        val i = all.indexOfFirst { it.topic.equals(topic, true) }
        if (i >= 0) {
            all[i] = all[i].copy(sources = (all[i].sources + source).distinctBy { it.url }, updatedAt = System.currentTimeMillis())
        } else all += Entry(topic, "", "", "", "", "", emptyList(), emptyList(), emptyList(), listOf(source), System.currentTimeMillis())
        writeAll(c, all)
        true
    }

    fun byMitreId(c: Context, id: String): Entry? = synchronized(lock) {
        readAll(c).firstOrNull { it.mitreId.equals(id.trim(), true) }
    }

    /** Fuzzy lookup by topic, MITRE ID or OWASP code -- what the chat tool and the UI both use. */
    fun find(c: Context, query: String, limit: Int = 3): List<Entry> = synchronized(lock) {
        val q = query.trim().lowercase()
        if (q.isBlank()) return@synchronized emptyList()
        val terms = q.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 2 }.toSet()
        readAll(c).map { e ->
            val hay = (e.topic + " " + e.mitreId + " " + e.mitreName + " " + e.owasp + " " + e.tactic).lowercase()
            val score = (if (hay.contains(q)) 5 else 0) + terms.count { hay.contains(it) }
            score to e
        }.filter { it.first > 0 }.sortedByDescending { it.first }.take(limit).map { it.second }
    }

    fun all(c: Context): List<Entry> = synchronized(lock) { readAll(c) }
    fun count(c: Context): Int = synchronized(lock) { readAll(c).size }

    /** First-run seed: core MITRE ATT&CK techniques and OWASP Top 10 items relevant to a phone/home-network defender. */
    fun seedIfEmpty(c: Context) {
        if (count(c) > 0) return
        val now = System.currentTimeMillis()
        val seeds = listOf(
            Entry("Command and Scripting Interpreter", "T1059", "Command and Scripting Interpreter", "Execution", "",
                "An attacker who has gained some foothold uses a command shell or scripting language already present on the device (sh, Python, PowerShell, etc.) to run further commands, instead of writing a custom program -- this blends in with normal system activity and is harder to spot than an obviously malicious app.",
                emptyList(),
                listOf("Unexpected shell/Termux process spawned by an app that normally has no shell access.",
                    "A script running from a Downloads or cache folder rather than the app's own install path.",
                    "Elevated privilege requests right after a script runs."),
                listOf("Review `run_phone_command` / shell history for scripts from untrusted sources before running them.",
                    "Keep apps updated so known interpreter-abuse bugs are patched.",
                    "Disable or restrict Developer Options and ADB over network when not actively developing.",
                    "Only install apps from the Play Store or sources you trust."),
                listOf(Source("MITRE ATT&CK T1059", "https://attack.mitre.org/techniques/T1059/", "Research")), now),
            Entry("Phishing", "T1566", "Phishing", "Initial Access", "",
                "A message, call or page impersonates someone the target trusts (a bank, a boss, a known service) to create urgency or fear, so the target hands over a credential, OTP or payment, or opens a malicious link/attachment -- it exploits trust and urgency rather than any technical flaw.",
                emptyList(),
                listOf("A message urging urgent action (account suspended, prize won, OTP needed) from an unknown or spoofed sender.",
                    "A link whose visible text does not match its real domain.",
                    "A request for an OTP, password or bank PIN over SMS/WhatsApp/email."),
                listOf("Never share an OTP or password with anyone, including someone claiming to be your bank.",
                    "Check the real link target before tapping (long-press to preview the URL).",
                    "Enable spam/phishing protection in Gmail/Messages and report suspicious senders.",
                    "Turn on 2-factor authentication so a leaked password alone is not enough."),
                listOf(Source("MITRE ATT&CK T1566", "https://attack.mitre.org/techniques/T1566/", "Research")), now),
            Entry("Stalkerware / spyware on a personal phone", "T1430", "Location Tracking / Spyware", "Collection", "",
                "An app with broad permissions (accessibility, device admin, notification access, location) is installed, often by someone with physical access, and quietly forwards the phone's location, messages or activity to another person -- it works by abusing legitimate Android permissions rather than any exploit.",
                emptyList(),
                listOf("Unknown app with device admin, accessibility or notification-access permission you did not grant.",
                    "Battery draining fast, phone warm when idle, or data usage from an unfamiliar app.",
                    "An app hidden from the launcher but visible in Settings > Apps."),
                listOf("Run this assistant's security_scan regularly to list apps with suspicious permission combinations.",
                    "Check Settings > Apps > Special access > Device admin apps / Accessibility / Notification access for anything unrecognized.",
                    "Keep Google Play Protect turned on.",
                    "If stalkerware is suspected, change important account passwords from a different, trusted device first."),
                listOf(Source("MITRE ATT&CK T1430", "https://attack.mitre.org/techniques/T1430/", "Research")), now),
            Entry("Brute Force (password/PIN guessing)", "T1110", "Brute Force", "Credential Access", "",
                "An attacker repeatedly guesses passwords or PINs -- either every combination, or a list of commonly-used/leaked passwords -- against a login that doesn't limit attempts, relying on volume rather than any secret knowledge of the real password.",
                emptyList(),
                listOf("Repeated failed login attempts in a short time in router/server/app logs.",
                    "A login success right after many failures from the same or a changing IP."),
                listOf("Rate-limit and lock accounts after a few failed attempts (most routers and services support this).",
                    "Use long, unique passwords and a password manager instead of simple PINs.",
                    "Enable 2-factor authentication wherever available."),
                listOf(Source("MITRE ATT&CK T1110", "https://attack.mitre.org/techniques/T1110/", "Research")), now),
            Entry("Ransomware", "T1486", "Data Encrypted for Impact", "Impact", "",
                "Malware that has already gained access encrypts the victim's files in place using strong encryption, then demands payment for the decryption key -- it doesn't need to steal the data, only to deny the owner access to their own copy.",
                emptyList(),
                listOf("Many files suddenly renamed with a strange new extension.",
                    "A ransom note file appearing in multiple folders.",
                    "Unusually high disk read/write activity with no normal explanation."),
                listOf("Keep regular offline/cloud backups of important files so you never have to pay a ransom.",
                    "Keep the OS and apps patched; most ransomware uses known, fixed vulnerabilities.",
                    "Don't open unexpected attachments or run unverified installers."),
                listOf(Source("MITRE ATT&CK T1486", "https://attack.mitre.org/techniques/T1486/", "Research")), now),
            Entry("Network Service Discovery / Port Scanning", "T1046", "Network Service Discovery", "Discovery", "",
                "An attacker probes a range of IP addresses and ports to find which network services are running and reachable, mapping out possible entry points before attempting anything further -- it is reconnaissance, not an attack on its own.",
                emptyList(),
                listOf("A burst of connection attempts to many ports on one device in a short time, visible in router logs.",
                    "Repeated SYN packets with no completed connection."),
                listOf("Check your router's connected-devices and firewall logs periodically for unfamiliar scanning activity.",
                    "Close/disable unused services and ports on devices on your home network.",
                    "Keep router firmware updated and change the default admin password."),
                listOf(Source("MITRE ATT&CK T1046", "https://attack.mitre.org/techniques/T1046/", "Research")), now),
            Entry("Insecure home Wi-Fi configuration", "", "", "", "A05:2021 Security Misconfiguration",
                "A router left on factory-default settings (default admin password, outdated encryption, remote admin left open) gives anyone nearby -- or in some cases over the internet -- an easy way onto the home network, without needing to break anything technically.",
                listOf("Router still using its default admin username/password.", "Wi-Fi using WEP or WPA (not WPA2/WPA3)."),
                listOf("Check router admin page for default-credential or outdated-firmware warnings."),
                listOf("Change the router's default admin password immediately.",
                    "Use WPA2 or WPA3 encryption, never WEP or an open network.",
                    "Keep router firmware updated; enable automatic updates if available.",
                    "Turn off remote/WAN administration unless you specifically need it."),
                listOf(Source("OWASP Top 10 2021 - A05", "https://owasp.org/Top10/A05_2021-Security_Misconfiguration/", "NIST")), now),
            Entry("Injection (SQL/command injection)", "T1190", "Exploit Public-Facing Application", "Initial Access", "A03:2021 Injection",
                "User-supplied input is concatenated directly into a database query or system command instead of being treated as plain data, so a specially crafted input can change what the query or command actually does -- the flaw is in trusting input, not in any single piece of malicious code.",
                listOf("Unusual database errors or query patterns in application logs.", "Unexpected OS command execution from a web app process."),
                listOf("Log and alert on application errors that mention SQL syntax from user input fields."),
                listOf("Use parameterized queries / prepared statements, never string-concatenated SQL.",
                    "Validate and sanitize all user input on the server side.",
                    "Apply the least-privilege principle to database accounts used by apps."),
                listOf(Source("OWASP Top 10 2021 - A03", "https://owasp.org/Top10/A03_2021-Injection/", "NIST")), now),
            Entry("Broken Access Control", "", "", "", "A01:2021 Broken Access Control",
                "An application checks that a user is logged in, but doesn't properly check that they're allowed to see or change the specific record being requested -- so changing an ID in a URL or request can expose another user's data without needing any password or exploit.",
                listOf("A user able to reach another user's data by changing an ID in a URL or request."),
                listOf("Log and review access-denied events and unusual object-ID access patterns."),
                listOf("Enforce access checks on the server for every request, never trust the client.",
                    "Deny by default; grant only the specific access a role needs.",
                    "Test authorization boundaries after every change to roles/permissions."),
                listOf(Source("OWASP Top 10 2021 - A01", "https://owasp.org/Top10/A01_2021-Broken_Access_Control/", "NIST")), now),
            Entry("Cryptographic Failures", "", "", "", "A02:2021 Cryptographic Failures",
                "Sensitive data is stored or transmitted without proper encryption, or with a weak/outdated algorithm, so anyone who can read the storage or intercept the traffic can read the data directly -- the failure is in how the data was protected, not in a separate attack technique.",
                listOf("Sensitive data (passwords, tokens) found in plain text in logs, storage or network capture."),
                listOf("Review traffic/storage for plaintext secrets; monitor for use of deprecated ciphers (e.g. MD5, SHA1, RC4)."),
                listOf("Encrypt sensitive data at rest (e.g. Android Keystore/EncryptedSharedPreferences) and in transit (TLS).",
                    "Never hardcode secrets or API keys in source code.",
                    "Use current, vetted algorithms and key lengths; avoid rolling your own crypto."),
                listOf(Source("OWASP Top 10 2021 - A02", "https://owasp.org/Top10/A02_2021-Cryptographic_Failures/", "NIST")), now),
            Entry("Vulnerable and Outdated Components", "", "", "", "A06:2021 Vulnerable and Outdated Components",
                "A library, framework or OS component with a publicly known vulnerability (a CVE) is left in use past the point a fix was released, so an attacker only needs to recognize the outdated version and apply a known, already-published technique against it.",
                listOf("A library/dependency with a known CVE still in use past its disclosure date."),
                listOf("Periodically check dependency versions against the National Vulnerability Database."),
                listOf("Keep all libraries, the OS and the app itself updated to the latest supported version.",
                    "Remove unused dependencies and features to shrink the attack surface.",
                    "Subscribe to security advisories (e.g. CISA, vendor bulletins) for components you rely on."),
                listOf(Source("OWASP Top 10 2021 - A06", "https://owasp.org/Top10/A06_2021-Vulnerable_and_Outdated_Components/", "NIST"),
                    Source("NVD - National Vulnerability Database", "https://nvd.nist.gov/", "NIST"))
                , now)
        )
        seeds.forEach { upsert(c, it) }
    }
}
