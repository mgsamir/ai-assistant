package com.example.assistant

import java.io.File
import java.net.Inet4Address
import java.net.InetAddress

/** Local policy gate. Unknown actions are BLOCKED; learning never changes this policy. */
object SecurityManager {
    enum class Level { SAFE, CONFIRM, BLOCKED }
    data class Decision(val level: Level, val reason: String, val command: List<String> = emptyList())

    private val shellMeta = setOf(';', '&', '|', '`', '$', '(', ')', '<', '>', '\n', '\r')
    private val safeCommands = setOf("ls", "df", "uptime", "ss", "ping", "traceroute", "nmap", "cat", "head", "tail", "grep", "stat", "du", "file", "wc")
    private val confirmCommands = setOf("pm", "am", "kill", "cp", "mv", "mkdir")
    private val pathCommands = setOf("ls", "cat", "head", "tail", "grep", "stat", "du", "file", "wc")
    /** CONFIRM-level commands that touch files: every path operand (source AND destination) must stay inside the approved roots. */
    private val confirmPathCommands = setOf("cp", "mv", "mkdir")
    private const val MAX_PING_COUNT = 10
    private val secretNames = setOf(".ssh", ".env", "id_rsa", "id_ed25519", "id_ecdsa", "id_dsa", "authorized_keys", "private.key")

    // --- CONFIRM-level gate: a real, separately-verified user approval, never a caller-supplied flag ---
    // A model/tool call can claim anything it likes ("user said yes"); that claim is NOT trusted here.
    // The only way a pending CONFIRM command becomes runnable is through verifyConfirmation(), which is
    // meant to be called ONLY from a native Android UI action (an on-screen Yes/No dialog tap captured
    // directly by app code) -- never reachable from a model function-call/tool dispatch path.
    private data class PendingConfirm(val command: String, val createdAt: Long, @Volatile var verified: Boolean = false)
    private val pendingConfirms = java.util.concurrent.ConcurrentHashMap<String, PendingConfirm>()
    private const val CONFIRM_TTL_MS = 5 * 60 * 1000L // 5 minutes to tap "Yes" before it expires

    private fun confirmKey(command: String): String = command.trim()
    private fun isFresh(p: PendingConfirm): Boolean = System.currentTimeMillis() - p.createdAt <= CONFIRM_TTL_MS

    private fun prunePendingConfirms() {
        val now = System.currentTimeMillis()
        pendingConfirms.entries.removeIf { now - it.value.createdAt > CONFIRM_TTL_MS }
    }

    /** Registers (or refreshes) an unverified pending confirmation for this exact command text. */
    private fun requestConfirmation(command: String) {
        prunePendingConfirms()
        pendingConfirms[confirmKey(command)] = PendingConfirm(command.trim(), System.currentTimeMillis())
    }

    /**
     * Call ONLY from a real native UI confirmation (e.g. the Yes button of an on-screen AlertDialog
     * the user physically tapped) -- never from a model tool-call handler. Marks the exact command
     * text as approved; it still must be re-submitted (run_phone_command/confirm_phone_command) and
     * will only run once, then the approval is consumed.
     */
    fun verifyConfirmation(command: String) {
        val key = confirmKey(command)
        val existing = pendingConfirms[key]
        if (existing != null) existing.verified = true
        else pendingConfirms[key] = PendingConfirm(command.trim(), System.currentTimeMillis(), verified = true)
    }

    /** True exactly once: an un-expired, UI-verified approval exists for this exact command text. Single-use. */
    private fun consumeVerifiedConfirmation(command: String): Boolean {
        val key = confirmKey(command)
        val p = pendingConfirms[key] ?: return false
        val ok = p.verified && isFresh(p)
        pendingConfirms.remove(key)
        return ok
    }

    fun allowedRoots(context: android.content.Context): List<String> = listOf(
        File("/sdcard/Download"), File("/storage/emulated/0/Download"), context.filesDir, context.cacheDir
    ).map { it.canonicalPath }.distinct()

