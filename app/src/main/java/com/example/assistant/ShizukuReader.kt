package com.example.assistant

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit

/**
 * Read-only checks run through Shizuku.
 *
 * The model can only pick one of the fixed IDs below. It never supplies a command string, so this
 * path cannot write files, grant permissions, change settings or uninstall anything. Every entry is
 * an argv list run directly (no shell), and every entry only reads state.
 *
 * Shizuku itself must be running and must be allowed for this app by the user in the Shizuku app.
 */
object ShizukuReader {
    // Listens for the result of requestPermission() below. Registered once, the first time this
    // object is touched. Adding this listener never grants anything by itself -- it only lets us
    // show the user whether their own tap on Shizuku's prompt was Allow or Deny.
    @Volatile private var lastRequestGranted: Boolean? = null
    private val permissionListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        lastRequestGranted = grantResult == PackageManager.PERMISSION_GRANTED
    }
    init {
        try { Shizuku.addRequestPermissionResultListener(permissionListener) } catch (_: Throwable) { }
    }

    enum class Check(val id: String, val argv: List<String>, val label: String) {
        BATTERY("battery", listOf("dumpsys", "battery"), "Battery details"),
        STORAGE("storage", listOf("df", "/data"), "Storage (/data)"),
        MEMINFO("meminfo", listOf("cat", "/proc/meminfo"), "Memory"),
        UPTIME("uptime", listOf("uptime"), "Uptime"),
        THIRD_PARTY_APPS("third_party_apps", listOf("pm", "list", "packages", "-3"), "Installed third-party apps");

        companion object {
            fun fromId(id: String): Check? = values().firstOrNull { it.id == id.trim().lowercase() }
        }
    }

    fun ids(): List<String> = Check.values().map { it.id }

    /** "ok" when Shizuku can run commands for this app, otherwise a plain-language reason. */
    fun status(): String = try {
        when {
            !Shizuku.pingBinder() -> "Shizuku is not running. Start the Shizuku app, then try again."
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED ->
                "Shizuku permission is not granted for this app. Allow it inside the Shizuku app."
            else -> "ok"
        }
    } catch (e: Throwable) {
        "Shizuku is not installed or not available on this phone."
    }

    /**
     * Shows Shizuku's own on-screen prompt so the user can allow or deny this app -- the same
     * fixed read-only checks above are the only thing that permission ever covers. Only makes
     * sense to call when Shizuku is running (status() says anything other than "ok" already
     * means permission is granted). Does nothing if Shizuku is not running or not installed.
     * Returns a plain-language line for the chat reply; the actual Allow/Deny is read later
     * from lastRequestOutcome() once the user taps the prompt.
     */
    fun requestPermission(): String = try {
        when {
            !Shizuku.pingBinder() -> "Shizuku is not running. Start the Shizuku app, then try again."
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> "Shizuku permission is already granted."
            else -> { Shizuku.requestPermission(REQUEST_CODE); "Asked Shizuku for permission. Check your phone for its on-screen prompt and tap Allow or Deny." }
        }
    } catch (e: Throwable) {
        "Shizuku is not installed or not available on this phone."
    }

    /** "granted", "denied", or null if the user has not answered a requestPermission() prompt yet this session. */
    fun lastRequestOutcome(): String? = lastRequestGranted?.let { if (it) "granted" else "denied" }

    fun run(check: Check): SystemRunner.Result {
        val st = status()
        if (st != "ok") return SystemRunner.Result(false, st, SecurityManager.Level.SAFE)
        return try {
            val p = newProcess(check.argv.toTypedArray())
            val out = StringBuilder()
            val reader = Thread {
                try {
                    p.inputStream.bufferedReader().use { r ->
                        val buf = CharArray(4096)
                        while (true) {
                            val n = r.read(buf); if (n < 0) break
                            synchronized(out) { if (out.length < MAX_OUTPUT) out.append(buf, 0, minOf(n, MAX_OUTPUT - out.length)) }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }
            // Drain stderr too so a chatty command cannot block on a full pipe.
            Thread { try { p.errorStream.bufferedReader().use { it.readText() } } catch (_: Exception) { } }.apply { isDaemon = true; start() }
            val done = p.waitFor(10, TimeUnit.SECONDS)
            if (!done) p.destroy()
            reader.join(2000)
            val text = synchronized(out) { out.toString() }
            val body = if (text.isBlank()) "No output." else text
            SystemRunner.Result(done && p.exitValue() == 0, if (done) body else "$body\n\nCommand timed out.", SecurityManager.Level.SAFE)
        } catch (e: Throwable) {
            SystemRunner.Result(false, "Shizuku command unavailable: ${e.javaClass.simpleName}", SecurityManager.Level.SAFE)
        }
    }

    // Shizuku keeps newProcess private in its API; this is the only way to start a shell-less process as Shizuku.
    private fun newProcess(argv: Array<String>): Process {
        val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        return m.invoke(null, argv, null, null) as Process
    }

    private const val MAX_OUTPUT = 8000
    private const val REQUEST_CODE = 9100
}
