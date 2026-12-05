package com.example.assistant

import android.content.SharedPreferences
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// Apne hi app ke GitHub repo se file padhna/badalna. Hamesha ek alag "assistant-edits"
// branch par likhta hai, "main" par kabhi seedha nahi — user khud dekh kar merge karega.
object GitHub {
    private const val OWNER = "mgsamir"
    private const val REPO = "ai-assistant"
    private const val BRANCH = "assistant-edits"
    const val BASE_BRANCH = "main"

    // Same Android-Keystore-encrypted store GitHubUpgrader uses -- there is only ever one place
    // this token lives, never a plain SharedPreferences string.
    fun token(p: SharedPreferences): String = GitHubToken.read(p) ?: ""

    // Sirf ye check karta hai ki GitHub judi hai ya nahi (jaise WhatsApp number se juda hota hai) —
    // file list nahi deta, bas haan/na aur uski wajah.
    fun checkConnection(p: SharedPreferences): FileResult {
        val token = token(p)
        if (token.isEmpty()) return FileResult(false, "GitHub is not connected. Add your token in Settings > GitHub token.")
        val (code, body) = api("/repos/$OWNER/$REPO", token)
        return when (code) {
            200 -> FileResult(true, "GitHub is connected. Repo \"$OWNER/$REPO\" is reachable.")
            401, 403 -> FileResult(false, "GitHub token was rejected (code $code). It may be expired or invalid. Add a new token in Settings.")
            404 -> FileResult(false, "Token is set, but repo \"$OWNER/$REPO\" can't be reached (code 404). Check the token's repository access.")
            else -> FileResult(false, "No response from GitHub (code $code). Try again in a moment.")
        }
    }

