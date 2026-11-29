package com.example.assistant

import android.util.Base64
import org.json.JSONObject

// Media processing utilities
object Media {
    class Out(val bytes: ByteArray, val mime: String)

    @Volatile var lastErr = ""

    private fun post(url: String, key: String, body: JSONObject, readMs: Int): Pair<Int, String> {
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 10000
        c.readTimeout = readMs
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("x-goog-api-key", key)
        c.doOutput = true
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
        return Pair(code, text)
    }

    private fun why(code: Int, resp: String): String {
        val m = try { JSONObject(resp).optJSONObject("error")?.optString("message") ?: "" } catch (e: Exception) { "" }
        return when {
            code == 429 || m.contains("quota", true) -> "Free limit reached or this model needs a paid plan"
            code == 403 || code == 404 -> "This model isn't available for your key"
            m.isNotBlank() -> m.take(90)
            else -> "code $code"
        }
    }
}
