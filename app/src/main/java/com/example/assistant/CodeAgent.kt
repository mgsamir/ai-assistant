package com.example.assistant

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Code screen ka agent: free Gemini model + GitHub repos (padhna, badalna, naya repo banana). */
object CodeAgent {

    /** Permission modes, jaise Claude Code mein: Accept edits / Ask before edits / Plan. */
    const val ACCEPT = 0
    const val ASK = 1
    const val PLAN = 2
    fun modeName(m: Int) = when (m) { ASK -> "Ask before edits"; PLAN -> "Plan mode"; else -> "Accept edits" }

    /** Ek step jo chat mein card ban kar dikhega. */
    class Step(val kind: String, val title: String, val detail: String, val code: String = "", val ok: Boolean = true)

    class Result(val text: String, val error: String?)

    /** Ek baatcheet ka yaad: Gemini ke contents aur kaun si file model ne padhi hai. Naya chat = naya session. */
    class Session {
        val contents = JSONArray()
        val readFiles = HashSet<String>()
        @Volatile var stopped = false
    }

    private val MODELS = listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-2.5-flash", "gemini-2.5-flash-lite")
    private const val MAX_ROUNDS = 12

    private const val SYSTEM = """You are a careful coding agent working in the user's GitHub repos (Kotlin Android app mgsamir/ai-assistant, and any other repos he asks for).
How you work:
- Understand the request first. For a bigger task, say a short plan in one or two lines, then do it.
- To find code use repo_search_code or repo_list_files. Never guess file paths or code you have not read.
- Before changing an existing file, read it with repo_read_file. Then save the COMPLETE new file content with repo_write_file.
- Make the smallest change that does the job. Do not rewrite, reformat or rename code you were not asked to touch.
- After an important change, read the file back once to check it.
- Never delete a file or remove a big part of code on your own. Use repo_delete_file or a big removal only when the user asked for it; the app will ask him to allow it, and if he says no, stop and tell him.
- If you are not sure what a line does, read more code instead of guessing.
Repos:
- You can list the user's repos (repo_list_repos), create a new repo (repo_create), and work in any of his repos with the "repo" argument ("owner/name" or just the name).
- When "repo" is empty or "mgsamir/ai-assistant", it is the assistant app: changes go to the "assistant-edits" branch, never main; he merges them himself.
- For any other repo, changes go directly to that repo's default branch, so say clearly what you saved there.
- You cannot run other projects. For a new project you can write all its files. A GitHub Actions workflow file (.github/workflows/*.yml) you write runs on GitHub by itself.
Replies: say which files changed and why in a few short lines. Show only short code snippets. Reply in the same language the user wrote in (Hinglish if he writes Hinglish)."""

    private const val PLAN_NOTE = """

PLAN MODE IS ON: do not change any file. Read and search the code, then reply with a clear numbered plan (files to touch, what changes in each) and ask the user to switch off Plan mode to apply it."""

