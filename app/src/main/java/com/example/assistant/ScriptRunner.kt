package com.example.assistant

import android.content.Context
import android.provider.OpenableColumns
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * TEST_SCRIPTS runner: the user's own small .sh / .py scripts, run only from a private folder.
 *
 * Safety rules (all enforced here, none by the chat model):
 *  - Scripts live only in the app-private folder filesDir/test_scripts. Nothing outside it can run.
 *  - Only .sh and .py files are accepted, with a plain file name and a size cap.
 *  - A script must be approved once from the native Test Scripts screen. Approval stores the file's
 *    SHA-256. If the file's content changes later, it is no longer runnable until it is approved again.
 *  - Running is only started from a native button + confirmation dialog. There is no tool/function
 *    call that can approve or run a script, so the chat model cannot trigger execution.
 *  - No arguments from the user are passed to the interpreter, no shell is involved, the environment
 *    is cleared, the run has a hard timeout and the output is capped.
 */
object ScriptRunner {
    private const val DIR_NAME = "test_scripts"
    private const val REGISTRY_KEY = "test_scripts_approved"
    private val allowedExtensions = setOf("sh", "py")
    private val nameRegex = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
    const val MAX_SCRIPT_BYTES = 256 * 1024
    const val MAX_SCRIPTS = 50
    const val TIMEOUT_SECONDS = 30L
    const val MAX_OUTPUT_CHARS = 8000

    enum class Status { NOT_APPROVED, APPROVED, CHANGED_NEEDS_APPROVAL }
    data class ScriptInfo(val name: String, val status: Status, val sizeBytes: Long)
    data class RunResult(val ok: Boolean, val output: String)

    // ---------- pure checks (unit tested) ----------

    /** True only for a plain file name: letters, digits, dot, dash, underscore; no slashes, no leading dot. */
    fun isValidName(name: String): Boolean = nameRegex.matches(name) && !name.contains("..")

