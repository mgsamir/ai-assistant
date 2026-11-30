package com.example.assistant

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import java.io.File

/**
 * The assistant's own on-device "brain": a small open model (Qwen2.5-1.5B-Instruct, Apache-2.0)
 * that runs fully offline on the phone -- no API key, no daily limit. It is used by the background
 * learner to read and understand what it fetched, and as a last-resort fallback when no cloud key works.
 *
 * The model file (~1.6 GB) is downloaded once (Wi-Fi or mobile data) by Android's DownloadManager.
 */
object Brain {
    const val MODEL_URL = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.task"
    private const val FILE_NAME = "qwen2.5-1.5b-instruct-q8.task"
    private const val PREF_DOWNLOAD_ID = "brain_download_id"
    /** Real model size in bytes is ~1.6 GB; anything much smaller is a broken/partial download. */
    private const val MIN_VALID_BYTES = 1_000_000_000L
    /** Context window of this model variant (prompt + answer tokens together). */
    private const val MAX_TOKENS = 4096

    private val lock = Any()
    @Volatile private var engine: LlmInference? = null

    fun modelFile(c: Context): File = File(c.getExternalFilesDir(null) ?: c.filesDir, "brain/$FILE_NAME")

    fun isInstalled(c: Context): Boolean = modelFile(c).let { it.exists() && it.length() >= MIN_VALID_BYTES }

    /** Human-readable state for the Learning screen (English UI text only). */
    fun status(c: Context): String {
        if (isInstalled(c)) return "Installed (${modelFile(c).length() / (1024 * 1024)} MB)"
        val p = c.getSharedPreferences("p", Context.MODE_PRIVATE)
        val id = p.getLong(PREF_DOWNLOAD_ID, -1L)
        if (id < 0) return "Not installed"
        val dm = c.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        dm.query(DownloadManager.Query().setFilterById(id))?.use { cur ->
            if (cur.moveToFirst()) {
                val st = cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val done = cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val total = cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                val pct = if (total > 0) (done * 100 / total).toInt() else 0
                return when (st) {
                    DownloadManager.STATUS_RUNNING -> "Downloading: $pct%"
                    DownloadManager.STATUS_PENDING -> "Download waiting to start"
                    DownloadManager.STATUS_PAUSED -> "Download paused (waiting for network): $pct%"
                    DownloadManager.STATUS_FAILED -> "Download failed. Tap Download to try again."
                    else -> "Not installed"
                }
            }
        }
        return "Not installed"
    }

    /** Starts (or restarts) the one-time model download on Wi-Fi. Returns a user-facing message. */
    fun startDownload(c: Context): String {
        if (isInstalled(c)) return "Brain is already installed."
        val file = modelFile(c)
        file.parentFile?.mkdirs()
        if (file.exists()) file.delete()
        val p = c.getSharedPreferences("p", Context.MODE_PRIVATE)
        val dm = c.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val old = p.getLong(PREF_DOWNLOAD_ID, -1L)
        if (old >= 0) try { dm.remove(old) } catch (_: Exception) { }
        val req = DownloadManager.Request(Uri.parse(MODEL_URL))
            .setTitle("Assistant brain")
            .setDescription("On-device AI model (1.6 GB)")
            // Owner uses mobile data only (no Wi-Fi), so allow any network except roaming.
            .setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI or DownloadManager.Request.NETWORK_MOBILE)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationUri(Uri.fromFile(file))
        val id = dm.enqueue(req)
        p.edit().putLong(PREF_DOWNLOAD_ID, id).apply()
        return "Download started (about 1.6 GB of data)."
    }

    private fun load(c: Context): LlmInference? {
        engine?.let { return it }
        if (!isInstalled(c)) return null
        return try {
            val opts = LlmInference.LlmInferenceOptions.builder()
                .setModelPath(modelFile(c).absolutePath)
                .setMaxTokens(MAX_TOKENS)
                .build()
            LlmInference.createFromOptions(c.applicationContext, opts).also { engine = it }
        } catch (e: Throwable) {
            android.util.Log.e("Brain", "Model load failed", e)
            null
        }
    }

    /**
     * Runs one prompt on the phone. Returns null if the brain is not installed or fails.
     * Inputs are trimmed so prompt + answer stay inside the model's context window.
     */
    fun think(c: Context, system: String, user: String): String? = synchronized(lock) {
        val llm = load(c) ?: return@synchronized null
        // ~4 chars per token; keep ~2600 tokens for the prompt, the rest for the answer.
        val sys = system.take(1500)
        val usr = user.take(9000)
        val prompt = "<|im_start|>system\n$sys<|im_end|>\n<|im_start|>user\n$usr<|im_end|>\n<|im_start|>assistant\n"
        try {
            llm.generateResponse(prompt)?.replace("<|im_end|>", "")?.trim()?.takeIf { it.isNotBlank() }
        } catch (e: Throwable) {
            android.util.Log.e("Brain", "Inference failed", e)
            // A failed session can leave the engine unusable; drop it so the next call reloads.
            close()
            null
        }
    }

    /** Frees ~2 GB of memory after background learning finishes. */
    fun close() {
        try { engine?.close() } catch (_: Throwable) { }
        engine = null
    }
}