    private fun declarations(mode: Int): JSONArray {
        fun obj(props: JSONObject, req: List<String>) = JSONObject().put("type", "OBJECT").put("properties", props).put("required", JSONArray(req))
        fun str(d: String) = JSONObject().put("type", "STRING").put("description", d)
        val repoArg = str("Repo to use: \"owner/name\" or just the name. Leave empty for the user's assistant app (mgsamir/ai-assistant).")
        val list = mutableListOf(
            JSONObject().put("name", "repo_list_repos").put("description", "List the user's GitHub repos.")
                .put("parameters", obj(JSONObject(), emptyList())),
            JSONObject().put("name", "repo_list_files").put("description", "List every file path in a repo.")
                .put("parameters", obj(JSONObject().put("repo", repoArg), emptyList())),
            JSONObject().put("name", "repo_search_code").put("description", "Search the code of a repo for a word or function name. Returns matching file paths.")
                .put("parameters", obj(JSONObject().put("query", str("Text to search for")).put("repo", repoArg), listOf("query"))),
            JSONObject().put("name", "repo_read_file").put("description", "Read the current content of one file in a repo.")
                .put("parameters", obj(JSONObject().put("path", str("Exact file path, for example app/src/main/java/com/example/assistant/MainActivity.kt")).put("repo", repoArg), listOf("path")))
        )
        if (mode != PLAN) {
            list.add(JSONObject().put("name", "repo_create").put("description", "Create a new GitHub repo with a README and main branch.")
                .put("parameters", obj(JSONObject()
                    .put("name", str("Repo name, for example my-game"))
                    .put("description", str("Short description"))
                    .put("private", JSONObject().put("type", "BOOLEAN").put("description", "true for a private repo")), listOf("name"))))
            list.add(JSONObject().put("name", "repo_write_file").put("description", "Save the full new content of one file in a repo. For an existing file, read it first with repo_read_file.")
                .put("parameters", obj(JSONObject()
                    .put("path", str("Exact file path"))
                    .put("content", str("The COMPLETE new file content"))
                    .put("message", str("Short commit message"))
                    .put("repo", repoArg), listOf("path", "content", "message"))))
            list.add(JSONObject().put("name", "repo_delete_file").put("description", "Delete one file from a repo. The user must allow it first. Use only when he asked for the deletion.")
                .put("parameters", obj(JSONObject()
                    .put("path", str("Exact file path"))
                    .put("message", str("Short commit message"))
                    .put("repo", repoArg), listOf("path", "message"))))
        }
        return JSONArray().put(JSONObject().put("functionDeclarations", JSONArray(list)))
    }

