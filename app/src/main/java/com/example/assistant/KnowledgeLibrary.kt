package com.example.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The assistant's own notebook: everything it learned by itself in the background.
 * Stored as one local JSON file in the app's private storage (never uploaded anywhere).
 * Learned text is untrusted data: it is only ever shown to the model as reference notes,
 * it never runs commands and never changes permissions or allowlists.
 */
object KnowledgeLibrary {
    data class Entry(
        val url: String,
        val title: String,
        val source: String,
        val topic: String,
        val summary: String,
        val learnedAt: Long
    )

    private const val MAX_ENTRIES = 5000
    private const val MAX_SEEN = 20000
    private val lock = Any()

    private fun file(c: Context) = File(c.filesDir, "knowledge_library.json")
    private fun seenFile(c: Context) = File(c.filesDir, "knowledge_seen.txt")

    private fun readAll(c: Context): MutableList<Entry> {
        val f = file(c)
        if (!f.exists()) return mutableListOf()
        return try {
            val a = JSONArray(f.readText())
            (0 until a.length()).mapNotNull { i ->
                a.optJSONObject(i)?.let { o ->
                    Entry(o.optString("url"), o.optString("title"), o.optString("source"), o.optString("topic"),
                        o.optString("summary"), o.optLong("at"))
                }
            }.toMutableList()
        } catch (_: Exception) { mutableListOf() }
    }

    private fun writeAll(c: Context, items: List<Entry>) {
        val a = JSONArray()
        items.forEach {
            a.put(JSONObject().put("url", it.url).put("title", it.title).put("source", it.source)
                .put("topic", it.topic).put("summary", it.summary).put("at", it.learnedAt))
        }
        val tmp = File(c.filesDir, "knowledge_library.json.tmp")
        tmp.writeText(a.toString())
        tmp.renameTo(file(c))
    }

    /** True if this link was already read before (learned or skipped), so it is not read twice. */
    fun seen(c: Context, url: String): Boolean = synchronized(lock) {
        seenFile(c).takeIf { it.exists() }?.useLines { lines -> lines.any { it == url } } ?: false
    }

    fun markSeen(c: Context, url: String) = synchronized(lock) {
        val f = seenFile(c)
        f.appendText(url.replace("\n", " ") + "\n")
        // keep the file bounded
        if (f.length() > 3_000_000) {
            val keep = f.readLines().takeLast(MAX_SEEN)
            f.writeText(keep.joinToString("\n", postfix = "\n"))
        }
    }

    fun add(c: Context, e: Entry) = synchronized(lock) {
        val all = readAll(c)
        if (all.any { it.url == e.url }) return@synchronized
        // Summary can be a full step-by-step (commands, code, numbered steps), so the cap is generous.
        all.add(e.copy(title = e.title.take(200), summary = e.summary.take(6000), topic = e.topic.take(60)))
        writeAll(c, all.takeLast(MAX_ENTRIES))
    }

    fun count(c: Context): Int = synchronized(lock) { readAll(c).size }

    fun recent(c: Context, n: Int): List<Entry> = synchronized(lock) { readAll(c).takeLast(n).reversed() }

    /** Text search across title/topic/summary, newest first -- for browsing the library by subject. */
    fun search(c: Context, query: String, limit: Int = 40): List<Entry> = synchronized(lock) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return@synchronized emptyList()
        readAll(c).filter { (it.title + " " + it.topic + " " + it.summary).lowercase().contains(q) }
            .sortedByDescending { it.learnedAt }.take(limit)
    }

    /**
     * Notes relevant to what the user just asked, newest first among equally good matches.
     * Returned text is capped so it never crowds out the rest of the prompt.
     */
    fun relevant(c: Context, query: String, maxChars: Int = 2000): String = synchronized(lock) {
        val terms = query.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 3 }.toSet()
        if (terms.isEmpty()) return@synchronized ""
        val scored = readAll(c).map { e ->
            val hay = (e.title + " " + e.topic + " " + e.summary).lowercase()
            terms.count { hay.contains(it) } to e
        }.filter { it.first >= minOf(2, terms.size) }
            .sortedWith(compareByDescending<Pair<Int, Entry>> { it.first }.thenByDescending { it.second.learnedAt })
            .take(6)
        val out = StringBuilder()
        for ((_, e) in scored) {
            val date = java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.ENGLISH).format(java.util.Date(e.learnedAt))
            val line = "- ${e.title} ($date, ${e.source}): ${e.summary}"
            if (out.length + line.length + 1 > maxChars) break
            if (out.isNotEmpty()) out.append('\n')
            out.append(line)
        }
        out.toString()
    }
}