    private fun api(path: String, token: String, method: String = "GET", body: JSONObject? = null): Pair<Int, String> {
        val c = URL("https://api.github.com$path").openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 15000
        c.requestMethod = method
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = c.responseCode
        val text = try { (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: "" } catch (e: Exception) { "" }
        return code to text
    }

    private fun encPath(path: String): String = path.trim('/').split("/").joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    // assistant-edits branch na ho to main se bana do
    private fun ensureBranch(token: String): String? {
        val (c1, t1) = api("/repos/$OWNER/$REPO/git/ref/heads/$BRANCH", token)
        if (c1 == 200) return null
        val (c2, t2) = api("/repos/$OWNER/$REPO/git/ref/heads/$BASE_BRANCH", token)
        if (c2 != 200) return "Branch \"$BASE_BRANCH\" not found ($c2)"
        val sha = JSONObject(t2).optJSONObject("object")?.optString("sha") ?: return "Branch SHA not found"
        val (c3, t3) = api("/repos/$OWNER/$REPO/git/refs", token, "POST", JSONObject().put("ref", "refs/heads/$BRANCH").put("sha", sha))
        if (c3 !in 200..201) return "Couldn't create branch ($c3): " + t3.take(200)
        return null
    }

    class FileResult(val ok: Boolean, val text: String, val content: String = "", val sha: String = "")

    // Poori repo ki file list (taaki assistant ko pata chale kaunsi file me kya hai, naam poochna na pade)
    fun listFiles(p: SharedPreferences): FileResult {
        val token = token(p)
        if (token.isEmpty()) return FileResult(false, "Add a GitHub token in Settings first.")
        val err = ensureBranch(token)
        if (err != null) return FileResult(false, err)
        val (code, body) = api("/repos/$OWNER/$REPO/git/trees/$BRANCH?recursive=1", token)
        if (code != 200) return FileResult(false, "Couldn't get the repo file list ($code)")
        val arr = JSONObject(body).optJSONArray("tree") ?: return FileResult(false, "The repo looks empty")
        val paths = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("type") == "blob") paths.add(o.optString("path"))
        }
        return FileResult(true, paths.sorted().joinToString("\n"))
    }

    // Repo ke code mein koi shabd/function/variable dhoondo (file ka naam pata na ho tab)
    fun searchCode(p: SharedPreferences, query: String): FileResult {
        val token = token(p)
        if (token.isEmpty()) return FileResult(false, "Add a GitHub token in Settings first.")
        val q = URLEncoder.encode("$query repo:$OWNER/$REPO", "UTF-8")
        val (code, body) = api("/search/code?q=$q&per_page=15", token)
        if (code != 200) return FileResult(false, "Search failed ($code)")
        val items = JSONObject(body).optJSONArray("items")
        if (items == null || items.length() == 0) return FileResult(true, "No files match \"$query\".")
        val paths = ArrayList<String>()
        for (i in 0 until items.length()) paths.add(items.getJSONObject(i).optString("path"))
        return FileResult(true, paths.joinToString("\n"))
    }

    // ref=null => the "assistant-edits" staging branch (default, used by the coding-assistant edit
    // flow). Pass ref="main" explicitly to read the real, authoritative source instead -- e.g. for
    // SelfAuditor, which must inspect what's actually shipped, not whatever half-finished edits are
    // sitting on assistant-edits (that branch is NOT kept in sync with main; it only gets created
    // from main once, the first time it's needed, and never updated after that).
    fun readFile(p: SharedPreferences, path: String, ref: String = BRANCH): FileResult {
        val token = token(p)
        if (token.isEmpty()) return FileResult(false, "Add a GitHub token in Settings first.")
        if (ref == BRANCH) { val err = ensureBranch(token); if (err != null) return FileResult(false, err) }
        val (code, body) = api("/repos/$OWNER/$REPO/contents/${encPath(path)}?ref=$ref", token)
        if (code == 404) return FileResult(false, "File not found: $path")
        if (code != 200) return FileResult(false, "Couldn't get the file from GitHub ($code)")
        val o = JSONObject(body)
        val raw = o.optString("content", "").replace("\n", "")
        val decoded = try { String(Base64.decode(raw, Base64.DEFAULT)) } catch (e: Exception) { return FileResult(false, "Couldn't read the file") }
        return FileResult(true, decoded, decoded, o.optString("sha"))
    }

    // commitSha bhara hua aata hai (writeFile ke baad) taaki usi push ka build dhoondh sakein
    fun writeFile(p: SharedPreferences, path: String, newContent: String, message: String): FileResult {
        val token = token(p)
        if (token.isEmpty()) return FileResult(false, "Add a GitHub token in Settings first.")
        val err = ensureBranch(token)
        if (err != null) return FileResult(false, err)
        val (c0, b0) = api("/repos/$OWNER/$REPO/contents/${encPath(path)}?ref=$BRANCH", token)
        val sha = if (c0 == 200) JSONObject(b0).optString("sha") else null
        val enc = Base64.encodeToString(newContent.toByteArray(), Base64.NO_WRAP)
        val body = JSONObject().put("message", message.ifBlank { "Assistant edit: $path" }).put("content", enc).put("branch", BRANCH)
        if (sha != null) body.put("sha", sha)
        val (code, resp) = api("/repos/$OWNER/$REPO/contents/${encPath(path)}", token, "PUT", body)
        if (code !in 200..201) return FileResult(false, "Save failed ($code): " + resp.take(200))
        val commitSha = JSONObject(resp).optJSONObject("commit")?.optString("sha") ?: ""
        return FileResult(true, "Saved \"$path\" to branch \"$BRANCH\".", sha = commitSha)
    }

    // File ko assistant-edits branch se hatata hai (user ki permission ke baad hi CodeAgent ise chalata hai)
    fun deleteFile(p: SharedPreferences, path: String, message: String): FileResult {
        val token = token(p)
        if (token.isEmpty()) return FileResult(false, "Add a GitHub token in Settings first.")
        val err = ensureBranch(token)
        if (err != null) return FileResult(false, err)
        val (c0, b0) = api("/repos/$OWNER/$REPO/contents/${encPath(path)}?ref=$BRANCH", token)
        if (c0 != 200) return FileResult(false, "File not found: $path")
        val sha = JSONObject(b0).optString("sha")
        val body = JSONObject().put("message", message.ifBlank { "Delete $path" }).put("sha", sha).put("branch", BRANCH)
        val (code, resp) = api("/repos/$OWNER/$REPO/contents/${encPath(path)}", token, "DELETE", body)
        if (code !in 200..200) return FileResult(false, "Delete failed ($code): " + resp.take(200))
        return FileResult(true, "Deleted \"$path\" from branch \"$BRANCH\".")
    }

    class BuildResult(val state: String, val runId: Long = 0L, val url: String = "")  // state: success / failure / timeout / none

    // isi commit ka GitHub Actions build poora hone tak check karte raho
    fun waitForRun(p: SharedPreferences, commitSha: String, timeoutMs: Long = 170_000): BuildResult {
        val token = token(p)
        if (token.isEmpty() || commitSha.isEmpty()) return BuildResult("none")
        val started = System.currentTimeMillis()
        var runId = 0L
        var runUrl = ""
        while (System.currentTimeMillis() - started < timeoutMs) {
            val (code, body) = api("/repos/$OWNER/$REPO/actions/runs?branch=$BRANCH&event=push&per_page=10", token)
            if (code == 200) {
                val arr = JSONObject(body).optJSONArray("workflow_runs")
                var found: JSONObject? = null
                if (arr != null) for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    if (o.optString("head_sha") == commitSha) { found = o; break }
                }
                if (found != null) {
                    runId = found.optLong("id")
                    runUrl = found.optString("html_url")
                    if (found.optString("status") == "completed") {
                        val concl = found.optString("conclusion")
                        return BuildResult(if (concl == "success") "success" else "failure", runId, runUrl)
                    }
                }
            }
            try { Thread.sleep(12_000) } catch (e: Exception) { }
        }
        return BuildResult("timeout", runId, runUrl)
    }

    // fail hue build ki error log ka zaroori hissa (poori log bahut badi hoti hai)
    fun failureLog(p: SharedPreferences, runId: Long): String {
        val token = token(p)
        if (token.isEmpty() || runId == 0L) return ""
        val (c1, b1) = api("/repos/$OWNER/$REPO/actions/runs/$runId/jobs", token)
        if (c1 != 200) return ""
        val jobs = JSONObject(b1).optJSONArray("jobs") ?: return ""
        var jobId = 0L
        for (i in 0 until jobs.length()) {
            val j = jobs.getJSONObject(i)
            if (j.optString("conclusion") == "failure") { jobId = j.optLong("id"); break }
        }
        if (jobId == 0L) return ""
        return try {
            val c = URL("https://api.github.com/repos/$OWNER/$REPO/actions/jobs/$jobId/logs").openConnection() as HttpURLConnection
            c.instanceFollowRedirects = true
            c.connectTimeout = 8000; c.readTimeout = 15000
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Accept", "application/vnd.github+json")
            val full = if (c.responseCode in 200..299) c.inputStream.bufferedReader().readText() else ""
            val errLines = full.lines().filter { it.contains("error:", true) || it.contains("FAILURE", false) }
            (if (errLines.isNotEmpty()) errLines.takeLast(40).joinToString("\n") else full.takeLast(4000))
        } catch (e: Exception) { "" }
    }
}
