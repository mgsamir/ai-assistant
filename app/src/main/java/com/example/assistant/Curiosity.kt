package com.example.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * The assistant's own curiosity -- what it WANTS to learn next, growing like a child's interests.
 *
 *  - It starts with a few seed interests (its field: cyber defense, Linux, AI, coding, automation).
 *  - Every time the brain studies something, it names one related thing it is curious about next;
 *    that becomes (or strengthens) an interest.
 *  - Questions the owner asks also feed its curiosity, so it learns more about what matters to him.
 *  - Each night it picks interests by itself and searches the open web and YouTube for them -- no API key.
 *    Instagram/Facebook/Twitter(X) public posts can surface here too now that SourcePolicy trusts those
 *    domains; same rules apply to them as to every other source (robots.txt, no login, permanently
 *    skipped the moment a login/block wall is detected -- see SourcePolicy.looksBlocked).
 *  - YouTube channels that keep teaching it useful things are "followed" automatically.
 *
 * Attacks are studied too (how they work, how to detect and defend); a goal of targeting a specific person is never kept.
 */
object Curiosity {
    data class Interest(val topic: String, val score: Double, val studied: Int, val lastStudied: Long)
    data class Channel(val id: String, val name: String, val useful: Int)

    private const val KEY_INTERESTS = "curiosity_interests"
    private const val KEY_CHANNELS = "curiosity_channels"
    private const val KEY_QUESTIONS = "curiosity_questions"
    private const val MAX_INTERESTS = 200
    private const val MAX_CHANNELS = 40
    private val lock = Any()

    private val SEEDS = listOf(
        "Android phone security tips", "Linux command line basics", "home Wi-Fi router security",
        "new open source AI models", "on-device AI on Android", "Kotlin Android development",
        "Python automation scripts", "how malware apps are detected", "latest CVE vulnerabilities explained",
        "firewall configuration Linux", "how phishing attacks work", "how stalkerware works"
    )

    /**
     * It may be curious about how attacks work (phishing, stalkerware, password cracking, malware...)
     * -- a defender has to understand both good and bad. What it never keeps is a goal of doing it to
     * a specific person or account ("hack someone's WhatsApp", "track my wife's location").
     */
    private val FORBIDDEN = Regex("(?i)\\b(hack|hacking|break into|get into|access|spy on|track|tracking|stalk|read)\\b.{0,25}\\b(someone|somebody|my (wife|husband|girlfriend|boyfriend|friend|neighbou?r|boss)|a person|another person|other people|his|her|their)\\b")

    /** Attack topics are studied as "how it works and how to defend against it". */
    private val ATTACK = Regex("(?i)\\b(hack|hacking|exploit|phishing|malware|ransomware|keylogger|stalkerware|spyware|crack|cracking|ddos|botnet|trojan|rootkit|sql injection|xss|brute force|tracking|spy)\\b")
    fun framed(topic: String): String =
        if (ATTACK.containsMatchIn(topic) && !topic.contains("defend", true) && !topic.contains("detect", true)) "$topic: how it works and how to detect and defend" else topic

    fun allowed(topic: String) = topic.length in 3..80 && !FORBIDDEN.containsMatchIn(topic)

    /** Words (padded with spaces, lowercase) that mark a sentence about the owner, not a study topic. */
    private val PERSONAL_WORDS = listOf(" person speaking ", " the user ", " the owner ", " this person ",
        " the speaker ", " abhi left ", " mera ", " meri ", " mujhe ", " my ", " me ", " i ", " you ")

    /**
     * Turns raw text from the brain (or a question from the owner) into one short study topic, or
     * returns null when it is not a usable topic: a question, a numbered list, a sentence about the
     * owner, or something too long. This is what stops junk like "1. Birthdate of the person
     * speaking\n2. Current Christmas date..." from ever becoming an interest.
     */
    fun cleanTopic(raw: String): String? {
        if (raw.contains('?')) return null
        // The brain sometimes writes a literal backslash-n instead of a real newline; keep only the first item.
        var t = raw.replace("\\n", "\n").lines().firstOrNull()?.trim() ?: return null
        t = t.replace(Regex("^(\\d+\\.|\\d+\\)|-|\\*|•)\\s*"), "")   // leading "1." / "1)" / bullet
        t = t.replace(Regex("\\s(\\d+\\.|\\d+\\))\\s.*$"), "")            // "topic 2. more" -> "topic"
        t = t.trim().trimEnd('.', ':', ',', ';').replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty() || t.split(' ').size > 8) return null
        val padded = " ${t.lowercase()} "
        if (PERSONAL_WORDS.any { padded.contains(it) }) return null
        return t.takeIf { allowed(it) }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("p", Context.MODE_PRIVATE)

