package com.example.assistant

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Keeps the fixed source list (LearningSources.all) working when a site changes its feed URL.
 * A source's URL is never silently rewritten in place -- an override is stored under the source's
 * NAME, and is only ever recorded onto a domain already on SourcePolicy's trusted list, so this can
 * never be used to sneak in a brand-new untrusted domain. Nothing here asks the owner anything; it
 * is purely "keep an already-trusted source reachable", logged for him to review if he wants to.
 *
 * Internal functions take a plain `dir: File` so this is unit-testable on the JVM with a temp
 * directory and no Android Context; the public Context-based functions are thin wrappers.
 */
object SourceLinkHealer {
    /** A source only gets searched for a replacement after this many CONSECUTIVE "404 Not Found" results. */
    private const val FAIL_THRESHOLD = 3
    private val lock = Any()

    internal fun failsFile(dir: File) = File(dir, "source_fail_counts.json")
    internal fun overridesFile(dir: File) = File(dir, "source_url_overrides.json")
    internal fun healLogFile(dir: File) = File(dir, "source_heal_log.txt")

    private fun readIntMap(f: File): MutableMap<String, Int> {
        if (!f.exists()) return mutableMapOf()
        return try {
            val o = JSONObject(f.readText())
            val m = mutableMapOf<String, Int>()
            val keys = o.keys()
            while (keys.hasNext()) { val k = keys.next(); m[k] = o.optInt(k) }
            m
        } catch (_: Exception) { mutableMapOf() }
    }

    private fun writeIntMap(f: File, m: Map<String, Int>) {
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k, v) }
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(f)
    }

    private fun readOverrides(f: File): MutableMap<String, String> {
        if (!f.exists()) return mutableMapOf()
        return try {
            val o = JSONObject(f.readText())
            val m = mutableMapOf<String, String>()
            val keys = o.keys()
            while (keys.hasNext()) { val k = keys.next(); m[k] = o.optString(k) }
            m
        } catch (_: Exception) { mutableMapOf() }
    }

    private fun writeOverrides(f: File, m: Map<String, String>) {
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k, v) }
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(f)
    }

    /** The URL to actually use for this source: its healed replacement if it has one, else its own. */
    internal fun resolvedUrlDir(dir: File, sourceName: String, defaultUrl: String): String = synchronized(lock) {
        readOverrides(overridesFile(dir))[sourceName] ?: defaultUrl
    }

    internal fun setOverrideDir(dir: File, sourceName: String, newUrl: String) = synchronized(lock) {
        val f = overridesFile(dir)
        val m = readOverrides(f)
        m[sourceName] = newUrl
        writeOverrides(f, m)
        val cf = failsFile(dir)
        val cm = readIntMap(cf)
        if (cm.remove(sourceName) != null) writeIntMap(cf, cm)
    }

    internal fun logHealDir(dir: File, sourceName: String, oldUrl: String, newUrl: String?, reason: String) {
        try {
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ENGLISH).format(java.util.Date())
            healLogFile(dir).appendText("$stamp\t$sourceName\told=$oldUrl\tnew=${newUrl ?: "(none found)"}\t$reason\n")
        } catch (_: Exception) { }
    }

    /**
     * Records one fetch result for a source. Only a clean HTTP 404 counts as "this link is gone" --
     * a timeout, a policy skip or any other code is left alone (too ambiguous/transient to act on).
     * A success resets the counter. Returns true exactly when this call just crossed FAIL_THRESHOLD
     * consecutive 404s, meaning the caller should now look for a replacement.
     */
    internal fun noteResultDir(dir: File, sourceName: String, status: Int): Boolean = synchronized(lock) {
        val f = failsFile(dir)
        val m = readIntMap(f)
        if (status != 404) {
            if (status in 200..299 && m.remove(sourceName) != null) writeIntMap(f, m)
            return@synchronized false
        }
        val n = (m[sourceName] ?: 0) + 1
        m[sourceName] = n
        writeIntMap(f, m)
        n >= FAIL_THRESHOLD
    }

    // ---------- Context-based public API ----------
    fun resolvedUrl(c: Context, source: LearningSources.Source): String = resolvedUrlDir(c.filesDir, source.name, source.url)

    /**
     * Call after fetching a source's current URL. If the link looks permanently gone, searches the
     * open web for the source's own official feed, but will only ever adopt a replacement that lands
     * on a domain SourcePolicy already trusts -- this heals a known source, it never grants trust to
     * a new one. Every outcome (healed, or no safe replacement found) is logged either way.
     */
    fun noteResultAndHealIfNeeded(c: Context, source: LearningSources.Source, status: Int) {
        val shouldTryHeal = noteResultDir(c.filesDir, source.name, status)
        if (!shouldTryHeal) return
        val currentUrl = resolvedUrl(c, source)
        val trusted = SourcePolicy.trustedDomains(c)
        val candidates = (Curiosity.searchWeb("${source.name} official RSS feed", 5) + Curiosity.searchWeb("${source.name} official site", 3))
            .distinctBy { it.link }
        for (r in candidates) {
            if (!SourcePolicy.isSeedTrusted(r.link, trusted)) continue // never adopt a URL outside the trusted list
            val fetch = SourcePolicy.feedIfAllowedDetailed(c, r.link, 3)
            if (fetch.status in 200..299 && fetch.items.isNotEmpty()) {
                setOverrideDir(c.filesDir, source.name, r.link)
                logHealDir(c.filesDir, source.name, currentUrl, r.link, "auto-healed: old link returned 404 $FAIL_THRESHOLD+ times in a row; replaced with a working feed on an already-trusted domain")
                return
            }
        }
        logHealDir(c.filesDir, source.name, currentUrl, null, "old link returned 404 $FAIL_THRESHOLD+ times in a row; searched for a replacement but found none on a trusted domain -- left as-is")
    }
}
