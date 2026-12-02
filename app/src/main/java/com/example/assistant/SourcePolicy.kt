package com.example.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL

/**
 * Decides which public pages the assistant is allowed to read by itself, and remembers every
 * decision. The SAME rule applies to every domain, the seed-trusted ones included (see
 * SEED_ALLOWLIST): its robots.txt must allow the path, and the site must not be blocking
 * automated reading (captcha, login wall, 403, 429). A site that blocks us is never retried.
 * Nothing here ever asks the owner about an unknown site or shows it to him -- it is just quietly
 * skipped, logged, and left alone; only what passes this check is ever read, learned from, or
 * cited as a source link.
 *
 * Internal functions take a plain `dir: File` (and, for robots.txt, an injected fetcher) so this
 * whole file is unit-testable on the JVM with a temp directory and a fake network -- no Android
 * Context and no real HTTP calls needed. The public Context-based functions are thin wrappers.
 */
object SourcePolicy {
    /**
     * A well-known starting point of trusted domains. They get EXACTLY the same robots.txt and
     * block check as any other domain below -- being on this list never skips that check. Any
     * other domain the assistant finds through its own curiosity/search is judged by that same
     * general rule, not by whether it is named here.
     */
    val SEED_ALLOWLIST: Set<String> = setOf(
        "developer.android.com", "kotlinlang.org", "developer.mozilla.org", "nvd.nist.gov",
        "cisa.gov", "github.com", "github.blog", "huggingface.co", "arxiv.org", "lwn.net",
        "android-developers.googleblog.com", "bleepingcomputer.com", "thehackernews.com",
        "feedburner.com", "hnrss.org", "ollama.com", "youtube.com"
    )

    data class Decision(val allowed: Boolean, val reason: String)

    private const val ROBOTS_TTL_MS = 24 * 60 * 60 * 1000L
    private const val MIN_GAP_MS = 2000L
    private val lock = Any()
    private val lastRequestAt = HashMap<String, Long>()

    internal fun robotsCacheFile(dir: File) = File(dir, "robots_cache.json")
    internal fun manualCheckFile(dir: File) = File(dir, "manual_check.json")
    internal fun logFile(dir: File) = File(dir, "source_policy_log.txt")

    fun host(url: String): String? = try { URL(url).host?.removePrefix("www.")?.lowercase() } catch (_: Exception) { null }
    private fun urlPath(url: String): String = try { URL(url).path.ifEmpty { "/" } } catch (_: Exception) { "/" }

    fun isSeedTrusted(url: String): Boolean {
        val h = host(url) ?: return false
        return SEED_ALLOWLIST.any { h == it || h.endsWith(".$it") }
    }

