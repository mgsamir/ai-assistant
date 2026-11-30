package com.example.assistant

import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.net.HttpURLConnection
import java.net.URL

/**
 * Reads the public web WITHOUT any API key: RSS/Atom feeds, normal web pages, and YouTube's own
 * public caption tracks. Every response is size-capped. Nothing read here is ever executed.
 */
object WebReader {
    data class Item(val title: String, val link: String, val summary: String)

    private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    private const val MAX_BYTES = 1_500_000

    fun get(url: String, maxBytes: Int = MAX_BYTES): String? {
        if (!url.startsWith("https://")) return null
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 10000
            c.readTimeout = 15000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            if (c.responseCode !in 200..299) return null
            c.inputStream.use { s ->
                val buf = ByteArray(16 * 1024); val out = java.io.ByteArrayOutputStream()
                while (out.size() < maxBytes) { val n = s.read(buf); if (n < 0) break; out.write(buf, 0, n) }
                out.toString("UTF-8")
            }
        } catch (_: Exception) { null }
    }

    /** Parses RSS 2.0 and Atom feeds into simple items. */
    fun feed(url: String, limit: Int = 15): List<Item> {
        val xml = get(url) ?: return emptyList()
        val items = mutableListOf<Item>()
        try {
            val p = Xml.newPullParser()
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            p.setInput(xml.reader())
            var inItem = false; var title = ""; var link = ""; var summary = ""
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT && items.size < limit) {
                val name = p.name?.substringAfter(':')?.lowercase()
                if (ev == XmlPullParser.START_TAG) {
                    when {
                        name == "item" || name == "entry" -> { inItem = true; title = ""; link = ""; summary = "" }
                        inItem && name == "title" -> title = p.nextText()
                        inItem && name == "link" -> {
                            val href = p.getAttributeValue(null, "href")
                            if (href != null) { if (link.isEmpty() || p.getAttributeValue(null, "rel") == "alternate") link = href }
                            else link = p.nextText()
                        }
                        inItem && (name == "description" || name == "summary" || name == "content" || name == "encoded") ->
                            if (summary.isEmpty()) summary = p.nextText()
                        inItem && name == "videoid" -> link = "https://www.youtube.com/watch?v=" + p.nextText().trim()
                    }
                } else if (ev == XmlPullParser.END_TAG && (name == "item" || name == "entry")) {
                    inItem = false
                    if (title.isNotBlank() && link.startsWith("https://")) items += Item(title.trim(), link.trim(), htmlToText(summary).take(1500))
                }
                ev = p.next()
            }
        } catch (_: Exception) { }
        return items
    }

    /** Clean readable text from a web page (scripts, styles, menus and tags removed). */
    fun pageText(url: String, maxChars: Int = 8000): String? {
        val html = get(url) ?: return null
        val body = Regex("(?is)<article[^>]*>(.*?)</article>").find(html)?.groupValues?.get(1)
            ?: Regex("(?is)<main[^>]*>(.*?)</main>").find(html)?.groupValues?.get(1)
            ?: html
        return htmlToText(body).take(maxChars).takeIf { it.length > 200 }
    }

    fun htmlToText(html: String): String = html
        .replace(Regex("(?is)<(script|style|nav|header|footer|aside|form|svg|noscript)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?i)<br\\s*/?>|</p>|</h[1-6]>|</li>"), "\n")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\s*\\n\\s*"), "\n")
        .trim()

    /**
     * YouTube video -> text, without the YouTube API: reads the caption track (creator-made or
     * YouTube's automatic one) that the public watch page itself lists. Best-effort: returns null
     * when the video has no captions or YouTube refuses, and the caller falls back to the description.
     */
    fun youtubeTranscript(videoUrl: String, maxChars: Int = 9000): String? {
        val html = get(videoUrl) ?: return null
        val start = html.indexOf("\"captionTracks\":")
        if (start < 0) return null
        return try {
            val arrStart = html.indexOf('[', start)
            var depth = 0; var end = arrStart
            while (end < html.length) {
                when (html[end]) { '[' -> depth++; ']' -> { depth--; if (depth == 0) break } }
                end++
            }
            val tracks = JSONArray(html.substring(arrStart, end + 1))
            var best: JSONObject? = null
            for (i in 0 until tracks.length()) {
                val t = tracks.getJSONObject(i); val lang = t.optString("languageCode")
                if (best == null || lang.startsWith("en") || (lang.startsWith("hi") && !best.optString("languageCode").startsWith("en"))) best = t
            }
            val base = best?.optString("baseUrl")?.replace("\\u0026", "&") ?: return null
            val xml = get(base) ?: return null
            Regex("(?s)<text[^>]*>(.*?)</text>").findAll(xml).joinToString(" ") { htmlToText(it.groupValues[1]) }
                .replace("&#39;", "'").take(maxChars).takeIf { it.length > 100 }
        } catch (_: Exception) { null }
    }
}
