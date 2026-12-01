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
        val learnedAt: Long,
        /** "procedure" (full steps), "technique" (attack/defense note), "news", or "" (older entries). */
        val kind: String = ""
    )

    /** One "book": a topic, with its learned entries as chapters, newest book first. */
    data class Book(val topic: String, val chapters: List<Entry>)

    private const val MAX_SEEN = 20000
    private const val CONDENSED_MARK = " …[condensed]"
    /** Nothing is ever deleted; older chapters are just made smaller over time. */
    private const val DAY_MS = 86_400_000L
    private const val AGE_STAGE1_DAYS = 90   // after ~3 months
    private const val AGE_STAGE2_DAYS = 365  // after ~1 year
    private const val TARGET_STAGE1 = 900
    private const val TARGET_STAGE2 = 280
    private val lock = Any()

    private fun normalize(s: String) = s.lowercase().trim().replace(Regex("[^\\p{L}\\p{N} ]"), "").replace(Regex("\\s+"), " ")

    /** True if two chapter titles are close enough to be the same lesson learned twice. */
    private fun sameChapter(a: String, b: String): Boolean {
        val na = normalize(a); val nb = normalize(b)
        if (na.isEmpty() || nb.isEmpty()) return false
        if (na == nb || na.contains(nb) || nb.contains(na)) return true
        val wa = na.split(' ').toSet(); val wb = nb.split(' ').toSet()
        val overlap = wa.intersect(wb).size
        return overlap >= (minOf(wa.size, wb.size) * 0.7).coerceAtLeast(3.0)
    }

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
                        o.optString("summary"), o.optLong("at"), o.optString("kind"))
                }
            }.toMutableList()
        } catch (_: Exception) { mutableListOf() }
    }

    private fun writeAll(c: Context, items: List<Entry>) {
        val a = JSONArray()
        items.forEach {
            a.put(JSONObject().put("url", it.url).put("title", it.title).put("source", it.source)
                .put("topic", it.topic).put("summary", it.summary).put("at", it.learnedAt).put("kind", it.kind))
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
        // Same book + a near-identical chapter already learned: keep the one entry, don't duplicate it.
        val dupIdx = all.indexOfFirst { normalize(it.topic) == normalize(e.topic) && sameChapter(it.title, e.title) }
        // Summary can be a full step-by-step (commands, code, numbered steps), so the cap is generous.
        val clean = e.copy(title = e.title.take(200), summary = e.summary.take(6000), topic = e.topic.take(60))
        if (dupIdx >= 0) {
            // Keep whichever version is more complete, but always refresh the "last seen" date.
            val old = all[dupIdx]
            all[dupIdx] = (if (clean.summary.length > old.summary.length) clean else old).copy(learnedAt = System.currentTimeMillis())
        } else {
            all.add(clean)
        }
        // Nothing is dropped: the library only grows, or shrinks per entry through compressAged().
        writeAll(c, all)
    }

    private fun shorten(text: String, target: Int): String {
        if (text.length <= target) return text
        var cut = text.take(target)
        val breakAt = maxOf(cut.lastIndexOf('\n'), cut.lastIndexOf(". ") + 1)
        if (breakAt > target * 0.4) cut = cut.substring(0, breakAt)
        return cut.trimEnd() + CONDENSED_MARK
    }

    /**
     * Shrinks chapters as they age -- never deletes them. A "technique" note is already short and
     * structured, so it is left alone. Call this occasionally (e.g. once per nightly learning run);
     * it only rewrites the file when something actually changed.
     */
    fun compressAged(c: Context) = synchronized(lock) {
        val now = System.currentTimeMillis()
        var changed = false
        val updated = readAll(c).map { e ->
            if (e.kind == "technique") return@map e
            val ageDays = (now - e.learnedAt) / DAY_MS
            val target = when {
                ageDays >= AGE_STAGE2_DAYS -> TARGET_STAGE2
                ageDays >= AGE_STAGE1_DAYS -> TARGET_STAGE1
                else -> return@map e
            }
            val base = e.summary.removeSuffix(CONDENSED_MARK)
            if (base.length <= target) return@map e
            changed = true
            e.copy(summary = shorten(base, target))
        }
        if (changed) writeAll(c, updated)
    }

    /** The library as books: one per topic, chapters inside in the order they were learned. */
    fun books(c: Context, query: String = ""): List<Book> = synchronized(lock) {
        val q = normalize(query)
        val grouped = readAll(c).groupBy { normalize(it.topic) }
        val books = grouped.values.mapNotNull { group ->
            val display = group.maxByOrNull { it.learnedAt }?.topic ?: return@mapNotNull null
            Book(display, group.sortedBy { it.learnedAt })
        }
        val filtered = if (q.isBlank()) books else books.mapNotNull { b ->
            if (normalize(b.topic).contains(q)) b
            else b.chapters.filter { normalize(it.title).contains(q) || normalize(it.summary).contains(q) }.takeIf { it.isNotEmpty() }?.let { Book(b.topic, it) }
        }
        filtered.sortedByDescending { it.chapters.maxOf { e -> e.learnedAt } }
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