    /** Exact hosts only; CIDRs/wildcards are deliberately not accepted as scan targets. */
    fun targetsAllowlist(prefs: android.content.SharedPreferences): Set<String> = buildSet {
        add("127.0.0.1")
        add("::1")
        (prefs.getString("security_approved_ips", "") ?: "").split(',', '\n', ' ', '\t')
            .map(String::trim).filter(String::isNotEmpty).forEach { candidate ->
                val ip = parseIp(candidate)
                if (ip != null && ip.isSiteLocalAddress && !ip.isLoopbackAddress && !ip.isAnyLocalAddress) add(ip.hostAddress.substringBefore('%'))
            }
    }

    fun decide(input: String, context: android.content.Context? = null, prefs: android.content.SharedPreferences? = null): Decision =
        decideWithRoots(input, context?.let(::allowedRoots), prefs?.let(::targetsAllowlist))

    /** Pure policy core; [roots] = approved file roots (null = no trusted context), [approvedIps] = scan allowlist. */
    internal fun decideWithRoots(input: String, roots: List<String>?, approvedIps: Set<String>?): Decision {
        if (input.isBlank() || input.length > 512 || input.any { it in shellMeta }) return Decision(Level.BLOCKED, "Empty/oversized input or shell syntax is not allowed.")
        val args = tokenize(input) ?: return Decision(Level.BLOCKED, "Command could not be parsed safely.")
        if (args.isEmpty()) return Decision(Level.BLOCKED, "Empty command.")
        val executable = args[0].substringAfterLast('/')
        if (executable in setOf("rm", "sudo", "su", "mkfs", "dd", "sh", "bash", "busybox", "chmod", "chown", "reboot", "shutdown")) {
            return Decision(Level.BLOCKED, "This command is never allowed.")
        }
        if (executable in setOf("battery", "wifi", "storage", "apps")) return Decision(Level.SAFE, "Read-only Android system query.", listOf(executable))
        if (executable !in safeCommands && executable !in confirmCommands) return Decision(Level.BLOCKED, "Command is not on the explicit allowlist.")
        var finalArgs = args

        // Every BLOCKED check runs BEFORE the confirmation gate, so the user is never asked to tap
        // Yes for a command that would be refused anyway (e.g. "mv -rf /system").
        if (executable in confirmCommands && args.drop(1).any { it.equals("-rf", true) || it.equals("-fr", true) || it.contains("/system") || it.contains("/etc") }) return Decision(Level.BLOCKED, "Destructive or system path operation is blocked.")
        if (executable in pathCommands || executable in confirmPathCommands) {
            if (roots == null) return Decision(Level.BLOCKED, "A trusted app context is required to validate file paths.")
            val paths = pathOperands(executable, args.drop(1))
            if (executable in confirmPathCommands && paths.isEmpty()) return Decision(Level.BLOCKED, "A file path is required.")
            if (paths.any { !isAllowedPath(it, roots) }) return Decision(Level.BLOCKED, "Path is outside approved app/Download roots or is sensitive.")
        }
        if (executable in setOf("ping", "traceroute", "nmap")) {
            val target = args.drop(1).lastOrNull { !it.startsWith("-") } ?: return Decision(Level.BLOCKED, "An exact approved IP target is required.")
            val ip = parseIp(target) ?: return Decision(Level.BLOCKED, "Network targets must be literal IP addresses; hostnames are blocked.")
            val allowed = approvedIps ?: setOf("127.0.0.1", "::1")
            // Compare normalized forms: "::1" from the allowlist is "0:0:0:0:0:0:0:1" once parsed.
            val allowedNormalized = allowed.mapNotNull { parseIp(it)?.hostAddress?.substringBefore('%') }.toSet()
            if (ip.hostAddress.substringBefore('%') !in allowedNormalized) return Decision(Level.BLOCKED, "Target is not an exact user-approved private IP.")
            if (executable == "nmap" && args.drop(1).any { it.startsWith("-") && it !in setOf("-sn", "-n") }) return Decision(Level.BLOCKED, "Only a limited host-presence check is permitted.")
            if (executable == "ping") finalArgs = boundedPing(args) ?: return Decision(Level.BLOCKED, "Only a short ping (at most $MAX_PING_COUNT packets) is permitted.")
        }

        if (executable in confirmCommands && !consumeVerifiedConfirmation(input)) {
            requestConfirmation(input)
            return Decision(Level.CONFIRM, "User confirmation is required before this change -- tap Yes on the on-screen prompt yourself; nothing else can approve this.", args)
        }
        return Decision(Level.SAFE, "Read-only allowlisted command.", finalArgs)
    }