    // ---------- robots.txt: parse + 24h cache ----------
    /** Only the "User-agent: *" group is honored; good enough for simple, well-behaved reading. */
    internal fun parseDisallow(txt: String): List<String> {
        val out = mutableListOf<String>()
        var inStar = false
        for (raw in txt.lines()) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val i = line.indexOf(':')
            if (i < 0) continue
            val key = line.substring(0, i).trim().lowercase()
            val value = line.substring(i + 1).trim()
            when (key) {
                "user-agent" -> inStar = (value == "*")
                "disallow" -> if (inStar && value.isNotEmpty()) out += value
            }
        }
        return out
    }

    private fun isPathDisallowed(p: String, rules: List<String>): Boolean = rules.any { rule -> rule == "/" || p.startsWith(rule) }

    private fun readRobotsCache(f: File): MutableMap<String, Pair<List<String>, Long>> {
        if (!f.exists()) return mutableMapOf()
        return try {
            val o = JSONObject(f.readText())
            val m = mutableMapOf<String, Pair<List<String>, Long>>()
            val keys = o.keys()
            while (keys.hasNext()) {
                val h = keys.next()
                val e = o.getJSONObject(h)
                val arr = e.getJSONArray("rules")
                val rules = (0 until arr.length()).map { arr.getString(it) }
                m[h] = rules to e.getLong("at")
            }
            m
        } catch (_: Exception) { mutableMapOf() }
    }

    private fun writeRobotsCache(f: File, m: Map<String, Pair<List<String>, Long>>) {
        val o = JSONObject()
        m.forEach { (h, v) -> o.put(h, JSONObject().put("rules", JSONArray(v.first)).put("at", v.second)) }
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(f)
    }

    /** Robots.txt rules for a URL's host: served from the 24h cache when fresh, else fetched once. */
    internal fun rulesForDir(dir: File, url: String, fetchRobots: (String) -> String?): List<String> = synchronized(lock) {
        val h = host(url) ?: return@synchronized emptyList()
        val f = robotsCacheFile(dir)
        val cache = readRobotsCache(f)
        val now = System.currentTimeMillis()
        val cached = cache[h]
        if (cached != null && now - cached.second < ROBOTS_TTL_MS) return@synchronized cached.first
        val body = fetchRobots("https://$h/robots.txt") ?: ""
        val rules = parseDisallow(body)
        cache[h] = rules to now
        writeRobotsCache(f, cache)
        rules
    }

    // ---------- sites that blocked us: logged once, never retried ----------
    private fun readManualCheck(f: File): MutableSet<String> =
        if (!f.exists()) mutableSetOf() else try {
            val a = JSONArray(f.readText())
            (0 until a.length()).map { a.getString(it) }.toMutableSet()
        } catch (_: Exception) { mutableSetOf() }

    private fun writeManualCheck(f: File, s: Set<String>) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(JSONArray(s.toList()).toString())
        tmp.renameTo(f)
    }

    internal fun isManualCheckDir(dir: File, url: String): Boolean = synchronized(lock) { readManualCheck(manualCheckFile(dir)).contains(url) }

    internal fun markManualCheckDir(dir: File, url: String) = synchronized(lock) {
        val f = manualCheckFile(dir)
        val s = readManualCheck(f)
        s.add(url)
        writeManualCheck(f, s)
    }

    /** True if a fetched page's status or body looks like a block (captcha, login wall, denied). */
    internal fun looksBlocked(status: Int, body: String?): Boolean {
        if (status == 403 || status == 429) return true
        if (body == null) return false
        val b = body.take(4000).lowercase()
        return listOf("captcha", "are you a human", "verify you are human", "access denied",
            "please enable javascript and cookies", "sign in to continue", "unusual traffic").any { b.contains(it) }
    }

    // ---------- at least 2 seconds between two requests to the same domain ----------
    internal fun waitForSlotHost(hostName: String, sleep: (Long) -> Unit = { Thread.sleep(it) }) = synchronized(lock) {
        val last = lastRequestAt[hostName] ?: 0L
        val wait = MIN_GAP_MS - (System.currentTimeMillis() - last)
        if (wait > 0) sleep(wait)
        lastRequestAt[hostName] = System.currentTimeMillis()
    }

    // ---------- logging: every decision, with its reason ----------
    internal fun logDir(dir: File, url: String, allowed: Boolean, reason: String) {
        try {
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ENGLISH).format(java.util.Date())
            val f = logFile(dir)
            f.appendText("$stamp\t${if (allowed) "ALLOW" else "SKIP"}\t$url\t$reason\n")
            if (f.length() > 2_000_000) f.writeText(f.readLines().takeLast(5000).joinToString("\n", postfix = "\n"))
        } catch (_: Exception) { }
    }

    /**
     * Should the assistant read this URL right now? Checks, in order: already known to block us
     * (never retried), then robots.txt (cached 24h). Logs every decision either way. Whether the
     * domain is on SEED_ALLOWLIST only changes the logged reason, never the outcome.
     */
    internal fun checkDir(dir: File, url: String, fetchRobots: (String) -> String?): Decision {
        if (isManualCheckDir(dir, url)) {
            val d = Decision(false, "previously blocked (captcha/login/403/429); not retried")
            logDir(dir, url, false, d.reason)
            return d
        }
        val rules = rulesForDir(dir, url, fetchRobots)
        if (isPathDisallowed(urlPath(url), rules)) {
            val d = Decision(false, "robots.txt disallows this path")
            logDir(dir, url, false, d.reason)
            return d
        }
        val d = Decision(true, if (isSeedTrusted(url)) "seed-trusted domain; robots.txt allows this path" else "robots.txt allows this path; no known block")
        logDir(dir, url, true, d.reason)
        return d
    }

    /** Call after actually fetching a page: if it looks blocked, remember that so it is never retried. */
    internal fun reportFetchResultDir(dir: File, url: String, status: Int, body: String?) {
        if (looksBlocked(status, body)) {
            markManualCheckDir(dir, url)
            logDir(dir, url, false, "blocked on fetch (status $status); added to manual-check, will not retry")
        }
    }

    // ---------- Context-based public API ----------
    fun check(c: Context, url: String): Decision = checkDir(c.filesDir, url) { WebReader.get(it, 200_000) }
    fun reportFetchResult(c: Context, url: String, status: Int, body: String?) = reportFetchResultDir(c.filesDir, url, status, body)
    fun waitForSlot(url: String) { host(url)?.let { waitForSlotHost(it) } }

    /**
     * The one entry point learning code should use to read a page's clean text, instead of calling
     * WebReader directly: applies the per-domain 2-second gap, the robots.txt + manual-check gate,
     * fetches the page, and remembers a fresh block if it finds one. Prefer a source's own RSS/API
     * (see [feedIfAllowed]) over this whenever one exists -- this is for the article page itself.
     */
    fun pageTextIfAllowed(c: Context, url: String, maxChars: Int = 8000): String? {
        if (!check(c, url).allowed) return null
        waitForSlot(url)
        val (status, body) = WebReader.getWithStatus(url, 1_500_000)
        reportFetchResult(c, url, status, body)
        if (status !in 200..299 || body == null) return null
        return WebReader.textFromHtml(body, maxChars)
    }

    /** Same gating as [pageTextIfAllowed], for a source's RSS/Atom feed (preferred over scraping its pages). */
    fun feedIfAllowed(c: Context, url: String, limit: Int = 15): List<WebReader.Item> {
        if (!check(c, url).allowed) return emptyList()
        waitForSlot(url)
        val (status, body) = WebReader.getWithStatus(url, 1_500_000)
        reportFetchResult(c, url, status, body)
        if (status !in 200..299 || body == null) return emptyList()
        return WebReader.itemsFromFeedXml(body, limit)
    }
}