    /** Returns the lowercase extension if it is an allowed script type, otherwise null. */
    fun allowedExtension(name: String): String? {
        val base = name.substringBeforeLast('.', "")
        val ext = name.substringAfterLast('.', "").lowercase()
        return if (base.isNotEmpty() && ext in allowedExtensions) ext else null
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Interpreter path for an extension, or null when that interpreter is not usable on this phone. */
    fun interpreterFor(ext: String): String? = when (ext) {
        "sh" -> "/system/bin/sh"
        "py" -> listOf("/system/bin/python3", "/system/xbin/python3", "/data/data/com.termux/files/usr/bin/python3")
            .firstOrNull { File(it).canExecute() }
        else -> null
    }

    // ---------- storage ----------

    private fun dir(context: Context): File = File(context.filesDir, DIR_NAME).also { it.mkdirs() }

    /** Resolves a script name to a file inside the scripts folder, rejecting anything that escapes it. */
    private fun resolve(context: Context, name: String): File? {
        if (!isValidName(name) || allowedExtension(name) == null) return null
        val base = dir(context).canonicalFile
        val f = File(base, name)
        if (!f.exists()) return null
        val real = f.canonicalFile
        // Must be a regular file directly inside the scripts folder (no symlink or sub-folder escape).
        return if (real.parentFile == base && real.isFile && real.name == name) real else null
    }

    private fun approvedMap(context: Context): MutableMap<String, String> {
        val raw = context.getSharedPreferences("p", Context.MODE_PRIVATE).getString(REGISTRY_KEY, "") ?: ""
        val out = mutableMapOf<String, String>()
        raw.split('\n').forEach { line ->
            val parts = line.split('|')
            if (parts.size == 2 && parts[0].isNotBlank()) out[parts[0]] = parts[1]
        }
        return out
    }

    private fun saveApprovedMap(context: Context, map: Map<String, String>) {
        val raw = map.entries.joinToString("\n") { "${it.key}|${it.value}" }
        context.getSharedPreferences("p", Context.MODE_PRIVATE).edit().putString(REGISTRY_KEY, raw).apply()
    }

    fun status(context: Context, name: String): Status {
        val file = resolve(context, name) ?: return Status.NOT_APPROVED
        val approved = approvedMap(context)[name] ?: return Status.NOT_APPROVED
        return if (sha256(file.readBytes()) == approved) Status.APPROVED else Status.CHANGED_NEEDS_APPROVAL
    }

    fun list(context: Context): List<ScriptInfo> =
        (dir(context).listFiles() ?: emptyArray())
            .filter { it.isFile && allowedExtension(it.name) != null && isValidName(it.name) }
            .sortedBy { it.name.lowercase() }
            .map { ScriptInfo(it.name, status(context, it.name), it.length()) }

    /**
     * Copies a script the user picked (via the system file picker) into the private folder.
     * Imported scripts are NOT approved; the user must approve them separately.
     */
    fun addScript(context: Context, uri: android.net.Uri): String {
        val displayName = queryDisplayName(context, uri) ?: return "Could not read the file name."
        if (allowedExtension(displayName) == null) return "Only .sh and .py files can be added."
        if (!isValidName(displayName)) return "This file name is not allowed. Use letters, digits, dot, dash or underscore."
        if (list(context).size >= MAX_SCRIPTS && resolve(context, displayName) == null) return "Script limit reached ($MAX_SCRIPTS)."
        val bytes = readLimited(context, uri) ?: return "Could not read the file."
        if (bytes.size > MAX_SCRIPT_BYTES) return "File is too large (max ${MAX_SCRIPT_BYTES / 1024} KB)."
        val target = File(dir(context), displayName)
        target.writeBytes(bytes)
        // Replacing a file must invalidate any old approval.
        val map = approvedMap(context)
        if (map.remove(displayName) != null) saveApprovedMap(context, map)
        MemoryManager(context.getSharedPreferences("p", Context.MODE_PRIVATE)).log("test_script_added", displayName)
        return "$displayName added. Review it, then approve it to allow running."
    }

    /** Native-UI only: records the current content hash as approved. */
    fun approve(context: Context, name: String): String {
        val file = resolve(context, name) ?: return "Script not found."
        val map = approvedMap(context)
        map[name] = sha256(file.readBytes())
        saveApprovedMap(context, map)
        MemoryManager(context.getSharedPreferences("p", Context.MODE_PRIVATE)).log("test_script_approved", name)
        return "$name approved."
    }

    fun remove(context: Context, name: String): String {
        val file = resolve(context, name) ?: return "Script not found."
        file.delete()
        val map = approvedMap(context)
        if (map.remove(name) != null) saveApprovedMap(context, map)
        MemoryManager(context.getSharedPreferences("p", Context.MODE_PRIVATE)).log("test_script_removed", name)
        return "$name removed."
    }

    /**
     * Runs an approved, unchanged script. Call ONLY from the native Run button after its confirmation dialog.
     * Never from a model tool-call path.
     */
    fun run(context: Context, name: String): RunResult {
        if (status(context, name) != Status.APPROVED) return RunResult(false, "This script must be approved (and unchanged) before it can run.")
        val file = resolve(context, name) ?: return RunResult(false, "Script not found.")
        val ext = allowedExtension(name) ?: return RunResult(false, "Unsupported script type.")
        val interpreter = interpreterFor(ext)
            ?: return RunResult(false, "Python is not available on this phone, so .py scripts cannot run here. Shell (.sh) scripts still work.")
        MemoryManager(context.getSharedPreferences("p", Context.MODE_PRIVATE)).log("test_script_run", name)
        return try {
            val pb = ProcessBuilder(interpreter, file.path).directory(dir(context)).redirectErrorStream(true)
            pb.environment().clear()
            pb.environment()["PATH"] = "/system/bin:/system/xbin"
            val process = pb.start()
            process.outputStream.close()
            val captured = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().use { r ->
                        val buf = CharArray(4096)
                        while (true) {
                            val n = r.read(buf); if (n < 0) break
                            synchronized(captured) { if (captured.length < MAX_OUTPUT_CHARS) captured.append(buf, 0, minOf(n, MAX_OUTPUT_CHARS - captured.length)) }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }
            val completed = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!completed) process.destroyForcibly()
            reader.join(2000)
            val output = synchronized(captured) { captured.toString() }
            when {
                !completed -> RunResult(false, (if (output.isBlank()) "" else "$output\n\n") + "Stopped: the script took longer than $TIMEOUT_SECONDS seconds.")
                process.exitValue() == 0 -> RunResult(true, output.ifBlank { "Finished with no output." })
                else -> RunResult(false, (output.ifBlank { "" } + "\n\nExited with code ${process.exitValue()}.").trim())
            }
        } catch (e: Exception) {
            RunResult(false, "Could not start the script: ${e.javaClass.simpleName}")
        }
    }

    /** Reads at most MAX_SCRIPT_BYTES + 1 bytes, so an oversized file is detected without loading all of it. */
    private fun readLimited(context: Context, uri: android.net.Uri): ByteArray? {
        return try {
            context.contentResolver.openInputStream(uri)?.use { it.readNBytesCompat(MAX_SCRIPT_BYTES + 1) }
        } catch (_: Exception) {
            null
        }
    }

    private fun queryDisplayName(context: Context, uri: android.net.Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    // InputStream.readNBytes exists only on API 33+ in older compile targets; keep a small local version.
    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (total < limit) {
            val n = read(buf, 0, minOf(buf.size, limit - total))
            if (n < 0) break
            out.write(buf, 0, n); total += n
        }
        return out.toByteArray()
    }
}
