package com.example.assistant

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Gemini Files API: uploads a big file by streaming it from disk (never loads it into memory),
 * then waits until Google has processed it. Used for PDFs, audio, video and text that are too big to send inline.
 */
object GeminiFiles {
    private const val BASE = "https://generativelanguage.googleapis.com"
    /** Types the Files API can read. Anything else big is described in text instead. */
    fun supported(mime: String) = mime == "application/pdf" || mime.startsWith("audio/") || mime.startsWith("video/") || mime.startsWith("text/")

    /** Returns (fileUri, mimeType). Throws on any failure. */
    fun upload(key: String, file: File, mime: String, display: String): Pair<String, String> {
        val size = file.length()
        val start = URL("$BASE/upload/v1beta/files").openConnection() as HttpURLConnection
        start.requestMethod = "POST"; start.doOutput = true
        start.connectTimeout = 15000; start.readTimeout = 30000
        start.setRequestProperty("x-goog-api-key", key)
        start.setRequestProperty("X-Goog-Upload-Protocol", "resumable")
        start.setRequestProperty("X-Goog-Upload-Command", "start")
        start.setRequestProperty("X-Goog-Upload-Header-Content-Length", size.toString())
        start.setRequestProperty("X-Goog-Upload-Header-Content-Type", mime)
        start.setRequestProperty("Content-Type", "application/json")
        start.outputStream.use { it.write(JSONObject().put("file", JSONObject().put("display_name", display.take(120))).toString().toByteArray()) }
        if (start.responseCode !in 200..299) throw java.io.IOException("start HTTP ${start.responseCode}")
        val upUrl = start.getHeaderField("X-Goog-Upload-URL") ?: throw java.io.IOException("no upload url")

        val up = URL(upUrl).openConnection() as HttpURLConnection
        up.requestMethod = "POST"; up.doOutput = true
        up.connectTimeout = 15000; up.readTimeout = 600000
        up.setFixedLengthStreamingMode(size)
        up.setRequestProperty("X-Goog-Upload-Offset", "0")
        up.setRequestProperty("X-Goog-Upload-Command", "upload, finalize")
        file.inputStream().use { ins -> up.outputStream.use { ins.copyTo(it, 65536) } }
        if (up.responseCode !in 200..299) throw java.io.IOException("upload HTTP ${up.responseCode}")
        val f = JSONObject(up.inputStream.bufferedReader().readText()).getJSONObject("file")
        val name = f.getString("name")
        var uri = f.getString("uri")
        var state = f.optString("state", "ACTIVE")
        var tries = 0
        while (state == "PROCESSING" && tries < 150) {       // up to ~5 minutes for big videos
            Thread.sleep(2000); tries++
            val g = URL("$BASE/v1beta/$name").openConnection() as HttpURLConnection
            g.connectTimeout = 15000; g.readTimeout = 30000
            g.setRequestProperty("x-goog-api-key", key)
            if (g.responseCode !in 200..299) throw java.io.IOException("status HTTP ${g.responseCode}")
            val o = JSONObject(g.inputStream.bufferedReader().readText())
            state = o.optString("state", "ACTIVE"); uri = o.optString("uri", uri)
        }
        if (state != "ACTIVE") throw java.io.IOException("file not ready: $state")
        return uri to mime
    }
}
