package com.example.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL

/**
 * Decides which public pages the assistant is allowed to read by itself, and remembers every
 * decision. Reading a domain requires BOTH of these:
 *  1. it is on SEED_ALLOWLIST (the owner's permanent trusted list) or was approved by him once
 *     after showing up as "pending" -- a domain neither trusted nor yet approved is never auto-read,
 *     and one he denied is never re-asked about;
 *  2. its own robots.txt allows the path, and it isn't blocking automated reading (captcha, login
 *     wall, 403, 429) -- this applies EXACTLY the same to a trusted-list domain as to any other,
 *     being on the list never skips it.
 * A site that blocks us is never retried. The owner is never asked or shown anything about a new or
 * skipped domain here -- it is quietly left pending (see pendingDomains/approveDomain/denyDomain),
 * logged, and left alone until he chooses to look.
 *
 * Internal functions take a plain `dir: File` (and, for robots.txt, an injected fetcher) so this
 * whole file is unit-testable on the JVM with a temp directory and a fake network -- no Android
 * Context and no real HTTP calls needed. The public Context-based functions are thin wrappers.
 */
object SourcePolicy {
    /**
     * The owner's permanent list of trusted domains, across every topic discussed so far (AI/models,
     * Android/mobile, programming, Linux, cybersecurity defense, networking, crypto, investment
     * education, market/tech news, science, hardware, health, India government/security). They get
     * EXACTLY the same robots.txt and block check as any other domain below -- being on this list
     * never skips that check.
     *
     * A domain NOT on this list is not auto-trusted: it goes into a pending queue for the owner to
     * approve once (see registerPendingDir/approveDomainDir), it is never silently read, and the
     * owner is never shown or asked about it until he actually looks at the pending list himself.
     */
    val SEED_ALLOWLIST: Set<String> = setOf(
        // AI and models
        "ai.google.dev", "huggingface.co", "qwenlm.github.io", "ai.meta.com", "docs.mistral.ai",
        "openai.com", "platform.openai.com", "anthropic.com", "docs.anthropic.com", "console.groq.com",
        "openrouter.ai", "ollama.com", "github.com", "github.blog", "developers.google.com", "fast.ai", "coursera.org",
        // Android and mobile development
        "developer.android.com", "android-developers.googleblog.com", "source.android.com",
        "flutter.dev", "reactnative.dev", "developer.apple.com",
        // Programming and coding
        "freecodecamp.org", "python.org", "docs.python.org", "khanacademy.org", "theodinproject.com",
        "exercism.org", "kotlinlang.org", "play.kotlinlang.org", "docs.oracle.com", "developer.mozilla.org",
        "typescriptlang.org", "doc.rust-lang.org", "go.dev", "git-scm.com", "docs.github.com",
        "postgresql.org", "sqlite.org", "stackoverflow.com",
        // Linux and open source
        "man7.org", "kernel.org", "linuxjourney.com", "ubuntu.com", "debian.org", "wiki.archlinux.org",
        "training.linuxfoundation.org", "gnu.org", "access.redhat.com",
        // Cybersecurity (defense and understanding)
        "attack.mitre.org", "nvd.nist.gov", "cve.mitre.org", "nist.gov", "csrc.nist.gov", "owasp.org",
        "cisa.gov", "cert-in.org.in", "msrc.microsoft.com", "projectzero.google", "sans.org",
        "cybrary.it", "netacad.com", "tryhackme.com", "hackthebox.com",
        "bleepingcomputer.com", "thehackernews.com", "feedburner.com", "hnrss.org", "lwn.net",
        // Networking
        "cloudflare.com", "rfc-editor.org",
        // Crypto and blockchain (basics/official only)
        "bitcoin.org", "ethereum.org", "coinbase.com", "sec.gov", "rbi.org.in",
        // Investment and markets (education only -- see the assistant's own rule against stock-pick/guaranteed-return advice)
        "investor.sebi.gov.in", "investor.gov", "nseindia.com", "amfiindia.com", "investopedia.com",
        "bogleheads.org", "bseindia.com",
        // Market and economy news (headlines)
        "reuters.com", "bloomberg.com", "ft.com", "economictimes.indiatimes.com", "livemint.com", "moneycontrol.com",
        // Tech news
        "arstechnica.com", "theverge.com", "techcrunch.com", "news.ycombinator.com", "bbc.com",
        // Science and research
        "arxiv.org", "wikipedia.org", "ocw.mit.edu",
        // Hardware and devices
        "raspberrypi.com", "docs.arduino.cc", "learn.adafruit.com",
        // Health (general info)
        "who.int", "cdc.gov", "nhs.uk",
        // India government (tech and security)
        "meity.gov.in",
        // Discovery/meta (search and video lookup, not content itself)
        "youtube.com"
    )

