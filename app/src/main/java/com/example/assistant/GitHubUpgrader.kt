package com.example.assistant

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/**
 * Single Android-Keystore-encrypted GitHub token, shared by every feature that talks to this repo
 * (GitHubUpgrader's self-upgrade PRs AND GitHub.kt's coding-assistant edits) -- there is deliberately
 * only one place the token is stored, and it is always encrypted, never a plain SharedPreferences string.
 */
object GitHubToken {
    private const val ALIAS = "assistant.github.token.v1"

    /** Human-readable reason the last save() call failed, if it did; cleared at the start of each call. */
    var lastError: String? = null
        private set

    fun save(prefs: SharedPreferences, token: String): Boolean {
        lastError = null
        if (!token.startsWith("github_pat_") || token.length < 30) {
            lastError = "Invalid token format. Use a fine-grained personal access token that starts with \"github_pat_\"."
            return false
        }
        return try {
            // AndroidKeyStore throws InvalidAlgorithmParameterException ("Caller-provided IV not
            // permitted when encrypting") if we hand it our own nonce here -- it insists on picking
            // the IV itself for ENCRYPT_MODE. So: init with no params, then read back cipher.iv
            // (the IV Keystore actually generated) and store that alongside the ciphertext. Decryption
            // is fine with an explicit IV, so read() below is unaffected.
            val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key())
            val iv = cipher.iv
            prefs.edit().putString("gh_token_cipher", Base64.encodeToString(iv + cipher.doFinal(token.toByteArray()), Base64.NO_WRAP)).remove("gh_token").apply()
            true
        } catch (e: Exception) {
            android.util.Log.e("GitHubUpgrader", "Saving encrypted GitHub token failed", e)
            lastError = "Keystore error: ${e.javaClass.simpleName}: ${e.message ?: "unknown"}"
            false
        }
    }

    fun read(prefs: SharedPreferences): String? {
        return try {
            val raw = Base64.decode(prefs.getString("gh_token_cipher", "") ?: return null, Base64.DEFAULT)
            if (raw.size < 29) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
            cipher.doFinal(raw.copyOfRange(12, raw.size)).toString(Charsets.UTF_8).takeIf { it.startsWith("github_pat_") }
        } catch (e: Exception) {
            android.util.Log.e("GitHubUpgrader", "Reading encrypted GitHub token failed", e)
            null
        }
    }

    fun has(prefs: SharedPreferences): Boolean = !read(prefs).isNullOrBlank()

    private fun key(): java.security.Key {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? java.security.Key)?.let { return it }
        val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        generator.init(android.security.keystore.KeyGenParameterSpec.Builder(ALIAS, android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT).setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }
}

/** Changes are always proposed through a PR; the token itself lives in GitHubToken (Keystore-encrypted). */
class GitHubUpgrader(private val context: Context, private val prefs: SharedPreferences, private val upgrades: UpgradeManager) {
    data class Result(val ok: Boolean, val message: String, val prUrl: String = "")
    private val owner = "mgsamir"; private val repo = "ai-assistant"

    /** Reason the last saveToken() call failed, for showing the user the real cause instead of a generic message. */
    val lastError: String? get() = GitHubToken.lastError

    fun saveToken(token: String): Boolean = GitHubToken.save(prefs, token)
    fun hasToken(): Boolean = GitHubToken.has(prefs)

    /** Draft exactly one new Kotlin source file, then open a PR only after the user tapped Approve. */
    fun draftAndApprove(id: String): Result {
        val proposal = upgrades.pending().firstOrNull { it.id == id } ?: return Result(false, "Pending upgrade request not found.")
        val path = draftPath(proposal.title)
        val patch = draftPatch(proposal, path) ?: return Result(false, "Could not draft a safe patch from configured free DEEP-tier models. No repository changes were made.")
        if (!validRepoPath(path) || patch.length !in 1..16_000 || patch.contains("```")) return Result(false, "Generated patch failed safety/size checks; no repository changes were made.")
        if (upgrades.attachDraft(id, path, patch) == null) return Result(false, "Request is no longer pending; no repository changes were made.")
        return approveAndOpenPullRequest(id)
    }

    private fun draftPatch(proposal: MemoryManager.Upgrade, path: String): String? {
        val prompt = "Create one small, self-contained Kotlin source file for this defensive Android assistant proposal. Return ONLY Kotlin source, no markdown or explanation. Never include secrets, network scanning beyond user-owned targets, shell execution, file writes, permissions escalation, or automatic allowlist changes. Proposal title=${proposal.title}; reason=${proposal.reason}; description=${proposal.description}; intended location=${proposal.location}; target file=$path. Keep under 120 lines and expose a pure helper/data type only; do not make network/API calls or execute actions."
        val route = ModelRouter.route("security audit code proposal")
        val hasKey: (String) -> Boolean = { key -> when (key) { "GROQ_KEY" -> Extra.groq.isNotBlank(); "OPENROUTER_KEY" -> Extra.openrouter.isNotBlank(); "GEMINI_API_KEY" -> Keys.get(prefs).isNotBlank(); else -> false } }
        val system = "You draft small safe code for a user-reviewed PR. Output only source code."
        // Groq/OpenRouter first, then Gemini -- so a user with only a Gemini key can still draft upgrades.
        val candidates = route.choices.filter { it.provider in setOf("groq", "openrouter", "gemini") }
            .sortedBy { if (it.provider == "gemini") 1 else 0 }
        fun clean(raw: String?) = raw?.trim()?.removePrefix("```kotlin")?.removePrefix("```")?.removeSuffix("```")?.trim()
        // Cloud models first (better code); if none works, the on-device brain drafts it offline.
        return (ModelRouter.firstSuccessful(route.copy(tier = ModelRouter.Tier.DEEP, choices = candidates), hasKey) { choice ->
            val raw = if (choice.provider == "gemini") Providers.geminiChat(Keys.get(prefs), choice.model, system, prompt)
                else Providers.chatWith(choice.provider, choice.model, system, emptyList(), prompt)
            clean(raw)
        } ?: clean(Brain.think(context, system, prompt)))?.takeIf { it.isNotBlank() && it.length <= 16_000 && it.lines().size <= 140 && !leaksSecrets(it) }
    }

