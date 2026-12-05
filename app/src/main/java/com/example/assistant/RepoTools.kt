package com.example.assistant

import android.content.SharedPreferences
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Code screen ke liye: koi bhi GitHub repo (naya ya purana) banana, padhna aur badalna.
 * Aapka assistant app ("ai-assistant") GitHub.kt ke purane flow se chalta hai (assistant-edits branch).
 * Baaki sab repos par changes unke default branch (main) par seedhe save hote hain.
 */
object RepoTools {
    private var login: String? = null

    private fun token(p: SharedPreferences): String = GitHubToken.read(p) ?: ""

    private fun api(path: String, token: String, method: String = "GET", body: JSONObject? = null): Pair<Int, String> {
        val c = URL("https://api.github.com$path").openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 20000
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

    private fun ownerLogin(token: String): String? {
        login?.let { return it }
        val (c, b) = api("/user", token)
        if (c != 200) return null
        login = JSONObject(b).optString("login").ifBlank { null }
        return login
    }

    /** "owner/name" banata hai. Sirf naam diya ho to apna login lagata hai. */
    private fun fullName(token: String, repo: String): String? {
        val r = repo.trim().trim('/')
        if (r.isEmpty()) return null
        if (r.contains('/')) return r
        val o = ownerLogin(token) ?: return null
        return "$o/$r"
    }

    private fun defaultBranch(token: String, full: String): String {
        val (c, b) = api("/repos/$full", token)
        if (c != 200) return "main"
        return JSONObject(b).optString("default_branch").ifBlank { "main" }
    }

    fun create(p: SharedPreferences, name: String, description: String, isPrivate: Boolean): GitHub.FileResult {
        val t = token(p)
        if (t.isEmpty()) return GitHub.FileResult(false, "Add a GitHub token in Settings first.")
        val clean = name.trim().replace(" ", "-")
        if (clean.isEmpty()) return GitHub.FileResult(false, "Repo name is empty.")
        val body = JSONObject().put("name", clean).put("description", description).put("private", isPrivate).put("auto_init", true)
        val (c, b) = api("/user/repos", t, "POST", body)
        if (c !in 200..201) return GitHub.FileResult(false, "Couldn't create repo ($c): " + b.take(200))
        val full = JSONObject(b).optString("full_name")
        return GitHub.FileResult(true, "Created repo $full with a main branch and README.", sha = full)
    }

    fun listRepos(p: SharedPreferences): GitHub.FileResult {
        val t = token(p)
        if (t.isEmpty()) return GitHub.FileResult(false, "Add a GitHub token in Settings first.")
        val (c, b) = api("/user/repos?per_page=100&sort=updated&affiliation=owner", t)
        if (c != 200) return GitHub.FileResult(false, "Couldn't list repos ($c)")
        val arr = org.json.JSONArray(b)
        val lines = (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            o.optString("full_name") + (if (o.optBoolean("private")) " (private)" else "") +
                (o.optString("description").takeIf { it.isNotBlank() && it != "null" }?.let { " - $it" } ?: "")
        }
        return GitHub.FileResult(true, if (lines.isEmpty()) "No repos yet." else lines.joinToString("\n"))
    }

    fun listFiles(p: SharedPreferences, repo: String): GitHub.FileResult {
        val t = token(p)
        if (t.isEmpty()) return GitHub.FileResult(false, "Add a GitHub token in Settings first.")
        val full = fullName(t, repo) ?: return GitHub.FileResult(false, "Repo name is missing.")
        val br = defaultBranch(t, full)
        val (c, b) = api("/repos/$full/git/trees/$br?recursive=1", t)
        if (c != 200) return GitHub.FileResult(false, "Couldn't get the file list of $full ($c)")
        val arr = JSONObject(b).optJSONArray("tree") ?: return GitHub.FileResult(true, "The repo is empty.")
        val paths = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("type") == "blob") paths.add(o.optString("path"))
        }
        return GitHub.FileResult(true, if (paths.isEmpty()) "The repo is empty." else paths.sorted().joinToString("\n"))
    }

    fun searchCode(p: SharedPreferences, repo: String, query: String): GitHub.FileResult {
        val t = token(p)
        if (t.isEmpty()) return GitHub.FileResult(false, "Add a GitHub token in Settings first.")
        val full = fullName(t, repo) ?: return GitHub.FileResult(false, "Repo name is missing.")
        val q = URLEncoder.encode("$query repo:$full", "UTF-8")
        val (c, b) = api("/search/code?q=$q&per_page=15", t)
        if (c != 200) return GitHub.FileResult(false, "Search failed ($c)")
        val items = JSONObject(b).optJSONArray("items")
        if (items == null || items.length() == 0) return GitHub.FileResult(true, "No files match \"$query\".")
        val paths = (0 until items.length()).map { items.getJSONObject(it).optString("path") }
        return GitHub.FileResult(true, paths.joinToString("\n"))
    }

    fun readFile(p: SharedPreferences, repo: String, path: String): GitHub.FileResult {
        val t = token(p)
        if (t.isEmpty()) return GitHub.FileResult(false, "Add a GitHub token in Settings first.")
        val full = fullName(t, repo) ?: return GitHub.FileResult(false, "Repo name is missing.")
        val br = defaultBranch(t, full)
        val (c, b) = api("/repos/$full/contents/${encPath(path)}?ref=$br", t)
        if (c == 404) return GitHub.FileResult(false, "File not found: $path")
        if (c != 200) return GitHub.FileResult(false, "Couldn't get the file from GitHub ($c)")
        val raw = JSONObject(b).optString("content", "").replace("\n", "")
        val decoded = try { String(Base64.decode(raw, Base64.DEFAULT)) } catch (e: Exception) { return GitHub.FileResult(false, "Couldn't read the file") }
        return GitHub.FileResult(true, decoded, decoded)
    }

    /** Default branch par seedha save karta hai (naye projects ke liye). */
    fun writeFile(p: SharedPreferences, repo: String, path: String, content: String, message: String): GitHub.FileResult {
        val t = token(p)
        if (t.isEmpty()) return GitHub.FileResult(false, "Add a GitHub token in Settings first.")
        val full = fullName(t, repo) ?: return GitHub.FileResult(false, "Repo name is missing.")
        val br = defaultBranch(t, full)
        val (c0, b0) = api("/repos/$full/contents/${encPath(path)}?ref=$br", t)
        val sha = if (c0 == 200) JSONObject(b0).optString("sha") else null
        val enc = Base64.encodeToString(content.toByteArray(), Base64.NO_WRAP)
        val body = JSONObject().put("message", message.ifBlank { "Update $path" }).put("content", enc).put("branch", br)
        if (sha != null) body.put("sha", sha)
        val (code, resp) = api("/repos/$full/contents/${encPath(path)}", t, "PUT", body)
        if (code !in 200..201) return GitHub.FileResult(false, "Save failed ($code): " + resp.take(200))
        val commitSha = JSONObject(resp).optJSONObject("commit")?.optString("sha") ?: ""
        return GitHub.FileResult(true, "Saved \"$path\" to $full ($br).", sha = commitSha)
    }

    /** Default branch se file hatata hai (user ki permission ke baad hi CodeAgent ise chalata hai). */
    fun deleteFile(p: SharedPreferences, repo: String, path: String, message: String): GitHub.FileResult {
        val t = token(p)
        if (t.isEmpty()) return GitHub.FileResult(false, "Add a GitHub token in Settings first.")
        val full = fullName(t, repo) ?: return GitHub.FileResult(false, "Repo name is missing.")
        val br = defaultBranch(t, full)
        val (c0, b0) = api("/repos/$full/contents/${encPath(path)}?ref=$br", t)
        if (c0 != 200) return GitHub.FileResult(false, "File not found: $path")
        val sha = JSONObject(b0).optString("sha")
        val body = JSONObject().put("message", message.ifBlank { "Delete $path" }).put("sha", sha).put("branch", br)
        val (code, resp) = api("/repos/$full/contents/${encPath(path)}", t, "DELETE", body)
        if (code !in 200..200) return GitHub.FileResult(false, "Delete failed ($code): " + resp.take(200))
        return GitHub.FileResult(true, "Deleted \"$path\" from $full ($br).")
    }
}
