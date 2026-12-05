package com.example.assistant

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Code screen ka agent: free Gemini model + user ka GitHub repo (read / search / edit on assistant-edits branch). */
object CodeAgent {

    /** Permission modes, jaise Claude Code mein: Accept edits / Ask before edits / Plan. */
    const val ACCEPT = 0
    const val ASK = 1
    const val PLAN = 2
    fun modeName(m: Int) = when (m) { ASK -> "Ask before edits"; PLAN -> "Plan mode"; else -> "Accept edits" }

    /** Ek step jo chat mein card ban kar dikhega. */
    class Step(val kind: String, val title: String, val detail: String, val code: String = "", val ok: Boolean = true)

    class Result(val text: String, val error: String?)

    /** Ek baatcheet ka yaad: Gemini ke contents. Naya chat = naya session. */
    class Session {
        val contents = JSONArray()
        @Volatile var stopped = false
    }

    private val MODELS = listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-2.5-flash", "gemini-2.5-flash-lite")
    private const val MAX_ROUNDS = 12

    private const val SYSTEM = """You are a coding agent for the user's own Android app repo mgsamir/ai-assistant (Kotlin, in app/src/main/java/com/example/assistant/).
Work like a careful senior developer:
- To find code use repo_search_code or repo_list_files. Never guess file paths.
- Before changing a file, read it with repo_read_file, then make the change.
- To save a change, call repo_write_file with the COMPLETE new file content (never partial snippets). Keep everything else in the file exactly the same.
- Changes are saved on the "assistant-edits" branch, never on main. The user merges them himself.
- Explain the change briefly: which file, what changed and why. Show only short code snippets in your reply.
- Reply in the same language the user wrote in (Hinglish if he writes Hinglish). Keep replies short and clear."""

    private const val PLAN_NOTE = """

PLAN MODE IS ON: do not change any file. Read and search the code, then reply with a clear numbered plan (files to touch, what changes in each) and ask the user to switch off Plan mode to apply it."""

    private fun declarations(mode: Int): JSONArray {
        fun obj(props: JSONObject, req: List<String>) = JSONObject().put("type", "OBJECT").put("properties", props).put("required", JSONArray(req))
        fun str(d: String) = JSONObject().put("type", "STRING").put("description", d)
        val list = mutableListOf(
            JSONObject().put("name", "repo_list_files").put("description", "List every file path in the repo.")
                .put("parameters", obj(JSONObject(), emptyList())),
            JSONObject().put("name", "repo_search_code").put("description", "Search the code of the repo for a word or function name. Returns matching file paths and lines.")
                .put("parameters", obj(JSONObject().put("query", str("Text to search for")), listOf("query"))),
            JSONObject().put("name", "repo_read_file").put("description", "Read the current content of one file in the repo.")
                .put("parameters", obj(JSONObject().put("path", str("Exact file path, for example app/src/main/java/com/example/assistant/MainActivity.kt")), listOf("path")))
        )
        if (mode != PLAN) list.add(
            JSONObject().put("name", "repo_write_file").put("description", "Save the full new content of one file on the assistant-edits branch.")
                .put("parameters", obj(JSONObject()
                    .put("path", str("Exact file path"))
                    .put("content", str("The COMPLETE new file content"))
                    .put("message", str("Short commit message")), listOf("path", "content", "message")))
        )
        return JSONArray().put(JSONObject().put("functionDeclarations", JSONArray(list)))
    }

    /**
     * Ek poori baat. onStep har step par turant bulaya jaata hai (background thread se).
     * approve(path) "Ask before edits" mode mein har file save se pehle user ka Allow / Deny leta hai.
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
                val out = execute(prefs, name, args, mode, approve, onStep)
                responses.put(JSONObject().put("functionResponse", JSONObject().put("name", name).put("response", JSONObject().put("result", out))))
            }
            session.contents.put(JSONObject().put("role", "user").put("parts", responses))
            if (model.isEmpty()) break
        }
        return Result("", "Too many steps in one go, so I stopped. Try a smaller request.")
    }

    private fun execute(prefs: SharedPreferences, name: String, args: JSONObject, mode: Int,
                        approve: (String) -> Boolean, onStep: (Step) -> Unit): String {
        return when (name) {
            "repo_list_files" -> {
                val r = GitHub.listFiles(prefs)
                onStep(Step("Repo", "Listing repo files", if (r.ok) "${r.text.lines().size} files" else r.text, ok = r.ok))
                r.text.take(12000)
            }
            "repo_search_code" -> {
                val q = args.optString("query")
                val r = GitHub.searchCode(prefs, q)
                onStep(Step("Grep", q, if (r.ok) "search" else r.text, ok = r.ok))
                r.text.take(8000)
            }
            "repo_read_file" -> {
                val path = args.optString("path")
                val r = GitHub.readFile(prefs, path)
                onStep(Step("Read", path, if (r.ok) "${r.text.lines().size} lines" else r.text, ok = r.ok))
                r.text.take(20000)
            }
            "repo_write_file" -> {
                val path = args.optString("path")
                val content = args.optString("content")
                if (mode == PLAN) return "Plan mode is on, so the file was not changed."
                if (mode == ASK && !approve(path)) {
                    onStep(Step("Edit", path, "Denied by you", ok = false))
                    return "The user denied this edit. Do not retry it without asking."
                }
                val r = GitHub.writeFile(prefs, path, content, args.optString("message", "Code change"))
                onStep(Step("Edit", path, if (r.ok) "Saved on assistant-edits" else r.text, code = content, ok = r.ok))
                if (r.ok) "Saved on the assistant-edits branch." else "Save failed: " + r.text
            }
            else -> "Unknown tool: $name"
        }
    }

    /** Ask-before-edits ke liye: UI par Allow / Deny poochta hai, 2 minute mein jawab na aaye to Deny. */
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