    /**
     * Android's ping never stops on its own, so the runner's timeout used to kill it before any
     * summary was printed. Force a finite count (default 4, max 10) and a per-reply wait.
     */
    private fun boundedPing(args: List<String>): List<String>? {
        val out = mutableListOf(args[0]); var hasCount = false; var i = 1
        while (i < args.size) {
            val a = args[i]
            when {
                a == "-c" -> { val n = args.getOrNull(i + 1)?.toIntOrNull() ?: return null; if (n !in 1..MAX_PING_COUNT) return null; out += listOf("-c", n.toString()); hasCount = true; i += 2; continue }
                a.startsWith("-c") -> { val n = a.removePrefix("-c").toIntOrNull() ?: return null; if (n !in 1..MAX_PING_COUNT) return null; out += listOf("-c", n.toString()); hasCount = true }
                a == "-W" || a == "-i" || a == "-s" -> { out += a; args.getOrNull(i + 1)?.let { out += it }; i += 2; continue }
                a == "-t" || a == "-f" || a.startsWith("-l") -> return null // flood/preload/TTL tricks are not needed for a presence check
                else -> out += a
            }
            i++
        }
        if (!hasCount) out.addAll(1, listOf("-c", "4"))
        if ("-W" !in out) out.addAll(1, listOf("-W", "2"))
        return out
    }

    fun isAllowedPath(path: String, roots: List<String>): Boolean {
        if (path == "-") return true
        val expanded = if (path == "~") System.getProperty("user.home") else path.replaceFirst("~/", System.getProperty("user.home") + File.separator)
        val rawParts = expanded.replace('\\', '/').split('/')
        if (rawParts.any { it.lowercase() in secretNames || it.lowercase().startsWith(".env.") || it.lowercase().endsWith(".pem") || it.lowercase().endsWith(".p12") || it.lowercase().endsWith(".pfx") || it.lowercase().endsWith(".keystore") }) return false
        val resolved = try { File(expanded).canonicalFile } catch (_: Exception) { return false }
        return roots.any { root ->
            val canonicalRoot = try { File(root).canonicalFile } catch (_: Exception) { return@any false }
            resolved.toPath().startsWith(canonicalRoot.toPath())
        }
    }

    private fun pathOperands(command: String, args: List<String>): List<String> {
        if (command == "grep") return args.dropWhile { it.startsWith("-") }.drop(1).ifEmpty { listOf(".") }
        if (command == "head" || command == "tail") return args.filterNot { it.startsWith("-") || it.toIntOrNull() != null }.ifEmpty { listOf(".") }
        return args.filterNot { it.startsWith("-") }.ifEmpty { if (command == "ls" || command == "du") listOf(".") else emptyList() }
    }

    private fun tokenize(input: String): List<String>? = try {
        // No shell expansion; quotes only group arguments.
        val tokens = mutableListOf<String>(); val current = StringBuilder(); var quote: Char? = null; var escaped = false
        for (c in input) {
            if (escaped) { current.append(c); escaped = false; continue }
            if (c == '\\' && quote != '\'') { escaped = true; continue }
            if (quote != null) { if (c == quote) quote = null else current.append(c); continue }
            if (c == '\'' || c == '"') { quote = c; continue }
            if (c.isWhitespace()) { if (current.isNotEmpty()) { tokens.add(current.toString()); current.setLength(0) } } else current.append(c)
        }
        if (escaped || quote != null) null else { if (current.isNotEmpty()) tokens.add(current.toString()); tokens }
    } catch (_: Exception) { null }

    private val ipv4Literal = Regex("^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$")
    private val ipv6Literal = Regex("^[0-9A-Fa-f:.]+$")

    /**
     * Accepts ONLY literal IP text, checked before InetAddress sees it. Words that happen to be
     * hex-looking ("cafe", "dead", "beef") used to reach InetAddress.getByName() and trigger a DNS lookup.
     */
    private fun parseIp(raw: String): InetAddress? {
        return try {
            val literal = ipv4Literal.matches(raw) || (raw.count { it == ':' } >= 2 && ipv6Literal.matches(raw))
            if (!literal) return null
            val address = InetAddress.getByName(raw)
            if (address !is Inet4Address && address.address.size != 16) null else address
        } catch (_: Exception) { null }
    }
}