    data class Decision(val allowed: Boolean, val reason: String)

    private const val ROBOTS_TTL_MS = 24 * 60 * 60 * 1000L
    private const val MIN_GAP_MS = 2000L
    private val lock = Any()
    private val lastRequestAt = HashMap<String, Long>()

    internal fun robotsCacheFile(dir: File) = File(dir, "robots_cache.json")
    internal fun manualCheckFile(dir: File) = File(dir, "manual_check.json")
    internal fun logFile(dir: File) = File(dir, "source_policy_log.txt")
    internal fun domainsFile(dir: File) = File(dir, "pending_domains.json")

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

    // ---------- domains outside SEED_ALLOWLIST: owner approves each one, once ----------
    data class PendingDomainEntry(val domain: String, val url: String, val at: Long)

    private fun readDomains(f: File): MutableMap<String, JSONObject> {
        if (!f.exists()) return mutableMapOf()
        return try {
            val o = JSONObject(f.readText())
            val m = mutableMapOf<String, JSONObject>()
            val keys = o.keys()
            while (keys.hasNext()) { val k = keys.next(); m[k] = o.getJSONObject(k) }
            m
        } catch (_: Exception) { mutableMapOf() }
    }

    private fun writeDomains(f: File, m: Map<String, JSONObject>) {
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k, v) }
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(f)
    }

    /** "pending" / "approved" / "denied", or null if this host has never been seen before. */
    internal fun domainStatusDir(dir: File, host: String): String? = synchronized(lock) {
        readDomains(domainsFile(dir))[host]?.optString("status")
    }

    /** Records a new domain as pending approval. Returns true only the first time -- a domain already
     *  known (pending, approved or denied) is left exactly as it was. */
    internal fun registerPendingDir(dir: File, host: String, url: String): Boolean = synchronized(lock) {
        val f = domainsFile(dir)
        val m = readDomains(f)
        if (m.containsKey(host)) return@synchronized false
        m[host] = JSONObject().put("url", url).put("at", System.currentTimeMillis()).put("status", "pending")
        writeDomains(f, m)
        true
    }

    internal fun approveDomainDir(dir: File, host: String) = synchronized(lock) {
        val f = domainsFile(dir)
        val m = readDomains(f)
        val e = m[host] ?: JSONObject().put("url", "").put("at", System.currentTimeMillis())
        e.put("status", "approved")
        m[host] = e
        writeDomains(f, m)
    }

    /** A denied domain is never re-asked about -- same spirit as denied Upgrades. */
    internal fun denyDomainDir(dir: File, host: String) = synchronized(lock) {
        val f = domainsFile(dir)
        val m = readDomains(f)
        val e = m[host] ?: JSONObject().put("url", "").put("at", System.currentTimeMillis())
        e.put("status", "denied")
        m[host] = e
        writeDomains(f, m)
    }

    internal fun pendingDomainsDir(dir: File): List<PendingDomainEntry> = synchronized(lock) {
        readDomains(domainsFile(dir)).filter { it.value.optString("status") == "pending" }
            .map { (h, e) -> PendingDomainEntry(h, e.optString("url"), e.optLong("at")) }
            .sortedBy { it.at }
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
     * Should the assistant read this URL right now? Checks, in order:
     *  1. already known to block us (never retried)
     *  2. on the trusted list, or a domain the owner already approved -- if a domain was denied, or
     *     is neither trusted nor yet approved, it is skipped and (the first time) queued as pending;
     *     the owner is never asked or shown anything about it here, he only sees it if he opens the
     *     pending list himself
     *  3. robots.txt (cached 24h), for any domain that passed step 2
     * Every decision is logged either way.
     */
    internal fun checkDir(dir: File, url: String, fetchRobots: (String) -> String?): Decision {
        if (isManualCheckDir(dir, url)) {
            val d = Decision(false, "previously blocked (captcha/login/403/429); not retried")
            logDir(dir, url, false, d.reason)
            return d
        }
        val h = host(url)
        if (h == null) {
            val d = Decision(false, "not a valid https URL")
            logDir(dir, url, false, d.reason)
            return d
        }
        val status = domainStatusDir(dir, h)
        if (!isSeedTrusted(url) && status != "approved") {
            val d = when (status) {
                "denied" -> Decision(false, "domain was denied by the owner; not read")
                else -> {
                    val wasNew = registerPendingDir(dir, h, url)
                    Decision(false, if (wasNew) "new domain outside the trusted list; added to pending approval"
                                     else "domain still awaiting the owner's approval; not read yet")
                }
            }
            logDir(dir, url, false, d.reason)
            return d
        }
        val rules = rulesForDir(dir, url, fetchRobots)
        if (isPathDisallowed(urlPath(url), rules)) {
            val d = Decision(false, "robots.txt disallows this path")
            logDir(dir, url, false, d.reason)
            return d
        }
        val d = Decision(true, if (isSeedTrusted(url)) "trusted-list domain; robots.txt allows this path" else "owner-approved domain; robots.txt allows this path")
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

    /** Domains waiting for the owner's one-time approval, oldest first. */
    fun pendingDomains(c: Context): List<PendingDomainEntry> = pendingDomainsDir(c.filesDir)

    /** Approves a domain by name or by a URL on it (matched against the pending list); true if found. */
    fun approveDomain(c: Context, nameOrUrl: String): Boolean {
        val h = (host(nameOrUrl) ?: nameOrUrl.trim().lowercase().removePrefix("www."))
        val match = pendingDomains(c).map { it.domain }.firstOrNull { it == h || it.contains(h) || h.contains(it) } ?: return false
        approveDomainDir(c.filesDir, match)
        return true
    }

    /** Denies a domain by name or by a URL on it; true if found. It is never asked about again. */
    fun denyDomain(c: Context, nameOrUrl: String): Boolean {
        val h = (host(nameOrUrl) ?: nameOrUrl.trim().lowercase().removePrefix("www."))
        val match = pendingDomains(c).map { it.domain }.firstOrNull { it == h || it.contains(h) || h.contains(it) } ?: return false
        denyDomainDir(c.filesDir, match)
        return true
    }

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
    fun feedIfAllowed(c: Context, url: String, limit: Int = 15): List<WebReader.Item> = feedIfAllowedDetailed(c, url, limit).items

    data class FeedFetch(val status: Int, val items: List<WebReader.Item>)

    /**
     * Same as [feedIfAllowed], but also returns the HTTP status (-2 if policy itself refused the
     * read, e.g. pending/denied/robots-disallowed/previously-blocked) so a caller such as
     * SourceLinkHealer can tell "this exact link is gone (404)" apart from "not allowed to read it".
     */
    fun feedIfAllowedDetailed(c: Context, url: String, limit: Int = 15): FeedFetch {
        if (!check(c, url).allowed) return FeedFetch(-2, emptyList())
        waitForSlot(url)
        val (status, body) = WebReader.getWithStatus(url, 1_500_000)
        reportFetchResult(c, url, status, body)
        val items = if (status in 200..299 && body != null) WebReader.itemsFromFeedXml(body, limit) else emptyList()
        return FeedFetch(status, items)
    }
}