    /** Real regex checks (the old contains("BuildConfig.*KEY") was a literal string and never matched). */
    private val secretPatterns = listOf(
        Regex("""BuildConfig\s*\.\s*\w*(KEY|TOKEN|SECRET)\w*""", RegexOption.IGNORE_CASE),
        Regex("""\b(Api)?Keys\s*\.\s*(get|has|all)\b"""),
        Regex("""\bExtra\s*\.\s*\w+"""),
        Regex("""GitHubToken\s*\.\s*read"""),
        Regex("""gh_token"""),
        Regex("""AIza[0-9A-Za-z_\-]{20,}"""),            // Google API key
        Regex("""\bgsk_[0-9A-Za-z]{20,}"""),             // Groq key
        Regex("""\bsk-(or-)?[0-9A-Za-z_\-]{20,}"""),     // OpenRouter / OpenAI-style key
        Regex("""github_pat_[0-9A-Za-z_]{20,}|\bghp_[0-9A-Za-z]{20,}""")
    )
    private fun leaksSecrets(code: String) = secretPatterns.any { it.containsMatchIn(code) }

    private fun draftPath(title: String): String {
        val slug = title.split(Regex("[^A-Za-z0-9]+" )).filter { it.isNotBlank() }.joinToString("") { it.replaceFirstChar(Char::uppercase) }.take(40).ifBlank { "ReviewedUpgrade" }
        return "app/src/main/java/com/example/assistant/${slug}Proposal.kt"
    }

    fun approveAndOpenPullRequest(id: String): Result {
        val token = GitHubToken.read(prefs) ?: return Result(false, "GitHub token missing/invalid. Save a fine-grained token in secure settings first.")
        val proposal = upgrades.pending().firstOrNull { it.id == id } ?: return Result(false, "Pending upgrade request not found.")
        if (proposal.patchPath.isBlank() || proposal.patchContent.isBlank()) return Result(false, "Patch draft is required; approve through draftAndApprove.")
        if (!validRepoPath(proposal.patchPath)) return Result(false, "Patch path must be a relative app source path; rejected.")
        return try {
            val base = api("/repos/$owner/$repo/git/ref/heads/main", token)
            if (base.first != 200) return Result(false, "Cannot read main branch (${base.first}). Check token Contents permission.")
            val sha = JSONObject(base.second).getJSONObject("object").getString("sha")
            val date = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
            val slug = proposal.title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(28).ifBlank { "proposal" }
            val branch = "upgrade-$date-$slug-${UUID.randomUUID().toString().take(6)}"
            val created = api("/repos/$owner/$repo/git/refs", token, "POST", JSONObject().put("ref", "refs/heads/$branch").put("sha", sha))
            if (created.first !in 200..201) return Result(false, "Could not create upgrade branch (${created.first}).")
            val encoded = Base64.encodeToString(proposal.patchContent.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val body = JSONObject().put("message", "Proposed upgrade: ${proposal.title.take(100)}").put("content", encoded).put("branch", branch)
            val put = api("/repos/$owner/$repo/contents/${encodePath(proposal.patchPath)}", token, "PUT", body)
            if (put.first !in 200..201) return Result(false, "Branch created but proposal commit failed (${put.first}); no main changes were made.")
            val prBody = "## Upgrade proposal\n\n**Reason:** ${proposal.reason}\n\n**What it does:** ${proposal.description}\n\n**Risk:** ${proposal.risk}\n\n**Location:** ${proposal.location}\n\n**Source:** ${proposal.source}\n\nGenerated from an explicitly approved request. Review before merging."
            val pr = api("/repos/$owner/$repo/pulls", token, "POST", JSONObject().put("title", "Upgrade: ${proposal.title.take(150)}").put("head", branch).put("base", "main").put("body", prBody))
            if (pr.first !in 200..201) return Result(false, "Change committed to $branch, but PR creation failed (${pr.first}); branch was not merged.")
            upgrades.approved(id)
            Result(true, "Upgrade branch and PR created. Merge remains manual.", JSONObject(pr.second).optString("html_url"))
        } catch (e: Exception) { Result(false, "GitHub request failed: ${e.javaClass.simpleName}") }
    }

    private fun validRepoPath(path: String) = !path.startsWith('/') && !path.contains("..") && !path.contains('\\') && path.startsWith("app/src/main/java/com/example/assistant/") && path.endsWith("Proposal.kt")
    private fun encodePath(path: String) = path.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
    private fun api(path: String, token: String, method: String = "GET", body: JSONObject? = null): Pair<Int, String> {
        val c = URL("https://api.github.com$path").openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 15000; c.requestMethod = method
        c.setRequestProperty("Authorization", "Bearer $token"); c.setRequestProperty("Accept", "application/vnd.github+json"); c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toString().toByteArray()) } }
        val code = c.responseCode
        return code to ((if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText().take(200_000) } ?: "")
    }
}
