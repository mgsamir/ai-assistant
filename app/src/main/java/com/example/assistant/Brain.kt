package com.example.assistant

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import java.io.File

/**
 * The assistant's own on-device "brain": small open models that run fully offline on the phone --
 * no API key, no daily limit. Used by the background learner to understand what it reads, and as a
 * last-resort fallback when no cloud key works.
 *
 * Several brains can be kept side by side: the default one (Qwen2.5-1.5B-Instruct, Apache-2.0,
 * downloaded once by DownloadManager over Wi-Fi or mobile data) and any MediaPipe model file the
 * user already has on the phone (added with "Add model file"). One of them is active at a time.
 */
object Brain {
    const val MODEL_URL = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.task"
    private const val DEFAULT_NAME = "qwen2.5-1.5b-instruct-q8_ekv4096.task"
    private const val PREF_DOWNLOAD_ID = "brain_download_id"
    private const val PREF_ACTIVE = "brain_active"
    /** The default download is ~1.6 GB; anything smaller is still downloading or broken. */
    private const val DEFAULT_MIN_BYTES = 1_550_000_000L
    /** Imported files are copied completely before they appear, so only reject obvious junk. */
    private const val IMPORT_MIN_BYTES = 50_000_000L
    /** File types MediaPipe's LLM engine can load. */
    val SUPPORTED = setOf("task", "bin")

    data class Model(val name: String, val sizeMb: Long, val active: Boolean)

    private val lock = Any()
    @Volatile private var engine: LlmInference? = null
    @Volatile private var engineFile: String? = null

    private fun dir(c: Context) = File(c.getExternalFilesDir(null) ?: c.filesDir, "brain").apply { mkdirs() }
    private fun prefs(c: Context) = c.getSharedPreferences("p", Context.MODE_PRIVATE)
    private fun defaultFile(c: Context) = File(dir(c), DEFAULT_NAME)

    /** All complete, loadable brains on the phone. */
    private fun files(c: Context): List<File> = (dir(c).listFiles() ?: emptyArray()).filter { f ->
        f.isFile && f.extension.lowercase() in SUPPORTED &&
            f.length() >= (if (f.name == DEFAULT_NAME) DEFAULT_MIN_BYTES else IMPORT_MIN_BYTES)
    }.sortedBy { it.name }

    private fun activeFile(c: Context): File? {
        val all = files(c)
        val want = prefs(c).getString(PREF_ACTIVE, "") ?: ""
        return all.firstOrNull { it.name == want } ?: all.firstOrNull()
    }

    fun models(c: Context): List<Model> {
        val act = activeFile(c)?.name
        return files(c).map { Model(it.name, it.length() / (1024 * 1024), it.name == act) }
    }

    fun isInstalled(c: Context): Boolean = activeFile(c) != null

    fun setActive(c: Context, name: String) {
        prefs(c).edit().putString(PREF_ACTIVE, name).apply()
        synchronized(lock) { close() }
    }

    fun delete(c: Context, name: String): Boolean {
        synchronized(lock) { if (engineFile?.endsWith(name) == true) close() }
        return File(dir(c), name).takeIf { it.parentFile == dir(c) }?.delete() == true
    }

