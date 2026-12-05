package com.example.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * YouTube link bhejne par Gemini khud video "dekh" kar jawab deta hai (Gemini API ka file_data / file_uri).
 * Sirf public videos chalte hain. Free tier par roz 8 ghante tak ki video.
 * Video ka audio/frames is app mein save nahi hote -- sirf jawab screen par aata hai.
 */
object YouTubeGemini {
    private val YT_RE = Regex(
        "(https?://)?(www\\.|m\\.)?(youtube\\.com/(watch\\?[^\\s]*v=|shorts/|live/|embed/)|youtu\\.be/)[\\w-]{6,}[^\\s]*",
        RegexOption.IGNORE_CASE
    )
    // video samajhne wale models; pehla chala to wahi, warna agla
    private val MODELS = listOf("gemini-2.5-flash", "gemini-2.5-flash-lite")
    private const val DEFAULT_ASK = "Is video ko dekh kar Hinglish mein batao: video kis baare mein hai, main points bullet mein, aur koi important baat."

    @Volatile var lastErr = ""

    /** Text mein YouTube link ho to wahi link (https ke saath), warna null. */
    fun linkIn(t: String): String? = YT_RE.find(t)?.value?.let { if (it.startsWith("http", ignoreCase = true)) it else "https://$it" }

    /** Video + sawaal bhejkar jawab lo. Fail hone par null aur lastErr mein wajah. */
    fun answer(key: String, url: String, question: String): String? {
        lastErr = ""
        val prompt = question.ifBlank { DEFAULT_ASK } + "\n\nJawab video ke content ke basis par do."
        for (m in MODELS) {
            try {
                val parts = JSONArray()
                    .put(JSONObject().put("text", prompt))
                    .put(JSONObject().put("file_data", JSONObject().put("file_uri", url)))
                val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.connectTimeout = 15000
                c.readTimeout = 180000
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("x-goog-api-key", key)
                c.doOutput = true
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                val code = c.responseCode
                val resp = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
                if (code !in 200..299) {
                    lastErr = "$m: HTTP $code " + resp.take(120)
                    continue
                }
                val ps = JSONObject(resp).optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts")
                val text = buildString {
                    if (ps != null) for (i in 0 until ps.length()) append(ps.getJSONObject(i).optString("text"))
                }.trim()
                if (text.isNotEmpty()) return text
                lastErr = "$m: empty answer"
            } catch (e: Exception) {
                lastErr = "$m: " + (e.message ?: "network error").take(80)
            }
        }
        return null
    }
}
