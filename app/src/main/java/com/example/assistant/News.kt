package com.example.assistant

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// Taaza headlines: pehle GNews, wo na ho ya fail ho to NewsData.io. Dono free hain.
object News {
    private fun get(url: String): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 12000
        val code = c.responseCode
        val text = try { (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: "" } catch (e: Exception) { "" }
        return code to text
    }

    private fun gnews(query: String, lang: String): String? {
        val key = Extra.gnews
        if (key.isEmpty() || !Usage.hasQuota("news_gnews")) return null   // free plan: 100 requests/day, then NewsData takes over
        val q = URLEncoder.encode(query, "UTF-8")
        val url = if (query.isBlank())
            "https://gnews.io/api/v4/top-headlines?lang=$lang&max=6&token=$key"
        else
            "https://gnews.io/api/v4/search?q=$q&lang=$lang&max=6&token=$key"
        val (code, body) = get(url)
        Usage.hitSimple("news_gnews")
        if (code != 200) return null
        val arr = JSONObject(body).optJSONArray("articles") ?: return null
        if (arr.length() == 0) return ""
        val sb = StringBuilder()
        for (i in 0 until arr.length()) {
            val a = arr.getJSONObject(i)
            sb.append("- ").append(a.optString("title")).append(" (").append(a.optJSONObject("source")?.optString("name") ?: "").append(")\n")
            val d = a.optString("description"); if (d.isNotBlank()) sb.append("  ").append(d.take(180)).append("\n")
        }
        return sb.toString().trim()
    }

    private fun newsdata(query: String, lang: String): String? {
        val key = Extra.newsdata
        if (key.isEmpty() || !Usage.hasQuota("news_newsdata")) return null   // free plan: 200 credits/day
        val q = if (query.isBlank()) "" else "&q=" + URLEncoder.encode(query, "UTF-8")
        val url = "https://newsdata.io/api/1/news?apikey=$key&language=$lang$q"
        val (code, body) = get(url)
        Usage.hitSimple("news_newsdata")
        if (code != 200) return null
        val arr = JSONObject(body).optJSONArray("results") ?: return null
        if (arr.length() == 0) return ""
        val sb = StringBuilder()
        for (i in 0 until minOf(6, arr.length())) {
            val a = arr.getJSONObject(i)
            sb.append("- ").append(a.optString("title")).append(" (").append(a.optString("source_id")).append(")\n")
            val d = a.optString("description"); if (d.isNotBlank() && d != "null") sb.append("  ").append(d.take(180)).append("\n")
        }
        return sb.toString().trim()
    }

    // query khaali ho to top headlines, nahi to us topic ki news. lang = "hi" ya "en"
    // ctx != null par article text PromptGuard se guzarta hai (Prompt Injection Shield), kyunki ye
    // seedha chat/voice tool-response ke roop mein model/user tak jaata hai, bina kisi review ke.
    fun headlines(query: String, lang: String, ctx: Context? = null): String {
        if (Extra.gnews.isEmpty() && Extra.newsdata.isEmpty())
            return "No news API key. Add a GNews or NewsData.io key in Settings > API keys."
        fun guarded(text: String): String {
            val g = PromptGuard.scan(text)
            if (ctx != null) PromptGuard.logDetection(ctx, "news:$query", g)
            return if (g.blocked) "Couldn't load the news safely. Try again in a moment." else g.cleaned
        }
        val r1 = try { gnews(query, lang) } catch (e: Exception) { null }
        if (!r1.isNullOrBlank()) return guarded(r1)
        val r2 = try { newsdata(query, lang) } catch (e: Exception) { null }
        if (!r2.isNullOrBlank()) return guarded(r2)
        if (r1 == "" || r2 == "") return "No news found for \"$query\"."
        val quotaOut = (Extra.gnews.isEmpty() || !Usage.hasQuota("news_gnews")) && (Extra.newsdata.isEmpty() || !Usage.hasQuota("news_newsdata"))
        return if (quotaOut) "Today's free news limit is used up. It resets tomorrow." else "Couldn't load the news. Try again in a moment."
    }
}