    /** Human-readable state for the Learning screen (English UI text only). */
    fun status(c: Context): String {
        activeFile(c)?.let { return "Active: ${it.name} (${it.length() / (1024 * 1024)} MB)" }
        val id = prefs(c).getLong(PREF_DOWNLOAD_ID, -1L)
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

    /** Starts (or restarts) the one-time default model download. Returns a user-facing message. */
    fun startDownload(c: Context): String {
        if (files(c).any { it.name == DEFAULT_NAME }) return "The default brain is already installed."
        val file = defaultFile(c)
        if (file.exists()) file.delete()
        val p = prefs(c)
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

    /**
     * Copies a model file the user already has (picked from the phone's storage) into the brain
     * folder, so nothing has to be downloaded again. Blocking: call from a background thread.
     * Returns a user-facing message.
     */
    fun importFrom(c: Context, uri: Uri, progress: (Int) -> Unit = {}): String {
        var name = "model.task"; var size = -1L
        c.contentResolver.query(uri, null, null, null, null)?.use { cur ->
            if (cur.moveToFirst()) {
                cur.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = cur.getString(it) ?: name }
                cur.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { size = cur.getLong(it) }
            }
        }
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(120)
        val ext = safe.substringAfterLast('.', "").lowercase()
        if (ext !in SUPPORTED) return when (ext) {
            "litertlm" -> "This is a .litertlm file. This app can use .task files only. Download the .task version of the same model."
            "gguf" -> "This is a .gguf file. This app can use .task files only."
            else -> "Unsupported file type. Choose a .task model file."
        }
        val target = File(dir(c), safe)
        if (target.exists() && target.length() >= IMPORT_MIN_BYTES) return "This brain is already added."
        val free = dir(c).usableSpace
        if (size > 0 && free < size + 200_000_000L) return "Not enough free storage to add this model."
        val tmp = File(dir(c), "$safe.importing")
        return try {
            c.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 20); var copied = 0L; var lastPct = -1
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        out.write(buf, 0, n); copied += n
                        if (size > 0) { val pct = (copied * 100 / size).toInt(); if (pct != lastPct) { lastPct = pct; progress(pct) } }
                    }
                }
            } ?: return "Could not open the file."
            if (tmp.length() < IMPORT_MIN_BYTES) { tmp.delete(); return "This file is too small to be a model." }
            tmp.renameTo(target)
            setActive(c, target.name)
            "Brain added and set as active: ${target.name}"
        } catch (e: Exception) {
            tmp.delete()
            "Adding the model failed: ${e.javaClass.simpleName}"
        }
    }

    /** Context window from the file name (e.g. "..._ekv4096.task"); conservative default otherwise. */
    private fun contextTokens(name: String): Int =
        Regex("ekv(\\d{3,5})", RegexOption.IGNORE_CASE).find(name)?.groupValues?.get(1)?.toIntOrNull() ?: 1280

    private fun load(c: Context): LlmInference? {
        val f = activeFile(c) ?: return null
        if (engine != null && engineFile == f.absolutePath) return engine
        close()
        return try {
            val opts = LlmInference.LlmInferenceOptions.builder()
                .setModelPath(f.absolutePath)
                .setMaxTokens(contextTokens(f.name))
                .build()
            LlmInference.createFromOptions(c.applicationContext, opts).also { engine = it; engineFile = f.absolutePath }
        } catch (e: Throwable) {
            android.util.Log.e("Brain", "Model load failed: ${f.name}", e)
            null
        }
    }

    /** Chat format for the model family, guessed from the file name. */
    private fun format(name: String, sys: String, usr: String): String {
        val n = name.lowercase()
        return when {
            n.contains("gemma") -> "<start_of_turn>user\n$sys\n\n$usr<end_of_turn>\n<start_of_turn>model\n"
            n.contains("llama") -> "<|begin_of_text|><|start_header_id|>system<|end_header_id|>\n\n$sys<|eot_id|><|start_header_id|>user<|end_header_id|>\n\n$usr<|eot_id|><|start_header_id|>assistant<|end_header_id|>\n\n"
            n.contains("phi") -> "<|system|>\n$sys<|end|>\n<|user|>\n$usr<|end|>\n<|assistant|>\n"
            // Qwen and other ChatML models (also the safest default)
            else -> "<|im_start|>system\n$sys<|im_end|>\n<|im_start|>user\n$usr<|im_end|>\n<|im_start|>assistant\n"
        }
    }

    /**
     * Runs one prompt on the phone with the active brain. Returns null if no brain is installed or it fails.
     * Inputs are trimmed so prompt + answer fit the model's context window (~3.5 chars per token).
     */
    fun think(c: Context, system: String, user: String): String? = synchronized(lock) {
        val llm = load(c) ?: return@synchronized null
        val name = engineFile?.substringAfterLast('/') ?: ""
        val promptChars = (contextTokens(name) * 0.6 * 3.5).toInt()
        val sys = system.take(minOf(1500, promptChars / 4))
        val usr = user.take((promptChars - sys.length).coerceAtLeast(500))
        try {
            llm.generateResponse(format(name, sys, usr))
                ?.replace(Regex("<\\|im_end\\|>|<end_of_turn>|<\\|eot_id\\|>|<\\|end\\|>"), "")
                ?.trim()?.takeIf { it.isNotBlank() }
        } catch (e: Throwable) {
            android.util.Log.e("Brain", "Inference failed", e)
            // A failed session can leave the engine unusable; drop it so the next call reloads.
            close()
            null
        }
    }

    /** Frees the model's memory (about 2 GB) after background learning finishes. */
    fun close() {
        try { engine?.close() } catch (_: Throwable) { }
        engine = null
        engineFile = null
    }
}