    fun interests(c: Context): List<Interest> = synchronized(lock) {
        val raw = prefs(c).getString(KEY_INTERESTS, null)
        if (raw == null) return@synchronized SEEDS.map { Interest(it, 1.0, 0, 0L) }
        try {
            val a = JSONArray(raw)
            // Saved junk from earlier versions is cleaned (or dropped) here, so it disappears from the screen too.
            (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { Interest(it.optString("t"), it.optDouble("s", 1.0), it.optInt("n"), it.optLong("l")) } }
                .mapNotNull { i -> cleanTopic(i.topic)?.let { i.copy(topic = it) } }
        } catch (_: Exception) { SEEDS.map { Interest(it, 1.0, 0, 0L) } }
    }

    private fun save(c: Context, list: List<Interest>) {
        val a = JSONArray()
        list.sortedByDescending { it.score }.take(MAX_INTERESTS).forEach {
            a.put(JSONObject().put("t", it.topic).put("s", it.score).put("n", it.studied).put("l", it.lastStudied))
        }
        prefs(c).edit().putString(KEY_INTERESTS, a.toString()).apply()
    }

    /** Strengthens an interest (or adds a new one). */
    fun grow(c: Context, topic: String, by: Double = 1.0) = synchronized(lock) {
        val cleaned = cleanTopic(topic) ?: return@synchronized
        val t = framed(cleaned).take(80)
        if (!allowed(t) || t.lowercase().startsWith("none")) return@synchronized
        val list = interests(c).toMutableList()
        val i = list.indexOfFirst { it.topic.equals(t, true) }
        if (i >= 0) list[i] = list[i].copy(score = list[i].score + by) else list += Interest(t, by, 0, 0L)
        save(c, list)
    }

    /**
     * Picks what to study tonight: mostly the strongest interests it hasn't studied recently,
     * plus one random one so it keeps exploring.
     */
    fun pick(c: Context, n: Int): List<Interest> = synchronized(lock) {
        val now = System.currentTimeMillis()
        val ranked = interests(c).sortedByDescending { it.score / (1 + it.studied * 0.5) * (if (now - it.lastStudied < 3L * 86_400_000) 0.3 else 1.0) }
        val top = ranked.take((n - 1).coerceAtLeast(1)).toMutableList()
        ranked.drop(top.size).randomOrNull()?.let { if (top.size < n) top += it }
        top
    }

    fun markStudied(c: Context, topic: String) = synchronized(lock) {
        val list = interests(c).toMutableList()
        val i = list.indexOfFirst { it.topic.equals(topic, true) }
        if (i >= 0) { list[i] = list[i].copy(studied = list[i].studied + 1, lastStudied = System.currentTimeMillis()) } else list += Interest(topic, 1.0, 1, System.currentTimeMillis())
        save(c, list)
    }

    // ---------- the owner's questions feed curiosity ----------
    fun noteQuestion(c: Context, q: String) = synchronized(lock) {
        val t = q.trim()
        if (t.length < 12 || t.length > 300) return@synchronized
        val a = try { JSONArray(prefs(c).getString(KEY_QUESTIONS, "[]")) } catch (_: Exception) { JSONArray() }
        a.put(t)
        while (a.length() > 30) a.remove(0)
        prefs(c).edit().putString(KEY_QUESTIONS, a.toString()).apply()
    }