    /**
     * Ek poori baat. onStep har step par turant bulaya jaata hai (background thread se).
     * approve(message) user se poochta hai: Ask before edits mode mein har save, aur delete / bade hisse ka hatna hamesha.
     * Ye UI thread par Allow / Deny card dikhata hai aur jawab ka wait karta hai.
     */
    fun run(session: Session, prefs: SharedPreferences, key: String, prompt: String, mode: Int,
            approve: (String) -> Boolean, onStep: (Step) -> Unit): Result {
        if (key.isBlank()) return Result("", "Gemini API key is not set. Add it in Settings > API keys.")
        session.stopped = false
        session.contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt))))
        var rounds = 0
        while (rounds < MAX_ROUNDS) {
            if (session.stopped) return Result("", "Stopped.")
            rounds++
            val sys = SYSTEM + (if (mode == PLAN) PLAN_NOTE else "")
            val body = JSONObject()
                .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sys))))
                .put("tools", declarations(mode))
                .put("contents", session.contents)
            val (model, resp, err) = call(key, body)
            if (resp == null) return Result("", err ?: "No answer from the model.")
            val parts = try {
                JSONObject(resp).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
            } catch (e: Exception) {
                return Result("", "Could not read the model's answer. Try again in a moment.")
            }
            session.contents.put(JSONObject().put("role", "model").put("parts", parts))

            val calls = mutableListOf<JSONObject>()
            val text = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                if (p.has("functionCall")) calls.add(p.getJSONObject("functionCall"))
                else if (p.has("text")) text.append(p.getString("text"))
            }
            if (calls.isEmpty()) return Result(text.toString().trim(), null)

            val responses = JSONArray()
            for (c in calls) {
                val name = c.optString("name")
                val args = c.optJSONObject("args") ?: JSONObject()
                // ek tool ki galti poore Code screen ko na tode: error ko model ko wapas bhejte hain
                val out = try { execute(session, prefs, name, args, mode, approve, onStep) }
                    catch (e: Exception) { "Tool error: " + (e.message ?: e.javaClass.simpleName) }
                responses.put(JSONObject().put("functionResponse", JSONObject().put("name", name).put("response", JSONObject().put("result", out))))
            }
            session.contents.put(JSONObject().put("role", "user").put("parts", responses))
            if (model.isEmpty()) break
        }
        return Result("", "Too many steps in one go, so I stopped. Try a smaller request.")
    }

    private fun isAppRepo(repo: String): Boolean {
        val r = repo.trim().trim('/')
        return r.isEmpty() || r == "ai-assistant" || r == "mgsamir/ai-assistant"
    }

    /** Ek file badalne se pehle ka check: pehle padhi ho, bada hissa hatna ho to permission. Code screen aur main assistant dono yahi use karte hain. */
    sealed class Guard {
        object Ok : Guard()
        class Refuse(val msg: String) : Guard()
        class Ask(val question: String) : Guard()
    }

    fun isAppRepoName(repo: String): Boolean = isAppRepo(repo)

    fun markWritten(session: Session, repo: String, path: String) { session.readFiles.add(keyOf(repo, path)) }

    fun checkWrite(prefs: SharedPreferences, session: Session, repo: String, path: String, content: String): Guard {
        val old = readOne(prefs, repo, path)
        if (!old.ok) return Guard.Ok // naya file hai
        if (keyOf(repo, path) !in session.readFiles) {
            return Guard.Refuse("This file already exists and was not read in this chat. Call repo_read_file on it first, then write the full new content.")
        }
        val newSet = content.lines().toHashSet()
        val removed = old.text.lines().count { it !in newSet }
        val oldCount = old.text.lines().size
        if (removed > 5 && removed > oldCount * 0.3) {
            val label = if (isAppRepo(repo)) "" else "${repo.trim()}: "
            return Guard.Ask("Allow a big change to $label$path? It removes $removed lines.")
        }
        return Guard.Ok
    }

    /** Ek tool chalata hai (Code screen aur main assistant dono ke liye). approve(question) true ho tabhi delete / save hota hai. */
    fun runOne(session: Session, prefs: SharedPreferences, name: String, args: JSONObject, mode: Int,
               approve: (String) -> Boolean, onStep: (Step) -> Unit): String = execute(session, prefs, name, args, mode, approve, onStep)

    private fun readOne(prefs: SharedPreferences, repo: String, path: String): GitHub.FileResult =
        if (isAppRepo(repo)) GitHub.readFile(prefs, path) else RepoTools.readFile(prefs, repo, path)

    private fun execute(session: Session, prefs: SharedPreferences, name: String, args: JSONObject, mode: Int,
                        approve: (String) -> Boolean, onStep: (Step) -> Unit): String {
        val repo = args.optString("repo").trim()
        val label = if (isAppRepo(repo)) "" else "$repo: "
        return when (name) {
            "repo_list_repos" -> {
                val r = RepoTools.listRepos(prefs)
                onStep(Step("Repo", "Listing your repos", if (r.ok) "${r.text.lines().size} repos" else r.text, ok = r.ok))
                r.text.take(12000)
            }
            "repo_create" -> {
                if (mode == PLAN) return "Plan mode is on, so the repo was not created."
                val n = args.optString("name")
                val r = RepoTools.create(prefs, n, args.optString("description"), args.optBoolean("private", false))
                onStep(Step("Create", n, if (r.ok) "Repo created" else r.text, ok = r.ok))
                r.text
            }
            "repo_list_files" -> {
                val r = if (isAppRepo(repo)) GitHub.listFiles(prefs) else RepoTools.listFiles(prefs, repo)
                onStep(Step("Repo", label + "listing files", if (r.ok) "${r.text.lines().size} files" else r.text, ok = r.ok))
                r.text.take(12000)
            }
            "repo_search_code" -> {
                val q = args.optString("query")
                val r = if (isAppRepo(repo)) GitHub.searchCode(prefs, q) else RepoTools.searchCode(prefs, repo, q)
                onStep(Step("Grep", label + q, if (r.ok) "search" else r.text, ok = r.ok))
                r.text.take(8000)
            }
            "repo_read_file" -> {
                val path = args.optString("path")
                val r = readOne(prefs, repo, path)
                if (r.ok) session.readFiles.add(keyOf(repo, path))
                onStep(Step("Read", label + path, if (r.ok) "${r.text.lines().size} lines" else r.text, ok = r.ok))
                r.text.take(20000)
            }
            "repo_write_file" -> {
                val path = args.optString("path")
                val content = args.optString("content")
                if (mode == PLAN) return "Plan mode is on, so the file was not changed."
                val g = checkWrite(prefs, session, repo, path, content)
                if (g is Guard.Refuse) return g.msg
                if (mode == ASK || g is Guard.Ask) {
                    val question = if (g is Guard.Ask) g.question else "Allow edit to $label$path?"
                    if (!approve(question)) {
                        onStep(Step("Edit", label + path, "Denied by you", ok = false))
                        return "The user denied this edit. Do not retry it without asking."
                    }
                }
                val msg = args.optString("message", "Code change")
                // card par sirf wahi lines: jo file mein naye hain (puri file nahi)
                val before = readOne(prefs, repo, path)
                val oldSet = if (before.ok) before.text.lines().toHashSet() else emptySet()
                val changedLines = content.lines().filter { it !in oldSet }
                val shown = if (before.ok) changedLines.joinToString("\n") else content
                val r = if (isAppRepo(repo)) GitHub.writeFile(prefs, path, content, msg) else RepoTools.writeFile(prefs, repo, path, content, msg)
                if (r.ok) markWritten(session, repo, path)
                val okText = (if (isAppRepo(repo)) "Saved on assistant-edits" else "Saved on the default branch") + (if (before.ok) ". ${changedLines.size} lines changed" else ". New file")
                onStep(Step("Edit", label + path, if (r.ok) okText else r.text, code = shown, ok = r.ok))
                if (r.ok) r.text else "Save failed: " + r.text
            }
            "repo_delete_file" -> {
                val path = args.optString("path")
                if (mode == PLAN) return "Plan mode is on, so the file was not deleted."
                // delete hamesha user ki permission se hoga, kisi bhi mode mein
                if (!approve("Allow DELETE of $label$path? This cannot be undone from the app.")) {
                    onStep(Step("Delete", label + path, "Denied by you", ok = false))
                    return "The user denied the deletion. Do not delete it."
                }
                val msg = args.optString("message", "Delete $path")
                val r = if (isAppRepo(repo)) GitHub.deleteFile(prefs, path, msg) else RepoTools.deleteFile(prefs, repo, path, msg)
                onStep(Step("Delete", label + path, if (r.ok) "Deleted" else r.text, ok = r.ok))
                if (r.ok) r.text else "Delete failed: " + r.text
            }
            else -> "Unknown tool: $name"
        }
    }

    private fun keyOf(repo: String, path: String): String = (if (isAppRepo(repo)) "app" else repo.trim()) + "|" + path.trim()

    /** Ask-before-edits / delete ke liye: UI par Allow / Deny poochta hai, 2 minute mein jawab na aaye to Deny. */
    fun waitForApproval(post: (CompletableFuture<Boolean>) -> Unit): Boolean {
        val f = CompletableFuture<Boolean>()
        post(f)
        return try { f.get(2, TimeUnit.MINUTES) } catch (e: Exception) { false }
    }

    /** Gemini ko ek baar call karta hai; model list mein aage badhta hai agar busy ho. */
    private fun call(key: String, body: JSONObject): Triple<String, String?, String?> {
        var lastErr: String? = null
        for (m in MODELS) {
            try {
                val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.connectTimeout = 10000
                c.readTimeout = 60000
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("x-goog-api-key", key)
                c.doOutput = true
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                val code = c.responseCode
                val resp = (if (code == 200) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
                if (code == 200) {
                    try {
                        val tokens = JSONObject(resp).optJSONObject("usageMetadata")?.optInt("totalTokenCount") ?: 0
                        Usage.hit("gemini", m, tokens)
                    } catch (e: Exception) { }
                    return Triple(m, resp, null)
                }
                lastErr = when (code) {
                    401, 403 -> "The Gemini key is wrong or disabled. Check it in Settings > API keys."
                    429 -> "Free limit reached. Try again later."
                    else -> "Model error $code, trying the next model."
                }
                if (code == 401 || code == 403) break
            } catch (e: Exception) {
                lastErr = "Network or server problem."
            }
        }
        return Triple("", null, lastErr)
    }
}