    /** Hands over the questions collected since last night and clears them. */
    fun takeQuestions(c: Context): List<String> = synchronized(lock) {
        val a = try { JSONArray(prefs(c).getString(KEY_QUESTIONS, "[]")) } catch (_: Exception) { JSONArray() }
        prefs(c).edit().remove(KEY_QUESTIONS).apply()
        (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
    }

    // ---------- YouTube channels it follows by itself ----------
    fun channels(c: Context): List<Channel> = synchronized(lock) {
        try {
            val a = JSONArray(prefs(c).getString(KEY_CHANNELS, "[]"))
            (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { Channel(it.optString("id"), it.optString("name"), it.optInt("u")) } }
        } catch (_: Exception) { emptyList() }
    }

    /** A channel whose video taught something useful earns a point; at 2 points it is followed. */
    fun creditChannel(c: Context, id: String, name: String) = synchronized(lock) {
        if (!Regex("UC[\\w-]{22}").matches(id)) return@synchronized
        val list = channels(c).toMutableList()
        val i = list.indexOfFirst { it.id == id }
        if (i >= 0) list[i] = list[i].copy(useful = list[i].useful + 1) else list += Channel(id, name.take(60), 1)
        val a = JSONArray()
        list.sortedByDescending { it.useful }.take(MAX_CHANNELS).forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("u", it.useful)) }
        prefs(c).edit().putString(KEY_CHANNELS, a.toString()).apply()
    }

    /** Channels it now follows, as learning sources (read through YouTube's public feed). */
    fun followedSources(c: Context): List<LearningSources.Source> = channels(c).filter { it.useful >= 2 }.map {
        LearningSources.Source("${it.name} (YouTube, found by itself)", "https://www.youtube.com/feeds/videos.xml?channel_id=${it.id}", "self-found")
    }

    // ---------- searching the open web without any API ----------
    /** Web search through DuckDuckGo's plain HTML page (no key). Returns result links. */
    fun searchWeb(query: String, limit: Int = 4): List<WebReader.Item> {
        val html = WebReader.get("https://html.duckduckgo.com/html/?q=" + URLEncoder.encode(query, "UTF-8")) ?: return emptyList()
        return Regex("(?s)class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>").findAll(html).mapNotNull { m ->
            var link = m.groupValues[1].replace("&amp;", "&")
            Regex("uddg=([^&]+)").find(link)?.let { link = java.net.URLDecoder.decode(it.groupValues[1], "UTF-8") }
            if (link.startsWith("//")) link = "https:$link"
            val title = WebReader.htmlToText(m.groupValues[2])
            if (link.startsWith("https://") && !link.contains("duckduckgo.com") && !link.contains("youtube.com")) WebReader.Item(title, link, "") else null
        }.distinctBy { it.link }.take(limit).toList()
    }

    /** YouTube search through the normal public results page (no key). Returns video links. */
    fun searchYouTube(query: String, limit: Int = 2): List<WebReader.Item> {
        val html = WebReader.get("https://www.youtube.com/results?search_query=" + URLEncoder.encode(query, "UTF-8")) ?: return emptyList()
        return Regex("\"videoRenderer\":\\{\"videoId\":\"([\\w-]{11})\".{0,600}?\"title\":\\{\"runs\":\\[\\{\"text\":\"(.*?)\"\\}")
            .findAll(html).map { WebReader.Item(it.groupValues[2].replace("\\u0026", "&"), "https://www.youtube.com/watch?v=" + it.groupValues[1], "") }
            .distinctBy { it.link }.take(limit).toList()
    }

    /** Channel id/name plus the video's own public description -- never its captions/transcript or audio/frames. */
    data class VideoInfo(val channelId: String?, val channelName: String, val description: String)

    /**
     * Pure parser (no network) over a YouTube watch page's HTML: used by [[videoInfo]] and directly
     * unit-tested. Only reads fields the page already publishes about itself (channel, description) --
     * this is still just "the video's own words about itself", never the spoken/visual content of the
     * video, so it stays well short of real audio or vision understanding.
     */
    internal fun parseVideoInfo(html: String): VideoInfo {
        val id = Regex("\"channelId\":\"(UC[\\w-]{22})\"").find(html)?.groupValues?.get(1)
        val name = Regex("\"ownerChannelName\":\"(.*?)\"").find(html)?.groupValues?.get(1) ?: "YouTube channel"
        val rawDescription = Regex("\"shortDescription\":\"((?:\\\\.|[^\"\\\\])*)\"").find(html)?.groupValues?.get(1) ?: ""
        return VideoInfo(id, name, unescapeYoutubeJsonString(rawDescription))
    }

    /** Undoes the JSON string-escaping YouTube's embedded data uses, so the text reads naturally. */
    internal fun unescapeYoutubeJsonString(s: String): String = s
        .replace("\\n", "\n").replace("\\\"", "\"").replace("\\u0026", "&").replace("\\/", "/")

    /**
     * The channel a YouTube video belongs to, plus its own description text (title/description only --
     * no transcript is read, no audio is processed, no video frame is ever looked at). One fetch of
     * the video's public watch page; no login, same as a visitor who isn't signed in would see.
     */
    fun videoInfo(videoUrl: String): VideoInfo? {
        val html = WebReader.get(videoUrl, 800_000) ?: return null
        return parseVideoInfo(html)
    }
}
